package dev.lelonio.square.playback

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import dev.lelonio.square.SquareApplication
import dev.lelonio.square.auth.EngineCredentials
import dev.lelonio.square.auth.SpotifyOAuth
import dev.lelonio.square.backend.PlaybackHost
import dev.lelonio.square.data.CatalogTrack
import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What holds the player on Windows. The phone runs it as a background service;
 * here it lives as long as the window: it builds the player, starts the engine
 * once there is an account, and applies to both what the settings say.
 */
object PlaybackService {
    private const val TAG = "PlaybackService"
    private const val SLEEP_FADE_MS = 5_000L
    private const val ENGINE_FADE_STEP_MS = 50L
    private const val ASKED_NEXT_LIMIT = 500

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var librespot: LibrespotPlayer? = null
    private lateinit var container: SquareApplication
    private var starting = false
    private var sleepJob: Job? = null
    private val askedNext = mutableSetOf<String>()

    private val queue get() = container.spotifyBackend.queue
    private val store by lazy { dev.lelonio.square.data.PlaybackStore(container) }
    private var adoptedContext: String? = null

    /** Called first on the window's thread. */
    fun player(app: SquareApplication): LibrespotPlayer = librespot ?: run {
        container = app
        val host = object : PlaybackHost {
            override val context: android.content.Context = app
            override val looper: Looper = Looper.getMainLooper()
        }
        (app.spotifyBackend.createPlayer(host) as LibrespotPlayer).also {
            librespot = it
            NativeBridge.setAudioOutput(app.spotifyBackend.audioOutput)
            // Back on screen, paused, before anything is signed in to.
            restore(it, handOver = false)
            apply(app, it)
            keepSaving(it)
        }
    }

    /** Every setting that reaches the sound or the queue, now and as it changes. */
    private fun apply(app: SquareApplication, engine: LibrespotPlayer) {
        val output = app.spotifyBackend.audioOutput
        AudioEffects.load(app)
        engine.onUnknownTrack = { uri -> scope.launch { adoptPlayingTrack(uri) } }

        scope.launch {
            combine(AudioEffects.speed, AudioEffects.pitch) { speed, pitch -> speed to pitch }.collect { (speed, pitch) ->
                output.setSpeedAndPitch(speed, pitch)
                engine.restorePlaybackParameters(speed, pitch)
            }
        }
        scope.launch { AudioEffects.reverb.collect(output::setReverbAmount) }
        scope.launch { app.preferences.normalisationDb.drop(1).collect(::applyNormalisation) }
        scope.launch { app.quality.quality.drop(1).collect { reconfigureEngine() } }
        scope.launch { app.crossfade.seconds.drop(1).collect { reconfigureEngine() } }

        scope.launch {
            SleepTimer.endsAt.collect { deadline ->
                sleepJob?.cancel()
                if (deadline == null) return@collect
                sleepJob = scope.launch {
                    delay((deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    if (!fadeEngineOutAndPause(SLEEP_FADE_MS, engine.currentMediaItem?.mediaId)) engine.pause()
                    SleepTimer.cancel()
                }
            }
        }
        scope.launch {
            SleepTimer.atTrackEnd.collectLatest { armed ->
                if (!armed) return@collectLatest
                val watched = engine.currentMediaItem?.mediaId
                runCatching { NativeBridge.setHoldEnd(true) }
                try {
                    while (engine.currentMediaItem?.mediaId == watched &&
                        (engine.duration <= 0 || engine.duration - engine.currentPosition > 500)
                    ) {
                        delay(200)
                    }
                    engine.pause()
                    SleepTimer.cancel()
                } finally {
                    runCatching { NativeBridge.setHoldEnd(false) }
                }
            }
        }

        // What another of the account's devices is playing, with its names filled in.
        scope.launch {
            dev.lelonio.square.data.RemoteConnect.playback.collect { elsewhere ->
                engine.showRemote(elsewhere?.let { describeRemote(it) })
            }
        }
        scope.launch { dev.lelonio.square.data.RemoteConnect.here.collect(::adoptRemoteQueue) }

        engine.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = autoplay(engine)
        })
    }

    private fun restore(engine: LibrespotPlayer, handOver: Boolean) {
        if (engine.mediaItemCount > 0) {
            if (handOver) engine.handOverToEngine()
            return
        }
        val saved = store.load() ?: return
        if (saved.tracks.none { it.uri.startsWith("spotify:") }) return
        engine.restore(
            tracks = saved.tracks.map(::toQueueTrack),
            shuffleOrder = saved.shuffleOrder,
            index = saved.index,
            positionMs = saved.positionMs,
            repeatMode = saved.repeatMode,
            contextUri = saved.contextUri,
            contextIsOrdered = saved.contextOrdered,
            contextLabel = saved.contextLabel,
            handOverNow = handOver,
            smartShuffle = saved.smartShuffle,
        )
    }

    /** Written as the queue changes, and now and then so that the place in the song is kept. */
    private fun keepSaving(engine: LibrespotPlayer) {
        engine.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                    )
                ) {
                    save()
                }
            }
        })
        scope.launch {
            while (true) {
                delay(10_000)
                if (engine.isPlaying) save()
            }
        }
    }

    /** Also asked as the window closes. */
    fun save() {
        val engine = librespot ?: return
        val queue = queue
        // An empty queue at start is one not restored yet, not one cleared.
        if (queue.items.isEmpty()) return
        store.save(
            dev.lelonio.square.data.SavedPlayback(
                tracks = queue.originalTracks.map(::toCatalogTrack),
                shuffleOrder = queue.shuffleOrder?.toList(),
                smartShuffle = queue.smartShuffle,
                index = queue.currentIndex,
                positionMs = engine.currentPosition.coerceAtLeast(0),
                repeatMode = engine.repeatMode,
                contextUri = queue.contextUri,
                contextOrdered = queue.contextIsOrdered,
                contextLabel = queue.contextLabel,
            ),
        )
    }

    private var autoplayedFrom: String? = null

    /** More of the same when the queue is nearly over, if the settings ask for it. */
    private fun autoplay(engine: LibrespotPlayer) {
        if (!container.preferences.autoplayInfinite.value || engine.repeatMode != Player.REPEAT_MODE_OFF) return
        val current = engine.currentMediaItem?.mediaId ?: return
        if (!current.startsWith("spotify:track:") || current == autoplayedFrom) return
        if (engine.mediaItemCount - engine.currentMediaItemIndex - 1 > 2) return
        autoplayedFrom = current
        scope.launch {
            val tracks = withContext(Dispatchers.IO) {
                runCatching {
                    val station = "spotify:station:track:${current.substringAfterLast(':')}"
                    dev.lelonio.square.data.Catalog.tracks(dev.lelonio.square.data.Catalog.contextTrackUris(station))
                }.onFailure { android.util.Log.w(TAG, "autoplay: $it") }.getOrDefault(emptyList())
            }
            val queued = (0 until engine.mediaItemCount).mapTo(mutableSetOf()) { engine.getMediaItemAt(it).mediaId }
            val more = tracks.filter { it.uri !in queued }.take(20).map(::toMediaItem)
            if (more.isNotEmpty()) engine.addMediaItems(more)
        }
    }

    private fun toMediaItem(track: CatalogTrack) = MediaItem.Builder()
        .setMediaId(track.uri)
        .setUri(track.uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.name)
                .setArtist(track.artist)
                .setAlbumTitle(track.album)
                .setDurationMs(track.durationMs.takeIf { it > 0 })
                .setArtworkUri(track.artworkUrl?.let(android.net.Uri::parse))
                .build(),
        )
        .build()

    private fun applyNormalisation(db: Int) {
        val off = db == dev.lelonio.square.data.Normalisation.OFF
        runCatching { NativeBridge.setNormalisation(!off, if (off) 0f else db.toFloat()) }
            .onFailure { android.util.Log.w(TAG, "normalisation not set: $it") }
    }

    /** Quality and crossfade are fixed when the engine's player is built: a new one, same place. */
    private suspend fun reconfigureEngine() {
        val engine = librespot ?: return
        if (!NativeBridge.isConnected) return
        val wasPlaying = engine.playWhenReady
        val position = engine.currentPosition.coerceAtLeast(0)
        withContext(Dispatchers.IO) {
            runCatching { NativeBridge.setQuality(container.quality.bitrateKbps(), container.crossfade.durationMs()) }
                .onFailure { android.util.Log.e(TAG, "could not rebuild the player: $it") }
                .isSuccess
        }.let { if (it && engine.mediaItemCount > 0) engine.reloadQueue(playing = wasPlaying, positionMs = position) }
    }

    fun connect(context: android.content.Context) {
        val app = context.applicationContext as SquareApplication
        scope.launch {
            if (starting || NativeBridge.isConnected || !app.spotifySignedIn) return@launch
            starting = true
            val engine = player(app)
            runCatching {
                withContext(Dispatchers.IO) {
                    app.downloads.load()
                    runCatching { NativeBridge.setDownloadRoot(app.downloads.root.absolutePath) }
                    // Empty is allowed: the engine keeps its own credential once
                    // it has logged in, and prefers it.
                    val token = runCatching { app.tokenStore.validAccessToken() }
                        .getOrElse { if (EngineCredentials.exist(app)) "" else throw it }
                    applyNormalisation(app.preferences.normalisationDb.value)
                    NativeBridge.start(
                        clientId = SpotifyOAuth.CLIENT_ID,
                        deviceName = ConnectName.of(app),
                        deviceId = app.preferences.deviceId(),
                        accessToken = token,
                        credentialsDir = app.filesDir.resolve("librespot").absolutePath,
                        cacheDir = app.cacheDir.absolutePath,
                        language = java.util.Locale.getDefault().language,
                        bitrateKbps = app.quality.bitrateKbps(),
                        crossfadeMs = app.crossfade.durationMs(),
                        listener = engine,
                    )
                    runCatching { NativeBridge.setSkipFade(app.preferences.skipFadeMs()) }
                    runCatching { NativeBridge.setTrimSilence(app.preferences.trimSilence.value) }
                }
            }.onSuccess {
                OfflineMode.setNoSession(runCatching { NativeBridge.isOffline }.getOrDefault(false))
                restore(engine, handOver = true)
            }.onFailure {
                android.util.Log.e(TAG, "engine start failed", it)
                OfflineMode.setNoSession(true)
                SessionKeeper.sessionMissing()
            }
            starting = false
        }
    }

    // Below, as the phone's service has them.

    private suspend fun describeRemoteNext(playback: dev.lelonio.square.data.RemotePlayback) {
        val unnamed = playback.next.filter { it.title.isEmpty() && it.uri !in askedNext }
        if (unnamed.isEmpty()) return
        // Bounded: a day of following another device's queue is a lot of
        // tracks, and an answer already given is kept by RemoteConnect.
        if (askedNext.size > ASKED_NEXT_LIMIT) askedNext.clear()
        val local = unnamed.filter { dev.lelonio.square.data.LocalLibrary.isSpotifyLocal(it.uri) }.map { track ->
            val parts = track.uri.removePrefix(dev.lelonio.square.data.LocalLibrary.SPOTIFY_PREFIX).split(':')
                .map { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            track.copy(artist = parts.getOrNull(0).orEmpty(), title = parts.getOrNull(2).orEmpty())
        }
        val catalogue = unnamed.map { it.uri }.filter { it.startsWith("spotify:track:") }
        val read = if (catalogue.isEmpty()) emptyList() else {
            runCatching { dev.lelonio.square.data.Catalog.tracks(catalogue) }
                .onFailure { android.util.Log.w(TAG, "cannot read what comes next there: $it") }
                .getOrDefault(emptyList())
                .map { track ->
                    dev.lelonio.square.data.RemoteTrack(track.uri, track.name, track.artist, track.artworkUrl.orEmpty())
                }
        }
        // Only what was answered counts as asked: a read that failed on a
        // dropped connection is tried again with the next update, rather than
        // leaving those tracks without a name for the rest of the session.
        askedNext += local.map { it.uri } + read.map { it.uri }
        if (local.isNotEmpty() || read.isNotEmpty()) {
            dev.lelonio.square.data.RemoteConnect.describeNext(local + read)
        }
    }

    private suspend fun describeRemote(
        playback: dev.lelonio.square.data.RemotePlayback,
    ): dev.lelonio.square.data.RemotePlayback {
        describeRemoteNext(playback)
        if (playback.title.isNotEmpty() && playback.artist.isNotEmpty()) return playback
        val track = runCatching { container.activeBackend.tracksOf(playback.uri).firstOrNull() }
            .onFailure { android.util.Log.w(TAG, "cannot read ${playback.uri}: $it") }
            .getOrNull() ?: return playback

        val filled = playback.copy(
            title = playback.title.ifEmpty { track.name },
            artist = playback.artist.ifEmpty { track.artist },
            album = playback.album.ifEmpty { track.album },
            coverUri = playback.coverUri.ifEmpty { track.artworkUrl.orEmpty() },
        )
        // Kept there rather than here: every part of the app reads that state,
        // and the next cluster update rebuilds it from what the other device
        // published, which is what left this out in the first place.
        dev.lelonio.square.data.RemoteConnect.describe(filled)
        return filled
    }

    private suspend fun adoptRemoteQueue(here: dev.lelonio.square.data.RemotePlayback?) {
        val engine = librespot ?: return
        if (here == null || here.uri.isEmpty()) return
        if (queue?.items.orEmpty().any { it.uri == here.uri }) return

        val key = "${here.contextUri}|${here.uri}"
        if (adoptedContext == key) return
        adoptedContext = key

        val tracks = runCatching {
            container.activeBackend.tracksOf(here.realContext ?: here.uri)
        }
            .onFailure { android.util.Log.w(TAG, "handed a queue we cannot read: $it") }
            .getOrDefault(emptyList())

        val index = tracks.indexOfFirst { it.uri == here.uri }
        if (tracks.isEmpty()) return
        // A long context takes seconds to read, and an answer about a track the
        // engine has already left behind would drag the screen back to it; see
        // adoptPlayingTrack.
        val playing = engineUri()
        if (playing.isNotEmpty() && playing != here.uri) {
            android.util.Log.i(TAG, "${here.uri} is over by now, leaving the queue alone")
            return
        }

        engine.adopt(
            tracks = tracks.map(::toQueueTrack),
            index = index.coerceAtLeast(0),
            positionMs = here.positionMs,
            contextUri = here.realContext,
            contextLabel = "",
            playing = here.playing,
        )
    }

    private suspend fun adoptPlayingTrack(uri: String) {
        val engine = librespot ?: return

        val here = withContext(Dispatchers.IO) {
            runCatching { org.json.JSONObject(NativeBridge.playingHere()) }
                .onFailure { android.util.Log.w(TAG, "cannot read what we play: $it") }
                .getOrNull()
        }
        val contextUri = here?.optString("contextUri").orEmpty()
        val source = contextUri.takeIf {
            it.isNotEmpty() && it.startsWith("spotify:") && !it.startsWith("spotify:web-api")
        }

        val key = "$contextUri|$uri"
        if (adoptedContext == key) return
        adoptedContext = key

        // The context first, because it is the whole list in its own order: a
        // playlist read this way comes back complete, while what the account
        // hands a device is a window of the next few dozen tracks.
        var tracks = if (source == null) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) {
                runCatching { container.activeBackend.tracksOf(source) }
                    .onFailure { android.util.Log.w(TAG, "cannot read $source: $it") }
                    .getOrDefault(emptyList())
            }
        }

        // Nothing came back, which is the normal answer for the playlists
        // Spotify makes rather than stores: a daily mix, a radio, "Pop Mix"
        // exist for the account and resolve to nothing for anyone else. The
        // account sent the list along with the order to play it, so that is
        // what is used.
        if (tracks.none { it.uri == uri }) {
            val queued = buildList {
                val array = here?.optJSONArray("tracks")
                for (i in 0 until (array?.length() ?: 0)) add(array!!.getString(i))
            }
            tracks = withContext(Dispatchers.IO) {
                runCatching { dev.lelonio.square.data.Catalog.tracks(queued) }
                    .onFailure { android.util.Log.w(TAG, "cannot read the engine's queue: $it") }
                    .getOrDefault(emptyList())
            }
            android.util.Log.i(TAG, "adopting ${tracks.size} tracks from the engine itself")
        } else {
            android.util.Log.i(TAG, "adopting ${tracks.size} tracks from $source")
        }

        val index = tracks.indexOfFirst { it.uri == uri }
        if (index < 0) return
        // Resolving a long context takes seconds, and in those seconds the
        // listener can have moved on: an answer about a track that is no longer
        // playing would put the screen somewhere the engine has already left.
        if (engineUri() != uri) {
            android.util.Log.i(TAG, "$uri is over by now, leaving the queue alone")
            return
        }

        engine.adopt(
            tracks = tracks.map(::toQueueTrack),
            index = index,
            positionMs = 0L,
            contextUri = source,
            contextLabel = "",
            playing = true,
        )
    }

    private suspend fun engineUri(): String = withContext(Dispatchers.IO) {
        runCatching { org.json.JSONObject(NativeBridge.playingHere()).optString("trackUri") }
            .getOrDefault("")
    }

    private fun toQueueTrack(track: CatalogTrack) = PlayQueue.Track(
        uri = track.uri,
        title = track.name,
        artist = track.artist,
        artistUri = track.artistUri,
        artists = track.artists,
        album = track.album,
        albumUri = track.albumUri,
        durationMs = track.durationMs,
        artworkUri = track.artworkUrl?.let(android.net.Uri::parse),
        explicit = track.explicit,
        recommended = track.smartRecommended,
    )

    private fun toCatalogTrack(track: PlayQueue.Track) = CatalogTrack(
        uri = track.uri,
        name = track.title,
        artist = track.artist,
        artistUri = track.artistUri,
        artists = track.artists,
        durationMs = track.durationMs,
        artworkUrl = track.artworkUri?.toString(),
        smartRecommended = track.recommended,
    )

    private suspend fun fadeEngineOutAndPause(durationMs: Long, mediaId: String?): Boolean {
        val level = withContext(Dispatchers.IO) { runCatching { NativeBridge.volume }.getOrNull() }
        if (level == null || durationMs <= 0) {
            librespot!!.pause()
            return true
        }
        val steps = (durationMs / ENGINE_FADE_STEP_MS).coerceIn(1, 400).toInt()
        try {
            for (step in 1..steps) {
                if (!librespot!!.isPlaying || librespot!!.currentMediaItem?.mediaId != mediaId) return false
                val gain = 1f - step.toFloat() / steps
                withContext(Dispatchers.IO) {
                    runCatching { NativeBridge.volume = (level * gain).toInt() }
                }
                kotlinx.coroutines.delay(durationMs / steps)
            }
            librespot!!.pause()
            return true
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                runCatching { NativeBridge.volume = level }
            }
        }
    }
}

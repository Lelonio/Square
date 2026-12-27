package dev.lelonio.square.download

import dev.lelonio.square.backend.youtube.COVER_SIZE
import dev.lelonio.square.backend.youtube.YouTubeBackend
import dev.lelonio.square.backend.youtube.atSize

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dev.lelonio.square.data.CatalogArtist
import dev.lelonio.square.data.CatalogTrack
import dev.lelonio.square.data.DownloadSettingsStore
import dev.lelonio.square.data.DownloadStore
import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Works through what the downloads store says is owed.
 *
 * There is no list of jobs here. The queue asks [DownloadStore.pending] what is
 * still wanted and has no file, downloads some of it, and asks again — so
 * adding a playlist, removing one, or killing the app mid-way all need no
 * special handling: the next question gets the right answer. [wake] exists only
 * to say "the answer may have changed", never to hand over work.
 *
 * Two reasons to stop are kept apart, because they mean opposite things to the
 * listener:
 *
 * - **The track failed.** Recorded against the track, retried with a growing
 *   wait, and eventually given up on. One unavailable song does not stop a
 *   playlist.
 * - **We cannot download at all** — no connection, mobile data while the
 *   listener asked for Wi-Fi only, or no engine yet. Nothing is recorded
 *   against any track; the queue waits and carries on where it left off. This
 *   is the distinction that stops a tunnel from burning five attempts on every
 *   remaining track of a playlist.
 */
class DownloadQueue(
    context: Context,
    private val store: DownloadStore,
    private val settings: DownloadSettingsStore,
) {

    data class Status(
        val running: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val currentTitle: String? = null,
        /** Why nothing is happening, when nothing is happening. */
        val waiting: Waiting? = null,
        /**
         * Whether what is left is the extras rather than the music.
         *
         * The counts above are about audio, and during a catch-up pass there is
         * none owed — so the notification read "0 of 0", which is a progress
         * bar about nothing. What is happening then is worth saying in words
         * instead.
         */
        val extras: Boolean = false,
    )

    enum class Waiting { NETWORK, WIFI, ENGINE }

    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val extrasSemaphore = Semaphore(1)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /**
     * Set when the last run stopped because Spotify refuses this account every
     * key, so whoever watches [status] can say so after it reads "not running".
     * Cleared when the queue is woken again.
     *
     * Not a [Waiting]: nothing the queue can do changes it, so it is said once
     * and the queue stops, rather than asking again for ever (#307).
     */
    @Volatile
    var stoppedForAccount = false
        private set

    private val _link = MutableStateFlow(link())
    private var pump: Job? = null
    private var watching = false

    /** Set when the last attempt was turned away by the key limiter. */
    private var throttled = false

    /**
     * How long to wait between tracks, learnt rather than chosen.
     *
     * Spotify refuses audio keys to a session that asks for them too quickly,
     * and a refusal is expensive: the engine holds off three seconds, then six,
     * then twelve, so a queue that keeps tripping the limiter spends half a
     * minute waiting for every track it fetches in ten seconds. Measured on a
     * fixed 350 ms gap: one song every 37 seconds, thirty of them idle.
     *
     * The engine reports how long it waited for each key, so this backs off
     * when that number says the limiter was hit and creeps down again after a
     * run of clean fetches. Slower on purpose than the fixed value it replaces
     * — but a two-second pause that never trips the limiter finishes a playlist
     * several times faster than a third of a second that always does.
     */
    private var gap = TRACK_GAP_MS

    /** Clean fetches in a row, which is what earns the gap back down. */
    private var clean = 0

    /** The tracks this run is fetching, which is what its progress is of. */
    private val run = mutableSetOf<String>()

    /**
     * How long the queue stands still after Spotify refuses a key, which
     * rises while the refusals keep coming.
     *
     * Asking again straight away is what keeps the refusal alive: the
     * allowance is the account's, not this session's, so a new session is
     * refused by the same counter within a quarter of a second. What gives it
     * back is not asking for a while.
     */
    private var coolOff = COOL_OFF_MS

    private fun noteKeyWait(waitMs: Long) {
        if (waitMs >= KEY_WAIT_SLOW_MS) {
            clean = 0
            gap = (gap * 3 / 2).coerceAtMost(MAX_GAP_MS)
        } else if (++clean >= CLEAN_RUN) {
            clean = 0
            gap = (gap * 9 / 10).coerceAtLeast(TRACK_GAP_MS)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _link.value = link()
        }

        override fun onLost(network: Network) {
            _link.value = link()
        }

        override fun onCapabilitiesChanged(
            network: Network,
            capabilities: NetworkCapabilities,
        ) {
            _link.value = link()
        }
    }

    /**
     * Reconsiders what there is to do.
     *
     * Cheap and idempotent: a pump already running is left alone, because it
     * will ask the store again the moment it finishes what it is on.
     */
    fun wake() {
        if (pump?.isActive == true) return
        stoppedForAccount = false
        // Published before the coroutine is scheduled, not inside it. The
        // foreground service watches this flow and stops itself the moment it
        // reads "not running" — which, with the pump still queued on a
        // dispatcher, is the very first thing it read.
        _status.value = Status(running = true)
        pump = scope.launch { drain() }
    }

    fun stop() {
        pump?.cancel()
        pump = null
        releaseWatch()
        _status.value = Status()
    }

    // ----------------------------------------------------------------- the pump

    private suspend fun drain() = coroutineScope {
        holdWatch()
        run.clear()
        // Progress ticks come off the engine's event channel; see DownloadEvents.
        val ticks = launch {
            DownloadEvents.progress.collect { store.onProgress(it.uri, it.fraction) }
        }
        try {
            while (isActive) {
                val blocked = allowed()
                if (blocked != null) {
                    publish(waiting = blocked)
                    awaitAllowed()
                    continue
                }

                val pending = store.pending()
                // Covers before everything else, including before the rest of
                // the extras: they are the one thing whose absence is visible
                // the moment it happens.
                if (pending.isEmpty()) {
                    _status.value = Status(running = true, extras = true)
                    if (backfillCovers()) continue
                    if (backfillExtras()) continue
                }
                if (pending.isEmpty()) {
                    // Nothing to do now, but something may be waiting out a
                    // failure. Sleeping until then rather than spinning is the
                    // difference between a queue that idles and one that keeps
                    // the phone awake for a track it cannot have.
                    val retryAt = store.retryAt() ?: break
                    val wait = retryAt - System.currentTimeMillis()
                    if (wait <= 0) continue
                    publish(waiting = null)
                    delay(wait.coerceAtMost(MAX_SLEEP_MS))
                    continue
                }

                youTubeOffline = false
                val batch = pending.take(PARALLEL)
                val currentUri = batch.firstOrNull()
                publish(waiting = null, currentTrackUri = currentUri)
                val outcomes = batch
                    .map { uri -> async { attempt(uri) } }
                    .awaitAll()

                // Spotify will not give this account the keys at all. Asking
                // again in a minute, and a minute after that, is what kept
                // "Waiting for Spotify" at 0% for good (#307); the tracks are
                // left pending, so a later run tries them again.
                if (outcomes.any { it == Outcome.ACCOUNT }) {
                    android.util.Log.w("SquareDownloads", "Spotify refuses this account every key: stopping")
                    stoppedForAccount = true
                    break
                }

                // Nothing was wrong with these tracks — the engine was not
                // there to fetch them, or Spotify asked us to slow down.
                // Without this the pump would find them pending again
                // immediately and spin at full speed against whatever said no.
                if (outcomes.all { it == Outcome.NOT_NOW }) {
                    // What is being waited for, said as it is: a YouTube song
                    // held back is waiting for the network, not for Spotify.
                    publish(waiting = if (youTubeOffline) Waiting.NETWORK else Waiting.ENGINE)
                    if (throttled) {
                        delay(coolOff)
                        coolOff = (coolOff * 2).coerceAtMost(MAX_COOL_OFF_MS)
                        // And a wider pace to come back at, or the next few
                        // tracks spend the allowance the wait just earned.
                        gap = (gap * 3 / 2).coerceAtMost(MAX_GAP_MS)
                        throttled = false
                    } else {
                        delay(ENGINE_POLL_MS)
                    }
                } else {
                    // A track came through, so the refusals are over and the
                    // next one is met with the short wait again.
                    if (outcomes.any { it == Outcome.DONE }) coolOff = COOL_OFF_MS
                    // A breath between songs, as long as this queue has learnt
                    // it needs to be; see [gap].
                    delay(gap)
                }
            }
        } finally {
            ticks.cancel()
            releaseWatch()
            _status.value = Status()
        }
    }

    /** Tracks whose extras were attempted this run, successfully or not. */
    private val extrasTried = mutableSetOf<String>()

    /**
     * Asks for every downloaded song's extras again.
     *
     * The answers already filed are what stop a track being asked about twice,
     * so forgetting them is the whole of it: the next run finds every song
     * missing its extras and fills them in. See DownloadExtras.forgetAll.
     */
    fun refetchExtras() {
        extrasTried.clear()
        extrasStalled = 0
        DownloadExtras.forgetAll()
    }

    private val coversTried = mutableSetOf<String>()

    /**
     * Catches up the album covers of songs that were downloaded without them.
     *
     * Its own pass, ahead of the rest. A cover is a few tens of kilobytes and a
     * Canvas is a few megabytes of video, so a single loop that fetched both
     * per track delivered covers at about one a minute — while the thing the
     * listener actually sees missing is the blank tile in the notification.
     *
     * @return true when it did something, so the caller comes back for more.
     */
    /**
     * The covers of the pages themselves, which the songs' own do not include.
     *
     * A playlist downloaded before this existed has its songs and their
     * sleeves, and a blank tile where its own picture should be. Fetched here
     * rather than only when a page is downloaded, so a library built earlier
     * fills in without anything being downloaded again.
     */
    private suspend fun backfillOwnerCovers(): Boolean {
        val missing = store.owners.value.keys.asSequence()
            .filterNot(coversTried::contains)
            .mapNotNull { uri -> store.labelOf(uri)?.artworkUrl?.let { uri to it } }
            .filter { (_, url) -> DownloadExtras.fileOf(url, "art") == null }
            .take(COVER_BATCH)
            .toList()
        if (missing.isEmpty()) return false

        missing.chunked(4).forEach { chunk ->
            coroutineScope {
                chunk.map { (uri, url) ->
                    async {
                        coversTried += uri
                        DownloadExtras.keep(url, "art")
                    }
                }.awaitAll()
            }
            delay(COVER_GAP_MS)
        }
        return true
    }

    private suspend fun backfillCovers(): Boolean {
        if (backfillOwnerCovers()) return true

        val missing = store.files.value.keys.asSequence()
            .filterNot(coversTried::contains)
            .filter { needsCover(it) }
            .take(COVER_BATCH)
            .toList()
        if (missing.isEmpty()) return false

        missing.chunked(4).forEach { chunk ->
            coroutineScope {
                chunk.map { uri ->
                    async {
                        coversTried += uri
                        // A YouTube Music song has no engine record to ask; its
                        // cover is the one the store kept with the song.
                        val cover = if (YouTubeBackend.isSong(uri)) {
                            val track = store.trackOf(uri) ?: return@async
                            val rawCover = track.artworkUrl?.takeIf { it.isNotBlank() } ?: return@async
                            val upgraded = rawCover.atSize(COVER_SIZE)
                            if (upgraded != rawCover) {
                                store.updateTrack(track.copy(artworkUrl = upgraded))
                            }
                            upgraded
                        } else {
                            val sidecar = runCatching { NativeBridge.downloadState(uri) }.getOrNull().orEmpty()
                            mergeSidecarTrack(uri, sidecar, store.trackOf(uri))?.let { store.updateTrack(it) }
                            runCatching { JSONObject(sidecar).optString("coverUrl") }.getOrNull()
                                ?.takeIf { it.isNotBlank() }
                                ?: store.trackOf(uri)?.artworkUrl?.takeIf { it.isNotBlank() }
                                ?: return@async
                        }
                        DownloadExtras.keep(cover, "art")
                    }
                }.awaitAll()
            }
            delay(COVER_GAP_MS)
        }
        return true
    }

    /**
     * Fetches the words, cover and Canvas of songs that were downloaded without
     * them.
     *
     * Extras are normally taken as each track lands, which covers everything
     * downloaded from now on and nothing downloaded before — including every
     * track fetched by a build of this app that had no extras yet. Offline that
     * shows up as the one thing a listener notices immediately: a song playing
     * fine with a blank cover in the notification.
     *
     * Runs only once the queue has nothing left to fetch, so the music always
     * comes first, and a few at a time so a large library does not turn into a
     * burst of requests. A track is tried once per run whatever the outcome:
     * some songs simply have no Canvas and no lyrics, and asking about them
     * again on every turn of the loop would be a loop.
     *
     * @return true when it did something, so the caller comes back for more.
     */
    private suspend fun backfillExtras(): Boolean {
        if (extrasStalled >= EXTRAS_STALL) return false
        val missing = store.files.value.keys.asSequence()
            .filterNot(extrasTried::contains)
            .filter { needsExtras(it) }
            .take(EXTRAS_BATCH)
            .toList()
        if (missing.isEmpty()) return false

        for (uri in missing) {
            extrasTried += uri
            if (YouTubeBackend.isSong(uri)) {
                val track = store.trackOf(uri)
                val upgradedCover = track?.artworkUrl?.takeIf { it.isNotBlank() }?.atSize(COVER_SIZE)
                if (track != null && upgradedCover != null && upgradedCover != track.artworkUrl) {
                    store.updateTrack(track.copy(artworkUrl = upgradedCover))
                }
                upgradedCover?.let { runCatching { DownloadExtras.keep(it, "art") } }
                keepYouTubeLyrics(uri)
                if (needsArt(uri)) keepArt(uri, store.trackOf(uri))
                if (!noteStall(uri)) return false
                delay(TRACK_GAP_MS)
                continue
            }
            // No sidecar is not a reason to skip: it carries the cover url the
            // engine recorded, and everything else here — the words, the tall
            // picture — is asked for by name from the index instead.
            val sidecar = runCatching { NativeBridge.downloadState(uri) }.getOrNull() ?: "{}"
            mergeSidecarTrack(uri, sidecar, store.trackOf(uri))?.let { store.updateTrack(it) }
            keepExtras(uri, sidecar)
            if (!noteStall(uri)) return false
            delay(TRACK_GAP_MS)
        }
        return true
    }

    /**
     * Songs in a row that came out of [backfillExtras] still short of
     * something.
     *
     * A song with nothing to fetch is noted and does not come back, so a run
     * of them is not the catalogue: it is the asking that fails (no session,
     * Spotify refusing, a dead network that still reads as up). Each song was
     * still tried in turn, a second and more apiece, and a large library kept
     * "Finishing covers and lyrics" in the notification for hours, again on
     * every launch. Past a few, the pass is left for the next start of the app.
     */
    private var extrasStalled = 0

    /** Counts [uri] towards [extrasStalled]; false once the pass should stop. */
    private fun noteStall(uri: String): Boolean {
        extrasStalled = if (needsExtras(uri)) extrasStalled + 1 else 0
        if (extrasStalled < EXTRAS_STALL) return true
        android.util.Log.i("SquareDownloads", "extras: $EXTRAS_STALL songs in a row came back short, leaving the rest")
        return false
    }

    /**
     * Whether any downloaded song is still short of something.
     *
     * Asked from outside, because the queue only runs while there is audio to
     * fetch: a library that is fully downloaded never starts it, and the songs
     * fetched by a build that kept none of this would have waited for the next
     * playlist to be added. Reads the disk, so it belongs off the main thread.
     */
    fun anythingMissing(): Boolean = store.files.value.keys.any(::needsExtras)

    /** Whether the sleeve of a downloaded track is missing from the phone. */
    private fun needsCover(trackUri: String): Boolean {
        val cover = store.trackOf(trackUri)?.artworkUrl?.takeIf { it.isNotBlank() }
            ?: return !YouTubeBackend.isSong(trackUri)
        return DownloadExtras.fileOf(cover, "art") == null
    }

    /**
     * Whether anything a downloaded song is meant to carry is still missing.
     *
     * A download is the sleeve, the tall picture, the words and the Canvas as
     * much as it is the audio: offline those are the difference between the app
     * the listener uses and a list of file names. Each is checked on its own —
     * a song can perfectly well have its cover and no lyrics — and each is
     * checked as "has it been asked about", not "is there one": most of the
     * catalogue has no Canvas and no words, and a check for the answer itself
     * would ask about those songs for ever. See DownloadExtras.note.
     */
    private fun needsExtras(trackUri: String): Boolean =
        needsCover(trackUri) ||
            // Canvas is Spotify's; words and tall/sleeve artwork apply to both
            // sources so downloaded YouTube Music songs stay rich offline too.
            if (YouTubeBackend.isSong(trackUri)) {
                !DownloadExtras.asked("lyrics", trackUri) || needsArt(trackUri)
            } else {
                needsSpotifyExtras(trackUri)
            }

    private fun needsSpotifyExtras(trackUri: String): Boolean =
        !DownloadExtras.asked("lyrics", trackUri) ||
            !DownloadExtras.asked("canvas", trackUri) ||
            needsArt(trackUri) ||
            needsClip(trackUri)

    /** The tall picture: never asked for, or asked for and never fetched. */
    private fun needsArt(trackUri: String): Boolean {
        val kept = DownloadExtras.art(trackUri) ?: return true
        if (listOfNotNull(kept.first, kept.second).any { DownloadExtras.fileOf(it, "art") == null }) return true
        if (!wantsMotion()) return false
        // Asked before moving covers were kept, or one named and not here.
        val motion = DownloadExtras.motion(trackUri) ?: return true
        return motion.isNotBlank() && DownloadExtras.fileOf(motion, "video") == null
    }

    /** The Canvas answer is here, but the video it names is not. */
    private fun needsClip(trackUri: String): Boolean {
        val raw = DownloadExtras.canvas(trackUri) ?: return false
        val answer = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        val url = answer.optString("url").takeIf { it.isNotBlank() } ?: return false
        val kind = if (answer.optBoolean("isVideo", true)) "video" else "art"
        return DownloadExtras.fileOf(url, kind) == null
    }

    private enum class Outcome { DONE, FAILED, NOT_NOW, ACCOUNT }

    private suspend fun attempt(trackUri: String): Outcome {
        // A YouTube song or video is fetched here, never by the Spotify engine:
        // a video sent there waited on "Waiting for Spotify" for good (#159).
        if (YouTubeBackend.isSong(trackUri)) return attemptYouTube(trackUri)
        val kbps = settings.quality.value.kbps
        val outcome = runCatching {
            withContext(Dispatchers.IO) { NativeBridge.downloadTrack(trackUri, kbps) }
        }

        outcome.onSuccess { sidecar ->
            // How long the engine waited for the audio key, which is the one
            // measurement that says whether this queue is going too fast; see
            // [gap].
            noteKeyWait(runCatching { JSONObject(sidecar).optLong("keyWaitMs", 0L) }.getOrDefault(0L))
            store.onCompleted(trackUri, recordOf(sidecar, kbps))
            mergeSidecarTrack(trackUri, sidecar, store.trackOf(trackUri))?.let { store.updateTrack(it) }

            // Essential cover kept immediately for thumbnail (lightweight, ~30KB)
            val cover = runCatching { JSONObject(sidecar).optString("coverUrl") }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: store.trackOf(trackUri)?.artworkUrl
            if (cover != null) {
                runCatching { DownloadExtras.keep(cover, "art") }
            }

            // Heavy extras (lyrics, canvas video, apple art) run sequentially in the background
            // with a semaphore to prevent network/CPU saturation that slows down the UI.
            scope.launch {
                extrasSemaphore.withPermit {
                    keepRemainingExtras(trackUri)
                }
            }
            return Outcome.DONE
        }

        val reason = outcome.exceptionOrNull()?.message.orEmpty()
        // Not the track's fault either, and not something waiting fixes: see
        // stoppedForAccount. Playback reaching the same verdict counts too, so a
        // queue started after it does not spend minutes finding out again.
        if (reason.isAccountRefused() || (reason.isThrottled() && accountKnownRefused())) {
            store.clearProgress(trackUri)
            return Outcome.ACCOUNT
        }
        // Not the track's fault, so nothing is held against it: the pump will
        // find the same track pending on its next turn, once whatever went
        // missing is back.
        if (reason.isTransport()) {
            if (reason.isThrottled()) throttled = true
            store.clearProgress(trackUri)
            return Outcome.NOT_NOW
        }
        store.onFailed(trackUri, reason.ifEmpty { "download failed" })
        return Outcome.FAILED
    }

    /**
     * The same for a YouTube Music song, which is a file of its own rather than
     * the engine's; see YouTubeDownloads. Its cover, lyrics, and high-res art
     * are kept alongside it.
     */
    private suspend fun attemptYouTube(trackUri: String): Outcome {
        val outcome = runCatching {
            YouTubeDownloads.download(appContext, trackUri) { store.onProgress(trackUri, it) }
        }
        outcome.onSuccess { record ->
            store.onCompleted(trackUri, record)
            val track = store.trackOf(trackUri)
            val upgradedCover = track?.artworkUrl?.takeIf { it.isNotBlank() }?.atSize(COVER_SIZE)
            if (track != null && upgradedCover != null && upgradedCover != track.artworkUrl) {
                store.updateTrack(track.copy(artworkUrl = upgradedCover))
            }
            upgradedCover?.let { runCatching { DownloadExtras.keep(it, "art") } }
            scope.launch {
                extrasSemaphore.withPermit {
                    keepYouTubeLyrics(trackUri)
                    if (needsArt(trackUri)) keepArt(trackUri, store.trackOf(trackUri))
                }
            }
            return Outcome.DONE
        }

        val error = outcome.exceptionOrNull()
        store.clearProgress(trackUri)
        return when {
            // The queue itself stopping, which is not this song's doing.
            error is kotlinx.coroutines.CancellationException && !kotlin.coroutines.coroutineContext.isActive ->
                throw error
            // Taken off the list while it was coming.
            error is kotlinx.coroutines.CancellationException -> Outcome.FAILED
            // The network, which is worth another go once it is back.
            error is java.io.IOException && !online() -> {
                youTubeOffline = true
                Outcome.NOT_NOW
            }
            // With the network up, a song YouTube will not hand over — an
            // address that answers 403, a read that times out — is this
            // song's failure, and goes through the store's backoff like any
            // other. Waiting for it as for the network kept it at the head
            // of a one-at-a-time queue forever: two or three songs arrived
            // and the rest sat on "Cancel download" (#129).
            else -> {
                store.onFailed(trackUri, error?.message.orEmpty().ifEmpty { "download failed" })
                Outcome.FAILED
            }
        }
    }

    /**
     * Whether there is a network that says it reaches the internet.
     *
     * Not whether the system has validated it: behind a VPN or a private DNS
     * that check can fail on a network that works, and a YouTube song waited
     * for it for ever (#159, #162). An error on a network that is there goes
     * through the store's backoff instead, and is tried again.
     */
    private fun online(): Boolean {
        val manager = connectivity ?: return false
        val capabilities = manager.activeNetwork
            ?.let(manager::getNetworkCapabilities)
            ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Set when a YouTube song was held back for the network, not the engine. */
    @Volatile
    private var youTubeOffline = false

    /**
     * Everything a downloaded song carries besides the song: the sleeve, the
     * tall picture, the words and the Canvas.
     */
    private suspend fun keepExtras(trackUri: String, sidecar: String) {
        val cover = runCatching { JSONObject(sidecar).optString("coverUrl") }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: store.trackOf(trackUri)?.artworkUrl
        if (cover != null) {
            runCatching { DownloadExtras.keep(cover, "art") }
        }
        keepRemainingExtras(trackUri)
    }

    /**
     * The words of a YouTube Music song, kept with its download.
     *
     * Its cover was the only extra kept, and the words only when the song had
     * been played online with them on screen: a song downloaded and then
     * played offline had none, and "request again" did not ask either. Asked
     * from the same lyrics sources the player uses; a song with none is noted,
     * so it is not asked about on every run, and a failure to ask is not.
     */
    private suspend fun keepYouTubeLyrics(trackUri: String) {
        if (DownloadExtras.asked("lyrics", trackUri)) return
        val track = store.trackOf(trackUri) ?: return
        val query = dev.lelonio.square.backend.lyrics.LyricsQuery(
            trackUri,
            track.name.orEmpty(),
            track.artist.orEmpty(),
            track.durationMs ?: 0L,
        )
        val network = dev.lelonio.square.playback.NetworkWatch.turns
        runCatching { dev.lelonio.square.backend.lyrics.LyricsLibrary.forDownload(query) }
            .onSuccess { found ->
                if (found == null) {
                    // Only an answer is written down; see SpotifyLyrics.
                    if (!dev.lelonio.square.playback.NetworkWatch.gone &&
                        dev.lelonio.square.playback.NetworkWatch.turns == network
                    ) DownloadExtras.note("lyrics", trackUri)
                } else {
                    DownloadExtras.rememberLyrics(
                        trackUri,
                        lyricsJson.encodeToString(dev.lelonio.square.data.Lyrics.serializer(), found),
                    )
                }
            }
            .onFailure { android.util.Log.i("SquareDownloads", "lyrics for $trackUri: $it") }
    }

    private val lyricsJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    private suspend fun keepRemainingExtras(trackUri: String) {
        runCatching {
            val track = store.trackOf(trackUri)

            // The words, or a note that there are none; see SpotifyLyrics.
            if (!DownloadExtras.asked("lyrics", trackUri)) {
                dev.lelonio.square.backend.lyrics.SpotifyLyrics.keepForDownload(
                    dev.lelonio.square.backend.lyrics.LyricsQuery(
                        uri = trackUri,
                        title = track?.name.orEmpty(),
                        artist = track?.artist.orEmpty(),
                        durationMs = track?.durationMs ?: 0L,
                    ),
                )
            }

            // The Canvas: the answer as well as the video, because offline the
            // answer names a url that is nowhere and the player has no other
            // way to learn there is a clip at all.
            if (!DownloadExtras.asked("canvas", trackUri) || needsClip(trackUri)) {
                val clip = dev.lelonio.square.data.Catalog.canvas(trackUri)
                if (clip == null) {
                    DownloadExtras.note("canvas", trackUri)
                } else {
                    DownloadExtras.rememberCanvas(
                        trackUri,
                        JSONObject()
                            .put("url", clip.url)
                            .put("isVideo", clip.isVideo)
                            .toString(),
                    )
                    DownloadExtras.keep(clip.url, if (clip.isVideo) "video" else "art")
                }
            }

            // And the tall picture, which is what the player and the record's
            // own page are built around now. Spotify has no such thing, so this
            // is the other catalogue's — asked for here rather than when the
            // page opens, because offline is exactly when it cannot be asked.
            if (needsArt(trackUri)) keepArt(trackUri, track)
        }.onFailure {
            android.util.Log.i("SquareDownloads", "extras for $trackUri: $it")
        }
    }

    /**
     * The record's tall photograph and Apple's own scan of its sleeve.
     *
     * Matched on the record and its artist, and on the song itself when the
     * record cannot be found — which is the same pair of lookups the player
     * makes, so what lands here is what would have been shown online. Both
     * urls are filed against the track even when only one arrives, and the
     * answer is filed even when neither does: it is what stops the queue from
     * asking about this song again on its next turn.
     *
     * And the moving cover, while Apple's are the ones shown; see
     * DownloadExtras.keepMotion.
     */
    private suspend fun keepArt(trackUri: String, track: dev.lelonio.square.data.CatalogTrack?) {
        val artist = track?.artist.orEmpty()
        if (artist.isBlank()) {
            DownloadExtras.rememberArt(trackUri, null, null, "")
            return
        }

        val named = track?.album.orEmpty()
        val album = named.takeIf { it.isNotBlank() }
            ?.let { dev.lelonio.square.data.AppleCatalog.album(it, artist) }
        val cover = album?.coverUrl
            ?: dev.lelonio.square.data.AppleCatalog.song(track?.name.orEmpty(), artist, named)

        listOfNotNull(album?.heroUrl, cover).forEach {
            DownloadExtras.keep(it, "art")
            delay(COVER_GAP_MS)
        }
        // The moving cover too, where Apple's are the ones shown: offline, and
        // online for a song that is downloaded, the player draws what was kept
        // with it, and without this a downloaded song had a still sleeve where
        // the same song streamed moved. One file per record, shared by its
        // songs.
        val motion = album?.motionUrl?.takeIf { wantsMotion() }
        if (motion != null) DownloadExtras.keepMotion(motion)
        DownloadExtras.rememberArt(trackUri, album?.heroUrl, cover, album?.motionUrl.orEmpty())
    }

    /** Whether moving covers are Apple's and on, which is when they are kept. */
    private fun wantsMotion(): Boolean {
        val prefs = (appContext as? dev.lelonio.square.SquareApplication)?.preferences ?: return false
        return prefs.canvasEnabled.value &&
            prefs.animatedCoverSource.value == dev.lelonio.square.data.PreferencesStore.CoverSource.APPLE_MUSIC
    }

    /**
     * Whether a failure was about the app's own footing rather than the track.
     *
     * Matched on the engine's own words, which are stable strings on the Rust
     * side for exactly this reason.
     */
    private fun String.isTransport(): Boolean =
        contains("engine not started") ||
            contains("engine is reconnecting") ||
            contains("cancelled") ||
            isThrottled()

    /**
     * Whether Spotify is refusing to hand out keys.
     *
     * Says nothing about the track — the same song downloads fine a minute
     * later — so it must never count against it. The string is the engine's
     * own; see `KEY_THROTTLED` in downloads.rs.
     */
    private fun String.isThrottled(): Boolean = contains("audio keys are being refused")

    /** The engine's verdict that no key will come; `KEY_ACCOUNT_REFUSED` in downloads.rs. */
    private fun String.isAccountRefused(): Boolean = contains("this account is refused every audio key")

    /**
     * Whether playback already found Spotify refusing this account every key.
     *
     * The note LibrespotPlayer keeps for the same reason (its ACCOUNT_REFUSED),
     * forgotten there as soon as a song plays.
     */
    private fun accountKnownRefused(): Boolean =
        appContext.getSharedPreferences("square_keys", Context.MODE_PRIVATE)
            .getBoolean("account_refused", false)

    private fun recordOf(sidecar: String, requestedKbps: Int): DownloadStore.FileRecord {
        val json = runCatching { JSONObject(sidecar) }.getOrNull()
        val format = json?.optString("format").orEmpty()
        return DownloadStore.FileRecord(
            trackId = json?.optString("trackId").orEmpty(),
            format = format,
            bytes = json?.optLong("bytes") ?: 0L,
            // What was actually stored, not what was asked for. A track that
            // only exists at 160 must not look like a 320 download, or asking
            // for 320 again would never re-fetch anything.
            kbps = kbpsOf(format) ?: requestedKbps,
            downloadedAt = json?.optLong("downloadedAt") ?: System.currentTimeMillis(),
        )
    }

    private fun kbpsOf(format: String): Int? = when {
        format.endsWith("_96") -> 96
        format.endsWith("_160") || format.endsWith("_160_ENC") -> 160
        format.endsWith("_256") -> 256
        format.endsWith("_320") -> 320
        else -> null
    }

    // -------------------------------------------------------------- the link

    private enum class Link { NONE, METERED, UNMETERED }

    private fun link(): Link {
        val manager = connectivity ?: return Link.NONE
        val capabilities = manager.activeNetwork
            ?.let(manager::getNetworkCapabilities)
            ?: return Link.NONE
        val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val isWifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val isEthernet = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val isCellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)

        if (!hasInternet && !validated && !isWifi && !isEthernet && !isCellular) {
            return Link.NONE
        }
        return if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) || isWifi || isEthernet) {
            Link.UNMETERED
        } else {
            Link.METERED
        }
    }

    /**
     * Whether a download asked for now would wait for Wi‑Fi rather than start.
     *
     * Read off the connection as it is, not the watched one: the watch runs
     * only while the queue does, and this is asked before it starts.
     */
    fun waitsForWifi(): Boolean = settings.wifiOnly.value && link() == Link.METERED

    /** Null when downloading may go ahead, otherwise what it is waiting for. */
    private fun allowed(): Waiting? {
        if (dev.lelonio.square.playback.OfflineMode.active.value) return Waiting.NETWORK
        return when (_link.value) {
            Link.NONE -> Waiting.NETWORK
            Link.METERED -> if (settings.wifiOnly.value) Waiting.WIFI else null
            Link.UNMETERED -> null
        }
    }

    private suspend fun awaitAllowed() {
        // Suspend without polling: combine state flows and resume the
        // moment conditions permit downloading.
        combine(_link, settings.wifiOnly, dev.lelonio.square.playback.OfflineMode.active) { link, wifiOnly, offline ->
            if (offline) return@combine false
            when (link) {
                Link.NONE     -> false
                Link.METERED  -> !wifiOnly
                Link.UNMETERED -> true
            }
        }.first { allowed -> allowed }
    }

    private fun holdWatch() {
        if (watching) return
        watching = true
        runCatching { connectivity?.registerDefaultNetworkCallback(networkCallback) }
        _link.value = link()
    }

    private fun releaseWatch() {
        if (!watching) return
        watching = false
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
    }

    private fun publish(waiting: Waiting?, currentTrackUri: String? = null) {
        // What this run set out to fetch, not everything the phone holds.
        //
        // The count used to be every track claimed by every playlist kept
        // offline, downloaded or not, so someone with five hundred songs on
        // the phone who added one playlist watched "500 of 530": a bar that
        // begins nearly full and a number that says nothing about the wait
        // they are actually in. What is added while the run is going is added
        // to it, so a second playlist asked for halfway through lengthens the
        // same count rather than starting another one.
        run.addAll(store.pending())
        val files = store.files.value
        val trackTitle = currentTrackUri?.let { store.trackOf(it)?.name }?.takeIf { it.isNotBlank() }
        _status.value = Status(
            running = true,
            done = run.count(files::containsKey),
            total = run.size,
            currentTitle = trackTitle,
            waiting = waiting,
        )
    }

    internal companion object {
        /**
         * One at a time, with a pause between tracks.
         *
         * Not a throughput decision — two were comfortably faster. Spotify
         * hands out one decryption key per file and refuses them when a session
         * asks too quickly, and a playlist fetched two at a time with no pause
         * tripped that within a dozen songs: librespot then sat out hold-offs
         * of twenty and thirty seconds, and the whole queue was slower than if
         * it had never hurried. This pace stays under it.
         */
        const val PARALLEL = 1

        /** Between one track and the next, to stay under the key limiter. */
        const val TRACK_GAP_MS = 1_200L

        /** A key that took this long was one the limiter held back. */
        const val KEY_WAIT_SLOW_MS = 1_500L

        /**
         * As slow as the pacing is ever allowed to get.
         *
         * Higher than it looks reasonable on purpose: a refusal costs the
         * session a hold of three seconds, then six, then twelve, so a gap that
         * trips the limiter is far more expensive than one that waits. Twenty
         * seconds of patience beats twenty-one seconds of holds and a queue
         * that also stops the music from starting.
         */
        const val MAX_GAP_MS = 8_000L

        /** Clean fetches before the gap is allowed to halve again. */
        const val CLEAN_RUN = 6

        /** How many songs' extras are caught up on in one turn of the loop. */
        const val EXTRAS_BATCH = 5

        /** Songs in a row short of something after asking; see extrasStalled. */
        const val EXTRAS_STALL = 8

        /** Covers are small, so more of them fit in a turn. */
        const val COVER_BATCH = 12
        const val COVER_GAP_MS = 80L

        /** The first wait after a refusal, and the longest it grows to. */
        const val COOL_OFF_MS = 60_000L
        const val MAX_COOL_OFF_MS = 180_000L



        /** How long to leave the engine alone before asking it again. */
        const val ENGINE_POLL_MS = 3_000L

        /** So a queue asleep on a long backoff still notices a new playlist. */
        const val MAX_SLEEP_MS = 30_000L

        internal fun mergeSidecarTrack(
            trackUri: String,
            sidecar: String,
            existing: CatalogTrack?,
        ): CatalogTrack? {
            if (sidecar.isBlank()) return existing
            val json = runCatching { JSONObject(sidecar) }.getOrNull() ?: return existing
            val name = json.optString("name").trim()
            val album = json.optString("album").trim()
            val durationMs = json.optLong("durationMs", 0L).coerceAtLeast(0L)
            val explicit = json.optBoolean("isExplicit", false)
            val coverUrl = json.optString("coverUrl").trim()
            val artistsArray = json.optJSONArray("artists")
            val artists = buildList {
                if (artistsArray != null) {
                    for (i in 0 until artistsArray.length()) {
                        val obj = artistsArray.optJSONObject(i) ?: continue
                        val artistName = obj.optString("name").trim()
                        if (artistName.isEmpty()) continue
                        val artistUri = obj.optString("uri").trim().takeIf { it.isNotEmpty() }
                        add(CatalogArtist(name = artistName, uri = artistUri))
                    }
                }
            }
            val artistJoined = artists.joinToString(", ") { it.name }
            val firstArtistUri = artists.firstOrNull()?.uri

            if (existing == null) {
                if (name.isBlank() && artistJoined.isBlank() && coverUrl.isBlank()) return null
                return CatalogTrack(
                    uri = trackUri,
                    name = name,
                    artist = artistJoined,
                    artistUri = firstArtistUri,
                    artists = artists,
                    album = album,
                    durationMs = durationMs,
                    explicit = explicit,
                    artworkUrl = coverUrl.takeIf { it.isNotBlank() },
                )
            }
            return existing.copy(
                name = existing.name.ifBlank { name },
                artist = existing.artist.ifBlank { artistJoined },
                artistUri = existing.artistUri?.takeIf { it.isNotBlank() } ?: firstArtistUri,
                artists = existing.artists.ifEmpty { artists },
                album = existing.album.ifBlank { album },
                durationMs = if (existing.durationMs > 0L) existing.durationMs else durationMs,
                explicit = existing.explicit || explicit,
                artworkUrl = coverUrl.takeIf { it.isNotBlank() }
                    ?: existing.artworkUrl?.takeIf { it.isNotBlank() },
            )
        }
    }
}

package dev.lelonio.square.playback.soloist

import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.lelonio.square.playback.AudioEffects
import dev.lelonio.square.playback.core.FileVoice
import dev.lelonio.square.playback.core.Turns
import dev.lelonio.square.ui.EXTRA_ALBUM_URI
import dev.lelonio.square.ui.EXTRA_ARTIST_NAMES
import dev.lelonio.square.ui.EXTRA_ARTIST_URI
import dev.lelonio.square.ui.EXTRA_ARTIST_URIS
import dev.lelonio.square.ui.EXTRA_CONTEXT_ORDERED
import dev.lelonio.square.ui.EXTRA_CONTEXT_URI
import dev.lelonio.square.ui.EXTRA_EXPLICIT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/**
 * Spotify Soloist as this phone's player.
 *
 * Soloist's queue is the queue: what played, what plays and what comes next
 * are read from it (SoloistEngine.State) and shown as they are, the way
 * Spotify's apps show a Connect device's. Square starts a context or a list
 * with a Connect `play`, and everything else is Soloist's own: skips, the
 * songs queued by hand, shuffle and repeat.
 *
 * Until Soloist plays something of this phone's, what is shown is a queue
 * waiting to be sent ([local]): the one put back when the app opens, one just
 * chosen, or the one left here when the music went to another device. Play
 * sends it, at the song and the time shown.
 *
 * Songs cannot be moved or taken out of Soloist's queue; the WebSocket has no
 * way to say it.
 */
@UnstableApi
class SoloistPlayer(
    private val context: Context,
    looper: Looper,
    /** The songs of a context, as queue items; see [adoptAccount]. */
    private val resolve: suspend (contextUri: String?, trackUri: String) -> List<MediaItem>?,
    /** A song that plays from a download, on librespot, not here. */
    private val playsElsewhere: (uri: String) -> Boolean = { false },
    /** Hands the list over to the player [playsElsewhere] means, at a song of it. */
    private val elsewhere: (items: List<MediaItem>, index: Int, positionMs: Long, playing: Boolean) -> Unit =
        { _, _, _, _ -> },
    /**
     * Songs played from their file here, while Soloist waits on them with the
     * queue; see docs/playback-core.md. Null: handed over, as above.
     */
    private val fromFile: ((uri: String) -> Boolean)? = null,
    /** librespot's output, which the files are heard on. */
    private val fileOutput: dev.lelonio.square.playback.AudioOutput? = null,
) : SimpleBasePlayer(looper) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = android.os.Handler(Looper.getMainLooper())
    private val output = SoloistAudio.output

    private var state = SoloistEngine.State()

    /** A queue waiting to be sent to Soloist; null when Soloist's is shown. */
    private var local: List<MediaItem>? = null
    private var localIndex = 0
    private var localPosition = 0L

    /** Whether the last play sent has been taken by Soloist. */
    private var delivered = false
    private var deliveredAt = 0L

    /** The song Soloist had when the last play went out; see [lastNamed]. */
    private var sentOver: String? = null

    /** The play that went out, until Soloist names the song it started. */
    private var sentUri: String? = null
    private var sentContext: String? = null
    private var sentSerial = -1
    private var sentAt = 0L
    private var sentPosition = -1L
    private var sentPaused = false

    /** Songs already asked of the catalogue; see [describeUnknown]. */
    private val asked = mutableSetOf<String>()

    /**
     * Soloist's state as it was when a dissolve began, shown until the new
     * song is heard: Soloist names the new song at once and the music is
     * still the old one fading for a second or so.
     */
    private var frozen: SoloistEngine.State? = null
    private val thaw = Runnable { unfreeze() }

    private var wantPlay = false
    private var prepared = false

    /**
     * A skip by hand, shown at once: the song it goes to, at its start, in
     * the list as it was, until Soloist plays it (or a few seconds pass).
     * Waited for, the old song stayed on screen, its time running, for as
     * long as Soloist took to load the new one.
     */
    private class Skip(
        /** The list shown when the skips began, which [index] is into. */
        val items: List<MediaItem>,
        /** Soloist's state when the skips began: what [index] is reckoned from. */
        val base: SoloistEngine.State,
        val index: Int,
        val uri: String,
    )

    private var skipping: Skip? = null

    /** The last of a run of skips, sent once the taps stop; see [skipTo]. */
    private var skipJob: kotlinx.coroutines.Job? = null
    private val skipExpired = Runnable {
        if (skipping != null) {
            skipping = null
            invalidateState()
        }
    }

    /** The play on its way to Soloist; a later one cancels it. */
    private var sendJob: kotlinx.coroutines.Job? = null

    /** When the last play went out; see [send]. */
    private var lastSendAt = 0L

    /**
     * A change of song this player asked for, from when it asked: Soloist's
     * song is shown waiting (buffering, its time at its start) until the
     * music after the change has begun. The old song's tail, a load, a
     * silence: none of it is the new song's time.
     */
    private var awaitSince = 0L
    private var awaitSerial = -1

    /** Where the song began was learned after its time was given out: said as a jump. */
    private var resync = false

    /** Looks again once a song waited for may be shown playing regardless. */
    private val recheck = Runnable { invalidateState() }

    /**
     * Whether Soloist says it plays and no music has come of it for a while:
     * the rest of the song did not load. It goes on saying "playing", not
     * "buffering", and the time, which stands with the music, was run on by
     * whatever shows it and jumped back every few seconds.
     */
    private var ranDry = false

    /** The music clock at the last look, and since when it has stood there. */
    private var musicAt = 0.0
    private var musicSince = 0L
    private var watchingMusic = false

    private val musicWatch = object : Runnable {
        override fun run() {
            val due = wantPlay && state.playing && local == null && !inFile && !early &&
                mirrored() == null && !awaitingSong()
            val now = android.os.SystemClock.elapsedRealtime()
            val at = SoloistAudio.audiblePlayedMs()
            if (!due || kotlin.math.abs(at - musicAt) >= 1) {
                musicAt = at
                musicSince = now
            }
            val dry = due && now - musicSince >= DRY_MS
            if (dry != ranDry) {
                ranDry = dry
                resync = true
                invalidateState()
            }
            watchingMusic = wantPlay && state.playing
            if (watchingMusic) main.postDelayed(this, MUSIC_WATCH_MS)
        }
    }

    private fun watchMusic() {
        if (watchingMusic || !wantPlay || !state.playing) return
        watchingMusic = true
        musicSince = android.os.SystemClock.elapsedRealtime()
        main.postDelayed(musicWatch, MUSIC_WATCH_MS)
    }

    /** Stopped for another player: Soloist's own play meanwhile is not the listener's. */
    private var stoppedForOther = false

    private fun lower(factor: Float) {
        output.lower(factor)
        fileOutput?.lower(factor)
    }

    /**
     * Down to silence over [durationMs], then paused: the end of a sleep timer.
     * By lowering the output, since Soloist has no volume of its own to turn
     * down.
     */
    suspend fun fadeOutAndPause(durationMs: Long) {
        if (!isPlaying || isRemotePlayback) return pause()
        val steps = (durationMs / SLEEP_STEP_MS).coerceAtLeast(1).toInt()
        try {
            for (step in 1..steps) {
                lower(1f - step.toFloat() / steps)
                kotlinx.coroutines.delay(durationMs / steps)
            }
            pause()
            // The pause has a fade of its own: back up before it is over, the
            // music would be heard once more.
            kotlinx.coroutines.delay(SLEEP_SETTLE_MS)
        } finally {
            // Also when the timer is turned off on the way down.
            lower(1f)
        }
    }

    /**
     * Audio focus, as the Spotify engine's player keeps it.
     *
     * Soloist's sound comes out of this app like any other, but nothing asked
     * the system for focus while it played: a WhatsApp voice note played over
     * the music instead of lowering it, and the engine's player, still holding
     * the focus from before, answered a navigation prompt in Soloist's place
     * and left it stopped. Asked for here when Soloist is told to play, let go
     * when it is told to stop.
     */
    private val focus = dev.lelonio.square.playback.AudioFocusController(
        context,
        onPause = { pauseForFocus() },
        onResume = { resumeAfterFocus() },
        onDuck = { ducked ->
            output.duck(ducked)
            fileOutput?.duck(ducked)
        },
        pauseOnLoss = {
            (context.applicationContext as? dev.lelonio.square.SquareApplication)
                ?.preferences?.pauseForOtherApps?.value != false
        },
        isPlaying = { wantPlay },
    )

    /** Another app has the sound for a moment: stopped, without letting go of the focus. */
    private fun pauseForFocus() {
        if (!wantPlay) return
        dropLead()
        if (inFile || early) {
            wantPlay = false
            if (early) {
                turns = turns.copy(want = false)
                voice?.pause()
                invalidateState()
            } else {
                turn(Turns.Event.Pause)
            }
            return
        }
        SoloistAudio.pauseNow()
        if (local == null) hold(false, null)
        wantPlay = false
        if (local == null || sentUri != null) SoloistEngine.pause()
        invalidateState()
    }

    /** The focus is back after a pause it caused. */
    private fun resumeAfterFocus() {
        if (wantPlay) return
        handleSetPlayWhenReady(true)
    }

    /**
     * What a button asked for, shown at once and until Soloist says it too
     * (or a few seconds pass): Soloist's events in between still carry the
     * state from before, and following them made pause flick back to play
     * and the bar jump back before it went where it was sent.
     */
    private var lastItems: List<MediaItem> = emptyList()
    private var lastIndex = 0

    private var heldPlay: Boolean? = null
    private var heldPosition: SoloistEngine.Anchor? = null
    private var heldAt = 0L

    /** [heldAt] on the clock libpulse's words are timed on; see [crossfade]. */
    private var heldElapsed = 0L

    private fun hold(play: Boolean?, positionMs: Long?) {
        val now = System.currentTimeMillis()
        if (play != null) heldPlay = play
        val position = positionMs ?: currentPosition()
        // Still at the start of a song not heard yet: the music going out is
        // not its own, and the place held does not run on it.
        val playing = (heldPlay ?: wantPlay) && !awaitingSong()
        heldPosition = if (positionMs != null) SoloistEngine.Anchor(position, now, if (playing) 1.0 else 0.0, asked = true)
        else SoloistEngine.Anchor.heardAt(position, if (playing) 1.0 else 0.0)
        heldAt = now
        heldElapsed = android.os.SystemClock.elapsedRealtime()
    }

    /** Lets go of what was held once Soloist agrees, or after a while regardless. */
    private fun release(next: SoloistEngine.State, was: SoloistEngine.State) {
        if (heldPlay == null && heldPosition == null) return
        val expired = System.currentTimeMillis() - heldAt > HOLD_MS
        if (expired || next.trackSerial != was.trackSerial || local != null) {
            heldPlay = null
            heldPosition = null
            return
        }
        heldPlay?.let { if (next.playing == it && next.status != "buffering") heldPlay = null }
        val held = heldPosition
        val anchor = next.anchor
        if (held != null && anchor != null && anchor != was.anchor && anchor.atMs >= heldAt &&
            kotlin.math.abs(anchor.now() - held.now()) < 1500 && next.status != "buffering"
        ) {
            heldPosition = null
        }
    }
    private var parameters = PlaybackParameters(AudioEffects.speed.value, AudioEffects.pitch.value)

    /**
     * What the player starts with: the engine, and the flows it follows.
     *
     * Run from the init block at the foot of the class, after every property
     * is set: the state flow is collected on the main thread at once, so
     * [follow] ran inside the constructor, and a property declared below the
     * old init block (the labels map) was still null in it.
     */
    private fun begin() {
        SoloistEngine.start(context)
        scope.launch { SoloistEngine.state.collect(::follow) }
        scope.launch { SoloistEngine.restarted.drop(1).collect { if (local != null) send() } }
        scope.launch {
            SoloistEngine.automixing.collect { dev.lelonio.square.playback.Mixes.soloistMixing(it) }
        }
        scope.launch {
            SoloistAudio.newSongHeard.drop(1).collect {
                // The new song begins under the old one now, not when Soloist
                // said it began: its time runs from here, as the engine has
                // put it already (see SoloistEngine.audioBegan), from the
                // moment libpulse said it rather than from this later one.
                // Shown once that music is out of the speaker, not as it
                // reaches Square: the output's own length after it.
                dissolveAt = SoloistAudio.playedMs()
                dissolveSince = android.os.SystemClock.elapsedRealtime()
                android.util.Log.i("SoloistPlayer", "new song in the dissolve (libpulse ahead ${SoloistAudio.aheadMs} ms)")
                main.removeCallbacks(dissolveHeard)
                main.post(dissolveHeard)
            }
        }
        bindEffects()
        // Another device starting or stopping, or its volume moving, changes
        // what the session says of itself; see remoteTarget.
        scope.launch {
            kotlinx.coroutines.flow.combine(
                dev.lelonio.square.data.RemoteConnect.elsewhereActive,
                dev.lelonio.square.data.RemoteConnect.devices,
            ) { elsewhere, devices -> elsewhere to devices.firstOrNull { it.active }?.let { it.id to it.volume } }
                .collect {
                    main.post {
                        // Another device's music after all: the file gives way.
                        behind?.takeIf { inFile && elsewhere() }?.let { was ->
                            keepAsLocal(was)
                            wantPlay = false
                        }
                        invalidateState()
                    }
                }
        }
        if (!adoptedAtLaunch) {
            adoptedAtLaunch = true
            scope.launch { adoptAccount() }
        }
    }

    // ----------------------------------------------------------------- files

    private var turns = Turns.State()
    private val changes = dev.lelonio.square.playback.core.Changes()

    private val voice: FileVoice? = fromFile?.let {
        FileVoice(
            post = { main.post(it) },
            heard = { event -> turn(event) },
            changed = {
                fileHeard()
                invalidateState()
            },
            rate = { AudioEffects.speed.value },
            ear = fileOutput?.let { out ->
                object : FileVoice.Ear {
                    override fun place(uri: String, since: Long) = out.placeIn(uri, since)
                    override fun last() = out.lastPlace()
                }
            },
        ).also { made -> FileVoice.current = made }
    }

    /** A song is being played from its file; Soloist, on it too, waits. */
    private val inFile: Boolean get() = turns.file && local == null

    /**
     * The song of a list still on its way to Soloist is playing already, from
     * its file: it needs nothing of Soloist's, and a second or more of silence
     * was the wait for it.
     */
    private val early: Boolean get() = voice?.uri != null && voice.uri == local?.getOrNull(localIndex)?.mediaId

    /** The file started ahead of Soloist, which is not to be loaded again as it gets there. */
    private var startedFile: String? = null

    /** A file that would not play; streamed. */
    private var refusedFile: String? = null

    private fun hasFile(uri: String): Boolean = uri != refusedFile && fromFile?.invoke(uri) == true

    /** The song librespot is playing becomes this player's, with no stop; see PlaybackService.handOver. */
    fun adoptFile(uri: String, positionMs: Long) {
        voice?.adopt(uri, positionMs, local?.getOrNull(localIndex)?.mediaMetadata?.extras?.getString(EXTRA_CONTEXT_URI))
        filePlaying = true
        startedFile = uri
        sayFileQuality()
    }

    /** The file of the list being sent, started now. */
    private fun startFile(uri: String, position: Long, contextUri: String?) {
        val voice = voice ?: return
        startedFile = uri
        tail?.cancel()
        val skip = skipFade()
        if (voice.uri != uri) voice.load(uri, wantPlay, position, contextUri)
        if (wantPlay && skip > 0 && state.playing && !SoloistAudio.hushed) {
            // The streamed song left behind, under it: Soloist lets go of it
            // as soon as it has the list, half a second or so from now.
            output.fadeOutThen(minOf(skip, FILE_SKIP_FADE_MS)) {}
            overlap?.cancel()
            overlap = scope.launch {
                kotlinx.coroutines.delay(minOf(skip, FILE_SKIP_FADE_MS))
                overlap = null
                SoloistAudio.hush(true)
            }
        } else {
            SoloistAudio.hush(true)
        }
    }

    /** A file's word while its list is still on its way to Soloist. */
    private fun earlyWord(event: Turns.Event) {
        val list = local ?: return
        when (event) {
            is Turns.Event.FileEnded -> {
                if (localIndex >= list.lastIndex) return
                localIndex++
                localPosition = 0
            }
            is Turns.Event.FileFailed -> refusedFile = event.uri
            else -> return
        }
        sentUri = null
        send()
    }

    /** Where a play sent asked its song to start, for a file to; used once. */
    private var fileStart: Pair<String, Long>? = null

    /** The last file's end still going out while Soloist loads the next song. */
    private var tail: kotlinx.coroutines.Job? = null

    /**
     * Soloist's queue as it was, while a file plays and Soloist is not the
     * account's player for want of a network, or not running at all.
     *
     * It is no other device's music then, and the file needs neither: taken
     * for one, a song from its file stopped the moment the Wi-Fi went.
     */
    private var behind: SoloistEngine.State? = null

    private var activatedAt = 0L

    private fun elsewhere(): Boolean = dev.lelonio.square.data.RemoteConnect.elsewhereActive.value ||
        dev.lelonio.square.data.RemoteConnect.devices.value.any { it.active && it.id != SoloistEngine.deviceId }

    /** Whether [next] is Soloist gone from behind a file, which goes on without it. */
    private fun lostBehindFile(next: SoloistEngine.State): Boolean {
        if (!inFile || elsewhere()) return false
        if (next.running && next.active) {
            // Back, and where it was: the queue is its own again. Back on
            // another song (it took up something older), the list is sent to
            // it again when the file ends; see [goOnWithout].
            val was = behind ?: return false
            if (next.uri != was.uri) return true
            android.util.Log.i("SoloistPlayer", "Soloist is back behind the file")
            behind = null
            was.uri?.let { changes.again(it, next.trackSerial) }
            return false
        }
        if (behind == null) {
            if (!state.active) return false
            android.util.Log.i("SoloistPlayer", "Soloist lost behind the file, which goes on")
            behind = state
        }
        state = next
        // Signed in again: the account's player again, still waiting.
        val now = android.os.SystemClock.elapsedRealtime()
        if (next.loggedIn && !dev.lelonio.square.playback.NetworkWatch.gone && now - activatedAt > ACTIVATE_EVERY_MS) {
            activatedAt = now
            thread(name = "soloist-back") { SoloistEngine.activate() }
        }
        invalidateState()
        return true
    }

    /** With Soloist not there to be told next, its queue as it was is sent to it, [by] songs on. */
    private fun goOnWithout(from: SoloistEngine.State, index: Int) {
        keepAsLocal(from)
        localIndex = index.coerceIn(0, maxOf(0, (local?.size ?: 1) - 1))
        localPosition = 0
        wantPlay = true
        android.util.Log.i("SoloistPlayer", "the queue goes to Soloist again, at ${local?.getOrNull(localIndex)?.mediaId}")
        send()
        invalidateState()
    }

    /** What plays now is a song's file, which needs no network. */
    val playsFile: Boolean get() = inFile || early

    /** The whole queue and where in it the song shown is; null for an empty one. */
    fun wholeList(): Pair<List<MediaItem>, Int>? {
        val uri = showing().getOrNull(currentIndex())?.mediaId ?: return null
        return handOverList(uri) ?: (showing() to currentIndex())
    }

    /**
     * The songs of [whole] that are on this phone, around the one at [at] or
     * the next of them, for librespot to go on with offline; null for none.
     */
    fun offlineList(whole: List<MediaItem>, at: Int, here: (String) -> Boolean): Pair<List<MediaItem>, Int>? {
        val before = whole.take(at).filter { here(it.mediaId) }
        val after = whole.drop(at).filter { here(it.mediaId) }
        return if (after.isEmpty()) null else (before + after) to before.size
    }

    /** The file goes on in librespot's own hands: not stopped as this player goes. */
    fun giveFile() {
        voice?.leave()
        startedFile = null
        turns = Turns.State()
        filePlaying = false
    }

    /**
     * The streamed song a file comes in over: its last seconds are with
     * libpulse already, and go on, fading, for as long as they last. Soloist
     * is hushed and told to wait only then: at once, they went with it.
     */
    private var overlap: kotlinx.coroutines.Job? = null

    /** How much of the old song is left to fade under the file about to be loaded; used once. */
    private var overlapMs = 0L

    /** How long before the end of a streamed song the file after it comes in. */
    private fun fileLeadMs(uri: String): Long = when {
        !hasFile(uri) -> 0
        // Soloist's own transition is in the music already.
        SoloistEngine.ownCrossfade || SoloistEngine.automixing.value ||
            dev.lelonio.square.playback.Mixes.playing.value -> 0
        else -> crossfadeMs()
    }

    private fun fadeOutUnderFile(ms: Long) {
        overlap?.cancel()
        android.util.Log.i("SoloistPlayer", "the file comes in over the last $ms ms")
        output.fadeOutThen(ms) {}
        overlap = scope.launch {
            kotlinx.coroutines.delay(ms)
            holdSoloist()
        }
    }

    /** The file come in over the end of the streamed song, Soloist still to go on to it; see [leadInto]. */
    private var lead: String? = null

    /** The fade between songs skipped by hand, 0 for none. */
    private fun skipFade(): Long =
        (context.applicationContext as? dev.lelonio.square.SquareApplication)?.preferences?.skipFadeMs()?.toLong() ?: 0
    private var leadUntil = 0L

    /**
     * The next song's file starts now, [ms] before the streamed song's end,
     * and the two dissolve. What is left of the streamed song is in libpulse
     * already, so nothing is asked of Soloist: it goes on to the file's song by
     * itself as this one ends, heard by nobody, and is stopped there. Left to
     * that moment, which it says only as it comes, the file came in over the
     * last half second.
     */
    private fun leadInto(uri: String, ms: Long) {
        val voice = voice ?: return
        android.util.Log.i("SoloistPlayer", "crossfade into a file: $uri over the last $ms ms")
        lead = uri
        leadUntil = android.os.SystemClock.elapsedRealtime() + ms
        startedFile = uri
        tail?.cancel()
        fileOutput?.riseOver(ms)
        voice.load(uri, true, 0L, state.contextUri)
        output.fadeOutThen(ms) {}
    }

    /** The dissolve called off: paused, sought or skipped in the middle of it, or another song came. */
    private fun dropLead() {
        // The other way round: the file's end still under the streamed song.
        if (tail?.isActive == true && voice?.uri == null) {
            tail?.cancel()
            fileOutput?.fadeOutThen(SHORT_FADE_MS) { main.post { if (voice?.uri == null) voice?.stop() } }
        }
        lead ?: return
        android.util.Log.i("SoloistPlayer", "crossfade into a file called off")
        lead = null
        leadUntil = 0
        startedFile = null
        voice?.stop()
        noFileQuality()
        output.finishTrackChange()
    }

    /** Soloist hushed and waiting, now. */
    private fun holdSoloist() {
        overlap?.cancel()
        overlap = null
        SoloistAudio.hush(true)
        SoloistAudio.pauseAskedAt = android.os.SystemClock.elapsedRealtime()
        SoloistEngine.pause()
    }

    /** Soloist's word on the song, once its music is what is heard. */
    private fun turned() {
        if (fromFile == null || local != null || frozen != null || !state.active) return
        val uri = state.uri ?: return
        turns = turns.copy(repeatOne = state.repeat == "track")
        turn(Turns.Event.Soloist(uri, changes.of(uri, state.trackSerial), state.playing))
        if (turns.file) wantPlay = turns.want
    }

    private fun turn(event: Turns.Event) {
        fromFile ?: return
        if (local != null) return earlyWord(event)
        if (lead != null) {
            when (event) {
                is Turns.Event.Soloist -> when {
                    event.uri == lead && event.serial != turns.serial -> Unit
                    event.serial != turns.serial || !event.playing -> dropLead()
                }
                // The file's own word, Soloist not there yet.
                is Turns.Event.FileFailed -> if (!turns.file) return dropLead()
                is Turns.Event.FileEnded -> if (!turns.file) return
                else -> dropLead()
            }
        }
        behind?.let { was ->
            val on = when {
                event is Turns.Event.FileEnded && event.uri == turns.uri && !turns.repeatOne -> 1
                event is Turns.Event.FileFailed && event.uri == turns.uri -> 1
                else -> 0
            }
            if (on > 0) return goOnWithout(was, was.previous.size + on)
        }
        val was = turns
        val step = Turns.step(turns, event, ::hasFile)
        turns = step.state
        if (was.file != turns.file || was.serial != turns.serial) {
            android.util.Log.i("SoloistPlayer", "turn: ${turns.uri} ${if (turns.file) "from its file" else "streamed"}, ${step.commands}")
        }
        if (dev.lelonio.square.BuildConfig.GLASS_FLAGS && was.serial != turns.serial) noteTraffic()
        step.commands.forEach(::obey)
        if (turns.file) lead = null
        if (turns.file) wantPlay = turns.want
        invalidateState()
    }

    private var received = 0L
    private var receivedFor: String? = null

    /** Dev builds: what the app, Soloist with it, took from the network during each song. */
    private fun noteTraffic() {
        val now = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())
        receivedFor?.let { android.util.Log.i("SoloistPlayer", "traffic: ${(now - received) / 1024} KB during $it") }
        received = now
        receivedFor = "${turns.uri} ${if (turns.file) "(file)" else "(streamed)"}"
    }

    private fun obey(command: Turns.Command) {
        val voice = voice ?: return
        when (command) {
            Turns.Command.SoloistPlay -> SoloistEngine.resume()
            // It waits once the end of its last song has gone out.
            Turns.Command.SoloistPause -> if (overlap == null) {
                SoloistAudio.pauseAskedAt = android.os.SystemClock.elapsedRealtime()
                SoloistEngine.pause()
            }
            Turns.Command.SoloistNext -> SoloistEngine.next()
            Turns.Command.SoloistPrevious -> SoloistEngine.previous()
            is Turns.Command.SoloistSeek -> SoloistEngine.seek(command.positionMs)
            is Turns.Command.SoloistHeard -> {
                val over = overlapMs
                overlapMs = 0
                overlap?.cancel()
                overlap = null
                val leading = leadUntil - android.os.SystemClock.elapsedRealtime()
                if (!command.heard && lead != null && leading > 0) {
                    // Fading under the file already; see leadInto.
                    overlap = scope.launch {
                        kotlinx.coroutines.delay(leading)
                        holdSoloist()
                    }
                } else if (!command.heard && over >= OVERLAP_MIN_MS && turns.want) {
                    fadeOutUnderFile(over)
                } else if (!command.heard && turns.want && !SoloistAudio.hushed && skipFade() > 0) {
                    // Skipped by hand into a file: the streamed song goes as it
                    // does into another, and was cut off.
                    fadeOutUnderFile(minOf(skipFade(), FILE_SKIP_FADE_MS))
                } else {
                    SoloistAudio.hush(!command.heard)
                }
                if (command.heard) noFileQuality()
            }
            is Turns.Command.FileLoad -> {
                tail?.cancel()
                val started = startedFile
                startedFile = null
                if (started == command.uri && voice.uri == command.uri) {
                    fileStart = null
                    return
                }
                val start = fileStart?.takeIf { it.first == command.uri }?.second
                    // Taken up from another device, in the middle of it.
                    ?: state.anchor?.positionMs?.takeIf { state.anchorUri == command.uri && it > FILE_FROM_START_MS }
                    ?: 0L
                fileStart = null
                voice.load(command.uri, command.play, start, state.contextUri)
            }
            Turns.Command.FilePlay -> voice.play()
            Turns.Command.FilePause -> {
                if (overlap != null) holdSoloist()
                voice.pause()
            }
            Turns.Command.FileStop -> endFile()
            is Turns.Command.FileSeek -> voice.seek(command.positionMs)
        }
    }

    /**
     * The file let go of. Its end goes on until Soloist's next song is heard,
     * which takes a second or so to start, and then fades under it: stopped at
     * once, that second was a silence. With no fade asked for between songs
     * skipped by hand, a skip is a cut, as on Soloist.
     */
    private fun endFile() {
        val voice = voice ?: return
        if (voice.uri == null) return
        val skip = skipFade()
        val ended = !voice.playing
        val fade = if (ended) crossfadeMs() else skip
        val out = fileOutput
        if (fade <= 0 || out == null || !turns.want) {
            voice.stop()
            return
        }
        voice.leave()
        // A song that ended by itself dissolves into the next: that one comes
        // up as this one goes.
        if (ended) output.riseOver(fade)
        val before = SoloistAudio.sounding.value
        tail?.cancel()
        tail = scope.launch {
            kotlinx.coroutines.withTimeoutOrNull(FILE_TAIL_MS) { SoloistAudio.sounding.first { it != before } }
            out.fadeOutThen(fade) { main.post { if (voice.uri == null) voice.stop() } }
            // Going for as long as the fade is: what [dropLead] asks of it.
            kotlinx.coroutines.delay(fade)
        }
    }

    /** What the file's voice says, on its output and on the badge. */
    private fun fileHeard() {
        val voice = voice ?: return
        if (voice.sounding != filePlaying) {
            filePlaying = voice.sounding
            fileOutput?.setPlaybackActive(filePlaying)
        }
        if (!voice.playing) return
        if (fileOutput?.isDiscarding() == true) fileOutput.finishTrackChange()
        if (voice.uri != qualityOf) sayFileQuality()
    }

    /** The song whose file's quality is on the badge. */
    private var qualityOf: String? = null

    private fun sayFileQuality() {
        qualityOf = voice?.uri
        dev.lelonio.square.playback.StreamQuality.librespot(
            dev.lelonio.square.nativecore.NativeBridge.playingKbps,
            true,
            dev.lelonio.square.nativecore.NativeBridge.playingCodec,
        )
        dev.lelonio.square.playback.StreamQuality.setFile(true)
    }

    private fun noFileQuality() {
        qualityOf = null
        dev.lelonio.square.playback.StreamQuality.setFile(false)
    }

    private var filePlaying = false

    /** Everything about files forgotten: another list, another device, another player. */
    private fun dropFile() {
        if (fromFile == null) return
        lead = null
        leadUntil = 0
        tail?.cancel()
        overlap?.cancel()
        overlap = null
        overlapMs = 0
        behind = null
        if (voice?.uri != null) voice.stop()
        filePlaying = false
        startedFile = null
        noFileQuality()
        turns = Turns.State(want = wantPlay)
        SoloistAudio.hush(false)
    }

    // ------------------------------------------------------------- following

    /**
     * The queue put back at start, handed to Soloist paused as soon as it is
     * signed in, so the first play is at once (rather than the second or two
     * of sending it then) and the account's other devices see the song ready
     * here. Not while another device is playing: taking the account's
     * playback, even paused, stops the music there.
     */
    fun preload() {
        scope.launch {
            val ready = kotlinx.coroutines.withTimeoutOrNull(PRELOAD_WAIT_MS) {
                SoloistEngine.state.first { it.loggedIn }
                while (SoloistEngine.deviceId == null) kotlinx.coroutines.delay(250)
                // The account's devices as they are now, not as at the last look.
                kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { dev.lelonio.square.data.RemoteConnect.refresh() } }
                true
            } ?: false
            if (!ready || local == null || wantPlay || sentUri != null) return@launch
            // Only with the account's devices known, and none of them the
            // one playing, paused or not: right after a start the list was
            // still empty, taken for "nothing playing", and the music on the
            // other phone stopped as this one opened.
            val devices = dev.lelonio.square.data.RemoteConnect.devices.value
            val other = devices.firstOrNull { it.active && it.id != SoloistEngine.deviceId }
            if (devices.isEmpty() || other != null || dev.lelonio.square.data.RemoteConnect.elsewhereActive.value) {
                android.util.Log.i("SoloistPlayer", "queue kept for play: ${other?.name ?: if (devices.isEmpty()) "the account's devices not known yet" else "another device"} is active")
                return@launch
            }
            android.util.Log.i("SoloistPlayer", "queue put back handed to Soloist, paused")
            send()
        }
    }

    /** The send waiting for Soloist to sign in; see [send]. */
    private var waitingToSend: kotlinx.coroutines.Job? = null

    /**
     * The song Soloist moved on to, held off the screen until it is heard,
     * and where it begins on the music (Square's music clock, as
     * [SoloistAudio.audiblePlayedMs] counts it).
     */
    private var heldSong: String? = null
    private var heldAnchor: SoloistEngine.Anchor? = null
    private val heardAtAudio: Double get() = heldAnchor?.let { it.audioAtMs - it.positionMs } ?: 0.0
    private var heldSince = 0L

    /** Where on the music the song a dissolve leads into begins; see [dissolveHeard]. */
    private var dissolveAt = 0.0
    private var dissolveSince = 0L

    private val dissolveHeard = object : Runnable {
        override fun run() {
            if (frozen == null) return
            // A flush since (a skip in the dissolve): what was still to come
            // out went with it.
            if (SoloistAudio.audiblePlayedMs() < dissolveAt && SoloistAudio.flushedAt <= dissolveSince) {
                main.postDelayed(this, 20)
                return
            }
            unfreeze()
        }
    }

    private val heardYet = object : Runnable {
        override fun run() {
            if (heldSong == null) return
            // A flush after the hold began: what was still to be heard went
            // with it, and the new song is what goes out now.
            val flushed = SoloistAudio.flushedAt >= heldSince
            // A song played from its file comes in over the end of this one.
            val lead = heldSong?.let(::fileLeadMs) ?: 0
            if (!flushed && SoloistAudio.audiblePlayedMs() < heardAtAudio - lead && frozen != null) {
                main.postDelayed(this, 20)
                return
            }
            overlapMs = if (flushed || lead == 0L) 0 else {
                ((heardAtAudio - SoloistAudio.audiblePlayedMs()) / AudioEffects.speed.value.coerceAtLeast(0.1f)).toLong().coerceAtLeast(0)
            }
            android.util.Log.i(
                "SoloistPlayer",
                "$heldSong heard ${if (flushed) "after a flush" else "on time"}, " +
                    "${(SoloistAudio.audiblePlayedMs() - heardAtAudio).toLong()} ms after its start",
            )
            heldSong = null
            unfreeze()
        }
    }

    /**
     * One rule for every change of song Soloist makes, however it came about
     * (a song run into, a skip here or on another device, Spotify's app):
     * the new song is shown once its music is heard.
     *
     * Soloist reckons its place on the music libpulse has handed on to Square,
     * as measured: playing on, its place and the music received move together.
     * So any word of Soloist's on a song (a place, at a moment) says where on
     * the music that song begins: what had been received at that moment, less
     * the place. A song announced with nothing of it heard yet is held until
     * the music heard reaches its start, which is the length of Square's own
     * output, a fraction of a second; one whose start has gone out already is
     * shown at once. The anchor is left as Soloist gave it: the lyrics run from
     * the same start.
     *
     * Before, the wait was guessed from what libpulse still held ahead, as if
     * all of it were the old song's: with a dissolve to make it holds seconds
     * of the new one, and the player showed the old song over the new one's
     * music for that long, the new one's lyrics as far behind.
     */
    private fun holdUntilHeard(was: SoloistEngine.State, next: SoloistEngine.State) {
        if (heldSong != null && next.uri == heldSong) {
            // A later word on the song held: its start where that puts it.
            next.anchor?.takeIf { it.speed != 0.0 && next.anchorUri == heldSong }?.let {
                heldAnchor = it
            }
            return
        }
        if (heldSong != null) {
            heldSong = null
            main.removeCallbacks(heardYet)
            unfreeze()
        }
        val changed = local == null && skipping == null && frozen == null &&
            was.song != null && next.song != null && next.uri != was.uri && next.trackSerial != was.trackSerial
        if (!changed) return
        val anchor = next.anchor ?: return
        if (anchor.speed == 0.0) return
        val start = anchor.audioAtMs - anchor.positionMs
        val wait = start - SoloistAudio.audiblePlayedMs()
        // The old song by its own place, for the record: the two should agree.
        val oldLeft = was.anchor?.takeIf { was.durationMs > 0 }?.let { was.durationMs - it.now() }
        android.util.Log.i(
            "SoloistPlayer",
            "${next.uri} begins on the music in ${wait.toLong()} ms" +
                (oldLeft?.let { " (the last song has $it ms left by its place)" } ?: ""),
        )
        if (wait < HELD_MIN_MS || wait > HELD_MAX_MS) return
        heldSong = next.uri
        heldSince = android.os.SystemClock.elapsedRealtime()
        heldAnchor = anchor
        frozen = was
        main.removeCallbacks(thaw)
        main.postDelayed(thaw, (wait / AudioEffects.speed.value.coerceAtLeast(0.1f)).toLong() + 2_000)
        main.removeCallbacks(heardYet)
        main.post(heardYet)
    }

    private fun follow(next: SoloistEngine.State) {
        next.uri?.let { lastNamed = it }
        if (lostBehindFile(next)) return
        val was = state
        if (was.playing && !next.playing && next.status != "buffering") SoloistAudio.corkWasPause()
        // Behind a file there is no music of Soloist's to wait out.
        if (!inFile) holdUntilHeard(was, next)
        state = next
        // Smart shuffle turned on from elsewhere (Spotify's app, or kept by
        // Soloist from before): wanted from here on, across contexts.
        if (next.smartShuffle && !was.smartShuffle) SoloistEngine.smartWanted = true
        if (!next.running && was.running && local == null) {
            // Soloist stopping (a restart for the quality, or gone): what it
            // was playing is kept here, to be sent again when it is back.
            keepAsLocal(was)
        }
        // Ours by its URI, or another song (a relink) in the context sent: the
        // song Soloist had from before, reported playing a moment after the
        // play went out, is not, and taking it for ours dropped the queue for
        // one that then went empty while the new one loaded.
        val playingOurs = sentUri != null &&
            // Another song under the same name only once the play has got
            // there: Soloist started again meanwhile says the song it had.
            // And never at first the song it had: back on the network it says
            // that one again before the one asked for, and it was loaded over
            // the file playing, which then began again.
            (next.uri == sentUri || (delivered && next.trackSerial != sentSerial && next.uri != null && next.contextUri == sentContext &&
                (next.uri != sentOver || System.currentTimeMillis() - deliveredAt > OLD_SONG_MS)))
        val playingTheirs = sentUri == null && next.status == "playing"
        if (local != null && next.active && next.song != null && (playingOurs || playingTheirs)) {
            // Soloist plays it now: its queue is the one to show.
            local = null
            sentUri = null
            // Asked for while it had nothing to play, it may not have heard.
            askedRepeat?.takeIf { it != next.repeat }?.let {
                askedRepeatAt = System.currentTimeMillis()
                SoloistEngine.setRepeat(it)
            }
            fadeBackIn()
        }
        if (local == null && was.active && !next.active && was.song != null) {
            // The account's playback went to another device: the queue stays
            // here, paused where it was, for play to bring it back.
            keepAsLocal(was)
            wantPlay = false
        }
        // A skip shown ahead of Soloist: done once Soloist plays the song it
        // went to (or something else has taken over the list shown).
        skipping?.let { skip ->
            if (local != null || (next.uri == skip.uri && next.trackSerial != skip.base.trackSerial)) clearSkip()
        }
        // The song Soloist went to after a skip of ours: the fade's gate
        // opened for it (with no fade of its own the skip had no other).
        if (local == null && next.trackSerial != was.trackSerial) fadeBackIn()
        // Where the song began came to light: its time from there, said as a
        // jump, or the screen ran on from the time it had before.
        if (next.beganSerial != was.beganSerial && local == null && skipping == null && frozen == null) resync = true
        if (awaitSince > 0 && next.trackSerial != awaitSerial && next.beganAt >= awaitSince) {
            awaitSince = 0
            resync = true
        }
        release(next, was)
        if (next.active) chosenHere = false
        if (was.active != next.active) thread { runCatching { dev.lelonio.square.data.RemoteConnect.refresh() } }
        // Soloist mixes a mixed playlist played as itself: the player wears
        // the mix's look while it does (see Mixes.playing).
        if (local == null) dev.lelonio.square.playback.Mixes.follow(next.contextUri?.takeIf { it.startsWith("spotify:playlist:") })
        if (local == null) wantPlay = heldPlay ?: next.playing
        // Soloist playing again by another's word (its app, a Jam, a device):
        // the sound with it. libpulse's resume can be stuck behind a track
        // this player held for a pause.
        if (local == null && !stoppedForOther && heldPlay == null && next.isActuallyPlaying && !was.isActuallyPlaying &&
            next.song != null
        ) {
            SoloistAudio.resumeNow()
        }
        main.removeCallbacks(recheck)
        if (awaitingSong()) main.postDelayed(recheck, AWAIT_RECHECK_MS)
        watchMusic()
        turned()
        describeUnknown()
        scheduleCrossfade()
        invalidateState()
    }

    /** A skip's run over: what Soloist plays is shown again. */
    private fun clearSkip() {
        skipping = null
        skipJob?.cancel()
        skipJob = null
        main.removeCallbacks(skipExpired)
    }

    /** The output back up after a skip's short fade, once the new song is on its way. */
    private fun fadeBackIn() {
        main.removeCallbacks(fadeInFallback)
        if (!pendingFadeIn) return
        pendingFadeIn = false
        output.fadeIn()
    }

    /**
     * The fade's gate opened regardless when no new song came of the skip (a
     * play refused, a skip lost): shut, the music never came back.
     */
    private val fadeInFallback = Runnable { fadeBackIn() }

    /**
     * Whether the song shown is a change this player asked for (or one
     * Soloist named) whose music has not begun: shown buffering, its time
     * held at its start. Not for ever: the music clock takes over after a
     * while regardless.
     */
    private fun awaitingSong(): Boolean {
        if (local != null) return sentUri != null
        if (skipping != null) return true
        if (frozen != null) return false
        val now = System.currentTimeMillis()
        if (awaitSince > 0) {
            if (now - awaitSince > AWAIT_MAX_MS) {
                awaitSince = 0
            } else if (state.trackSerial != awaitSerial && state.beganAt < awaitSince) {
                return true
            }
        }
        return !state.heard && now - state.songAt < AWAIT_MAX_MS
    }

    /** Where a song not heard yet will start: its beginning, or the place a play sent it to. */
    private fun startOf(anchor: SoloistEngine.Anchor): Long =
        if (anchor.positionMs < SONG_START_MS) 0 else anchor.positionMs

    /** Soloist's queue as it was, made the queue waiting to be sent. */
    private fun keepAsLocal(from: SoloistEngine.State) {
        val song = from.song ?: return
        // Read before the list is this player's own, or it is not a file's.
        val at = if (inFile) voice?.position() ?: 0 else from.anchor?.now() ?: 0
        behind = null
        val items = from.previous.reversed().map { item(it.song, it.source, from.contextUri) } +
            playingItem(song, from) +
            from.upcoming.map { item(it.song, it.source, from.contextUri) }
        local = items
        localIndex = from.previous.size
        localPosition = at
        dropFile()
        sentUri = null
        clearSkip()
    }

    // ----------------------------------------------------------------- state

    private fun showing(): List<MediaItem> = local ?: skipping?.items ?: soloistItems()

    private fun remember(items: List<MediaItem>) {
        items.forEach {
            val metadata = it.mediaMetadata
            if (metadata.title.isNullOrEmpty()) return@forEach
            // Not for one that says less: a queued song comes back from
            // Soloist without its length, and kept over the whole of it, the
            // song was then shown with no length and no time.
            if ((metadata.durationMs ?: 0) <= 0 && (known[it.mediaId]?.durationMs ?: 0) > 0) return@forEach
            known[it.mediaId] = metadata
        }
        // The name of where they came from, for the player's title: kept by
        // song and by context, since what Soloist reports carries neither.
        items.forEach { item ->
            val extras = item.mediaMetadata.extras ?: return@forEach
            val label = extras.getString(dev.lelonio.square.ui.EXTRA_CONTEXT_LABEL)?.takeIf { it.isNotEmpty() } ?: return@forEach
            labels[item.mediaId] = label
            extras.getString(EXTRA_CONTEXT_URI)?.let { labels[it] = label }
        }
    }

    /**
     * Where each song or context came from, by name. Rebuilt from Soloist's
     * state, the queue lost it, and the player's title read "Now playing"
     * instead of the playlist's name from the moment Soloist played it, and
     * after every cold start, whose saved queue was the one without it.
     */
    private val labels = mutableMapOf<String, String>()

    private fun labelFor(song: String, contextUri: String?): String? =
        contextUri?.let { labels[it] } ?: labels[song]

    /** Contexts whose name has been asked for. */
    private val namesAsked = mutableSetOf<String>()

    /**
     * The name of a playlist Soloist plays that this app did not start (the
     * account's playback taken up at launch, a play from another device):
     * read once, for the player's title.
     */
    private fun nameUnknownContext() {
        val context = state.contextUri?.takeIf { it.startsWith("spotify:playlist:") } ?: return
        if (labels.containsKey(context) || !namesAsked.add(context)) return
        scope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching { dev.lelonio.square.data.Catalog.playlistName(context) }.getOrNull()
            }?.takeIf { it.isNotBlank() } ?: return@launch
            labels[context] = name
            invalidateState()
        }
    }

    /** Reads the songs Soloist named without describing, once each. */
    private fun describeUnknown() {
        nameUnknownContext()
        val missing = (listOfNotNull(state.song) + state.previous.map { it.song } + state.upcoming.take(MAX_UPCOMING).map { it.song })
            .filter { it.name.isEmpty() && it.uri !in known && it.uri !in asked && it.uri.startsWith("spotify:track:") }
            .map { it.uri }.distinct()
        if (missing.isEmpty()) return
        asked += missing
        scope.launch {
            val read = withContext(Dispatchers.IO) {
                runCatching { dev.lelonio.square.data.Catalog.tracks(missing) }.getOrDefault(emptyList())
            }
            read.forEach { track ->
                known[track.uri] = MediaMetadata.Builder()
                    .setTitle(track.name)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album.takeIf { it.isNotEmpty() })
                    .setDurationMs(track.durationMs.takeIf { it > 0 })
                    .setArtworkUri(track.artworkUrl?.let(android.net.Uri::parse))
                    .setExtras(
                        Bundle().apply {
                            track.artistUri?.let { putString(EXTRA_ARTIST_URI, it) }
                            track.albumUri?.let { putString(EXTRA_ALBUM_URI, it) }
                            if (track.explicit) putBoolean(EXTRA_EXPLICIT, true)
                        },
                    )
                    .build()
            }
            if (read.isNotEmpty()) invalidateState()
        }
    }

    /** The state the player shows: Soloist's, or the one before a dissolve still heard. */
    private fun shown(): SoloistEngine.State = frozen ?: behind ?: state

    private fun soloistItems(): List<MediaItem> {
        val state = shown()
        val song = state.song ?: return emptyList()
        return state.previous.reversed().map { item(it.song, it.source, state.contextUri) } +
            playingItem(song, state) +
            state.upcoming.take(MAX_UPCOMING).map { item(it.song, it.source, state.contextUri) }
    }

    private fun currentIndex(): Int = if (local != null) localIndex else skipping?.index ?: shown().previous.size

    /**
     * Where the song shown is. A queue still to be sent, a skip on its way and
     * a song not heard yet are held at their start: the time of a load, of a
     * retry or of the old song's tail is not the new song's. Otherwise on the
     * music clock, which runs only while music goes out (an anchor held for a
     * pause stays where it is).
     */
    private fun currentPosition(): Long {
        if (early) return voice?.position() ?: localPosition
        if (local != null) return localPosition
        if (skipping != null) return 0L
        if (inFile) return voice?.position() ?: 0
        heldPosition?.let { return it.now() }
        val state = shown()
        val anchor = state.anchor ?: return 0
        if (frozen == null && awaitingSong()) return startOf(anchor)
        return anchor.now()
    }

    private fun freeze() {
        if (local != null || state.song == null || !state.playing) return
        frozen = state
        main.removeCallbacks(thaw)
        // Never longer than libpulse waits for the new song itself.
        main.postDelayed(thaw, 6000)
    }

    private fun unfreeze() {
        main.removeCallbacks(thaw)
        if (frozen == null) return
        frozen = null
        turned()
        invalidateState()
    }

    /**
     * Playback on another device of the account, mirrored here as the Spotify
     * engine's player mirrors it (see LibrespotPlayer.showRemote): what plays
     * there, what comes next, and the buttons sent there. Set by the service.
     */
    private var remote: dev.lelonio.square.data.RemotePlayback? = null
    private var remoteItems: List<MediaItemData>? = null

    fun showRemote(playback: dev.lelonio.square.data.RemotePlayback?) {
        val shown = { p: dev.lelonio.square.data.RemotePlayback? -> p?.copy(positionMs = 0, playing = false) }
        if (shown(remote) != shown(playback)) remoteItems = null
        remote = playback
        invalidateState()
    }

    /** The other device, while it is the one playing and Soloist is not. */
    private fun mirrored(): dev.lelonio.square.data.RemotePlayback? = remote?.takeIf { !state.active && !chosenHere }

    /** Whether what this shows is playing on another device; see LibrespotPlayer.isRemotePlayback. */
    val isRemotePlayback: Boolean get() = mirrored() != null

    /** Where this phone's own song is, also while another device's is shown. */
    val ownPosition: Long get() = currentPosition()

    /**
     * A list was chosen to play on this phone while another device is the
     * account's player: from the play that follows it, this phone's. Taken for
     * the other device's, that play started its music again instead.
     */
    private var chosenHere = false

    /** When a list was last given to this player (elapsed realtime). */
    private var givenAt = 0L

    private fun toRemote(what: String, command: (String) -> Unit): Boolean {
        val target = mirrored() ?: return false
        thread {
            runCatching { command(target.deviceId) }
                .onFailure { android.util.Log.w("SoloistPlayer", "$what did not reach ${target.deviceName}", it) }
        }
        return true
    }

    private fun remoteState(playback: dev.lelonio.square.data.RemotePlayback): State {
        fun item(uid: String, uri: String, title: String, artist: String, album: String, cover: String) =
            MediaItemData.Builder(uid).setMediaItem(
                MediaItem.Builder()
                    .setMediaId(uri)
                    .setUri(uri)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(title)
                            .setArtist(dev.lelonio.square.data.ImportedFiles.artistOf(uri, artist))
                            .setAlbumTitle(album)
                            .setArtworkUri(cover.takeIf { it.isNotEmpty() }?.let(android.net.Uri::parse))
                            .setIsBrowsable(false)
                            .setIsPlayable(true)
                            .build(),
                    )
                    .build(),
            )
        val items = remoteItems ?: buildList {
            add(
                item("remote:0", playback.uri, playback.title, playback.artist, playback.album, playback.coverUrl)
                    .setDurationUs(playback.durationMs * 1000)
                    .build(),
            )
            playback.next.forEachIndexed { index, track ->
                add(item("remote:${index + 1}:${track.uri}", track.uri, track.title, track.artist, "", track.coverUrl).build())
            }
        }.also { remoteItems = it }
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(playback.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setContentPositionMs(playback.positionMs)
            .setRepeatMode(
                when {
                    playback.repeatTrack -> Player.REPEAT_MODE_ONE
                    playback.repeatContext -> Player.REPEAT_MODE_ALL
                    else -> Player.REPEAT_MODE_OFF
                },
            )
            .setShuffleModeEnabled(playback.shuffle)
            .setPlaylist(items)
            .setCurrentMediaItemIndex(0)
        dev.lelonio.square.data.RemoteConnect.devices.value.firstOrNull { it.id == playback.deviceId }?.let { device ->
            val volume = remoteVolumeShown ?: (device.volume.toLong().times(REMOTE_STEPS).plus(32767).div(65535).toInt())
            builder
                .setAvailableCommands(REMOTE_COMMANDS)
                .setDeviceInfo(
                    androidx.media3.common.DeviceInfo.Builder(androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_REMOTE)
                        .setMinVolume(0)
                        .setMaxVolume(REMOTE_STEPS)
                        .build(),
                )
                .setDeviceVolume(volume.coerceIn(0, REMOTE_STEPS))
        }
        return builder.build()
    }

    /** The account's device playing right now, when it is not this phone. */
    private fun remoteTarget(): dev.lelonio.square.data.RemoteDevice? {
        if (!dev.lelonio.square.data.RemoteConnect.elsewhereActive.value) return null
        return dev.lelonio.square.data.RemoteConnect.devices.value.firstOrNull {
            it.active && !it.isThisPhone && it.id != SoloistEngine.deviceId
        }
    }

    private var remoteVolumeShown: Int? = null
    private var remoteVolumeAt = 0L

    private fun setRemoteVolume(steps: Int) {
        val device = mirrored()?.let { p -> dev.lelonio.square.data.RemoteConnect.devices.value.firstOrNull { it.id == p.deviceId } }
            ?: remoteTarget() ?: return
        val target = steps.coerceIn(0, REMOTE_STEPS)
        remoteVolumeShown = target
        remoteVolumeAt = System.currentTimeMillis()
        main.postDelayed({
            if (System.currentTimeMillis() - remoteVolumeAt >= REMOTE_HOLD_MS) {
                remoteVolumeShown = null
                invalidateState()
            }
        }, REMOTE_HOLD_MS)
        thread { dev.lelonio.square.data.RemoteConnect.setVolume(device.id, target * 65535 / REMOTE_STEPS) }
        invalidateState()
    }

    private fun shownRemoteVolume(): Int? =
        remoteVolumeShown ?: (
            mirrored()?.let { p -> dev.lelonio.square.data.RemoteConnect.devices.value.firstOrNull { it.id == p.deviceId } }
                ?: remoteTarget()
            )?.let { it.volume.toLong().times(REMOTE_STEPS).plus(32767).div(65535).toInt() }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        setRemoteVolume(deviceVolume)
        return done()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        shownRemoteVolume()?.let { setRemoteVolume(it + 1) }
        return done()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        shownRemoteVolume()?.let { setRemoteVolume(it - 1) }
        return done()
    }

    override fun getState(): State {
        mirrored()?.let { return remoteState(it) }
        var items = showing()
        var index = currentIndex()
        // A moment with no song (Soloist between one and the next) is not an
        // empty queue: shown empty, the open player closed itself.
        if (items.isEmpty() && local == null && state.running) {
            items = lastItems
            index = lastIndex
        } else if (items.isNotEmpty()) {
            lastItems = items
            lastIndex = index
        }
        val waiting = !inFile && !early && awaitingSong()
        val buffering = when {
            early -> wantPlay && voice?.playing != true
            local != null -> sentUri != null
            skipping != null -> wantPlay
            inFile -> turns.want && voice?.playing != true
            // Of the song shown: while the next one loads, the last is still
            // going, and its lyrics stood still for as long as that took.
            else -> shown().status == "buffering" || (wantPlay && (waiting || ranDry))
        }
        val position = currentPosition()
        val builder = State.Builder().setAvailableCommands(COMMANDS)
            .setPlayWhenReady(wantPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(parameters)
        // On the music only while it plays; held still otherwise, so nothing
        // that reads the session runs the time on through a load or a pause.
        if (wantPlay && !buffering) builder.setContentPositionMs { currentPosition() } else builder.setContentPositionMs(position)
        // Another device playing the account: the session speaks for it, and
        // the phone's volume keys move that device's volume, as in Spotify's
        // own app. See LibrespotPlayer.remoteState.
        remoteTarget()?.let { device ->
            val volume = remoteVolumeShown ?: (device.volume.toLong().times(REMOTE_STEPS).plus(32767).div(65535).toInt())
            builder
                .setAvailableCommands(REMOTE_COMMANDS)
                .setDeviceInfo(
                    androidx.media3.common.DeviceInfo.Builder(androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_REMOTE)
                        .setMinVolume(0)
                        .setMaxVolume(REMOTE_STEPS)
                        .build(),
                )
                .setDeviceVolume(volume.coerceIn(0, REMOTE_STEPS))
        }
        if (items.isEmpty()) return builder.setPlaybackState(Player.STATE_IDLE).build()
        val uids = mutableSetOf<String>()
        builder.setPlaylist(items.mapIndexed { i, item ->
            var uid = "${if (local != null) "l" else "s"}$i:${item.mediaId}"
            while (!uids.add(uid)) uid += "'"
            val duration = item.mediaMetadata.durationMs ?: C.TIME_UNSET
            MediaItemData.Builder(uid).setMediaItem(item)
                .setDurationUs(if (duration == C.TIME_UNSET) C.TIME_UNSET else duration * 1_000)
                .setIsSeekable(true)
                .build()
        }).setCurrentMediaItemIndex(index.coerceIn(items.indices))
        builder.setPlaybackState(if (buffering) Player.STATE_BUFFERING else Player.STATE_READY)
        // A paused song sent to another place: said as a jump, or the screen,
        // which hears of the time only while it plays, kept the old one.
        val jump = jumped
        if (jump != null) {
            builder.setPositionDiscontinuity(Player.DISCONTINUITY_REASON_SEEK, jump)
            jumped = null
            resync = false
        } else if (resync && !waiting) {
            // The song's time worked out anew (where it began was learned):
            // the screen is told, or it ran on from where it had it.
            builder.setPositionDiscontinuity(Player.DISCONTINUITY_REASON_INTERNAL, position)
            resync = false
        }
        builder.setShuffleModeEnabled(shuffleShown())
        builder.setRepeatMode(
            when (repeatShown()) {
                "track" -> Player.REPEAT_MODE_ONE
                "context" -> Player.REPEAT_MODE_ALL
                else -> Player.REPEAT_MODE_OFF
            },
        )
        return builder.build()
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    // --------------------------------------------------------------- sending

    /**
     * Sends the waiting queue to Soloist, at its song and time: as the
     * context it is when it is one of Spotify's in its own order, so the
     * account shows that context everywhere, and as a list otherwise.
     */
    private fun send() {
        val items = local ?: return
        if (items.isEmpty()) return
        // Asked of the engine, not of the copy this player follows: the copy
        // is brought up to date by a collector queued behind this on the main
        // thread. Waited for once, and sent again from a later turn of the
        // main loop: run at once, the send found the copy still signed out,
        // waited for an engine already signed in, and went round again
        // without end, the main thread spinning until Android killed the app
        // (the restart after the network came back).
        if (!SoloistEngine.state.value.loggedIn || SoloistEngine.deviceId == null) {
            SoloistEngine.start(context)
            if (waitingToSend?.isActive != true) {
                waitingToSend = scope.launch {
                    SoloistEngine.state.first { it.loggedIn }
                    while (SoloistEngine.deviceId == null) kotlinx.coroutines.delay(250)
                    main.post { if (local != null) send() }
                }
            }
            return
        }
        val index = localIndex.coerceIn(items.indices)
        val current = items[index]
        val contextUri = current.mediaMetadata.extras?.getString(EXTRA_CONTEXT_URI)
            ?.takeIf { it.startsWith("spotify:") && it != SoloistEngine.LIST_CONTEXT }
        val shuffled = SoloistEngine.shuffleWanted(context)
        // Smart shuffle kept on from one list to the next, as in Spotify's
        // app: a playlist of the listener's goes as itself (smart shuffle is
        // Spotify's for a context it knows), whatever order the page showed.
        val keepSmart = SoloistEngine.smartWanted && contextUri != null && smartable(contextUri) &&
            items.all { it.mediaMetadata.extras?.getString(EXTRA_CONTEXT_URI) == contextUri }
        // The context in its own order up to the song and beyond, with only
        // songs added after it (autoplay, the radio that follows a playlist)
        // at the end: still that context, those songs going along as the
        // last of its pages. Sent as Square's own list for them, it was a
        // context no other device could be moved to, and a transfer handed
        // the next device an empty queue.
        val inContext = items.map {
            it.mediaMetadata.extras?.getString(EXTRA_CONTEXT_URI) == contextUri &&
                it.mediaMetadata.extras?.getBoolean(EXTRA_CONTEXT_ORDERED) == true
        }
        val lastInContext = inContext.lastIndexOf(true)
        val contextFirst = lastInContext >= localIndex.coerceIn(items.indices) && inContext.take(lastInContext + 1).all { it }
        val asContext = contextUri != null && (keepSmart || contextFirst) &&
            !dev.lelonio.square.playback.Mixes.offHere(context, contextUri)
        // A playlist's page sorted its way: the playlist itself, with the
        // sort in Spotify's words, as Spotify's app sends it; see ContextSort.
        // Asked for a queue put back as well (its songs marked as the
        // context's own, in order): without it the playlist went on in its own
        // order after a restart, not in the one it had been playing in.
        val sorting = contextUri?.takeIf { uri ->
            (asContext || items.all { it.mediaMetadata.extras?.getString(EXTRA_CONTEXT_URI) == uri }) && !keepSmart
        }?.let(ContextSort::of)
        val position = localPosition
        // A song played from its file is sent to wait: Soloist plays none of
        // it, and the file starts where the play asked.
        val file = hasFile(current.mediaId)
        val paused = !wantPlay || file
        turns = Turns.State(want = wantPlay, broken = refusedFile)
        if (!file && voice?.uri != null) {
            endFile()
            noFileQuality()
            SoloistAudio.hush(false)
        }
        fileStart = if (file) current.mediaId to position else null
        val own = SoloistEngine.state.value
        // Whatever the song itself is from: one queued by hand is from no
        // context, and asked for by the playlist's name was not found in it.
        val goOn = goingOn && position < SONG_START_MS && own.active && own.shuffle == shuffled &&
            (own.uri == current.mediaId || own.upcoming.any { it.song.uri == current.mediaId })
        if (goingOn && !goOn) SoloistEngine.dropHandQueueSoon()
        goingOn = false
        // The same play again a moment later (the queue set and then play
        // pressed, both asking) is the one already on its way.
        val now = System.currentTimeMillis()
        if (sentUri == current.mediaId && sentPosition == position && sentPaused == paused && now - sentAt < 2000) return
        // Spotify's DJ is Soloist's to run whole: its session, its songs, its
        // voice. Square's own DJ (the queue it feeds, the lines it has said)
        // is librespot's.
        //
        // But only from its start. Asking for the DJ opens a new session, and a
        // new session begins again from its first songs: sent for a song picked
        // further down the queue, or for a DJ queue handed over from librespot
        // halfway through, it threw the listener back to the top every time,
        // and the same few songs came round again and again. Anywhere past the
        // start, the queue as it stands is played as a list.
        val djQueue = contextUri == dev.lelonio.square.data.Catalog.DJ_URI
        val dj = djQueue && index == 0 && localPosition == 0L
        sentUri = current.mediaId
        if (file) startFile(current.mediaId, position, contextUri)
        delivered = false
        sentOver = lastNamed.takeIf { it != current.mediaId }
        SoloistEngine.listSource = contextUri
        sentContext = when {
            goOn -> own.contextUri
            (asContext && !djQueue) || dj -> contextUri
            sorting != null -> contextUri
            // Anything else goes as the song on its own, the rest queued
            // after it; see SoloistEngine.playTrack.
            else -> current.mediaId
        }
        sentSerial = state.trackSerial
        sentAt = now
        sentPosition = position
        sentPaused = paused
        awaitSince = now
        awaitSerial = state.trackSerial
        // Every play still being asked for (a song picked a moment ago, its
        // retries) gives way to this one at once, and a run of picks goes out
        // as its last: the first at once, the next ones gathered for a moment.
        SoloistEngine.supersedePlays()
        sendJob?.cancel()
        val gather = (lastSendAt + SEND_GATHER_MS - now).coerceIn(0L, SEND_GATHER_MS)
        lastSendAt = now + gather
        sendJob = scope.launch(Dispatchers.IO) {
            if (gather > 0) kotlinx.coroutines.delay(gather)
            val arrived = { ok: Boolean ->
                if (ok) main.post {
                    if (sentUri == current.mediaId) {
                        delivered = true
                        deliveredAt = System.currentTimeMillis()
                        follow(SoloistEngine.state.value)
                        main.postDelayed({
                            if (sentUri == current.mediaId && delivered) follow(SoloistEngine.state.value)
                        }, OLD_SONG_MS + 100)
                    }
                }
                ok
            }
            if (goOn && SoloistEngine.goOnAt(current.mediaId, paused)) {
                android.util.Log.i("SoloistPlayer", "Soloist's own queue goes on at ${current.mediaId}")
            } else if (dj) {
                SoloistEngine.playDj(paused)
            } else if (asContext && keepSmart && !djQueue) {
                // Smart shuffle: the context as Spotify's app sends it, and
                // then its mode. Not with this list as the context's pages: a
                // queue put back is only the part of it Soloist had said, at
                // times two or three songs, and the context was then those,
                // over and over.
                val sent = arrived(SoloistEngine.playSpotifyContext(contextUri!!, current.mediaId, position, paused))
                if (sent && paused && !file) seekWhilePaused(position)
                if (sent) {
                    // The play sets shuffle off; smart shuffle again once
                    // Soloist has the context open.
                    val until = System.currentTimeMillis() + 5_000
                    while (SoloistEngine.state.value.contextUri != contextUri && System.currentTimeMillis() < until) {
                        kotlinx.coroutines.delay(150)
                    }
                    kotlinx.coroutines.delay(500)
                    SoloistEngine.setShuffleMode(true, true)
                }
            } else if ((asContext && !djQueue) || sorting != null) {
                // The context as Spotify's app sends it: Soloist resolves it
                // whole, in the order the page shows; see playSpotifyContext.
                // The context's own songs next, as in Spotify's app: nothing
                // left of a list of Square's own ahead of them. Taken out
                // before the play, from what plays now: the queue set again
                // after it had Soloist build the context's songs anew, in the
                // playlist's own order rather than the one asked for.
                // Soloist not yet the account's player (just started, or
                // another device playing): its queue, kept by the account,
                // cannot be read, and what a list of Square's own left in it
                // came ahead of the playlist. Spotify's app is the player
                // already when a song is picked there; Soloist is made it
                // first. Taken out after the play instead, the queue sent
                // back had Soloist rebuild the context in the playlist's own
                // order, not the one the page shows.
                if (!SoloistEngine.dropOwnLeftovers(null) && SoloistEngine.activate()) {
                    SoloistEngine.dropOwnLeftovers(null)
                }
                val sent = arrived(SoloistEngine.playSpotifyContext(contextUri!!, current.mediaId, position, paused, sorting))
                if (sent && paused && !file) seekWhilePaused(position)
            } else {
                // A list of Square's own (picked from the queue, a search, a
                // page sorted in a way Spotify has no name for). Soloist no
                // longer takes one under a name of Square's, so the song goes
                // on its own, as a song from search does in Spotify's app, and
                // the rest of the list as its queue, ahead of the autoplay.
                //
                // Shuffled, any of the list may follow, not only what comes
                // after the song: started on its last ones, the list was two
                // or three songs long.
                val rest = if (shuffled) {
                    items.filterIndexed { i, _ -> i != index }.shuffled().take(QUEUE_AFTER).map { it.mediaId }
                } else {
                    items.subList(index + 1, minOf(items.size, index + 1 + QUEUE_AFTER)).map { it.mediaId }
                }
                val sent = arrived(SoloistEngine.playTrack(current.mediaId, position, paused))
                if (sent && paused && !file) seekWhilePaused(position)
                if (sent) SoloistEngine.queueAfter(current.mediaId, rest)
            }
        }
        invalidateState()
    }

    /**
     * A play sent paused is taken at the song's start, whatever place it
     * asks for: the queue put back at start then played from the top of the
     * song. Sent to the place once Soloist has the song; cancelled with the
     * play it follows.
     */
    private suspend fun seekWhilePaused(position: Long) {
        if (position < 1_000) return
        val until = System.currentTimeMillis() + 3_000
        while (SoloistEngine.state.value.song == null && System.currentTimeMillis() < until) kotlinx.coroutines.delay(100)
        // After Soloist has made the play its own (the device taking the
        // account's playback comes a moment after the answer), or the place
        // went back to the start with it.
        kotlinx.coroutines.delay(1_500)
        SoloistEngine.seek(position)
        SoloistEngine.expectPosition(position)
        android.util.Log.i("SoloistPlayer", "paused play sent to $position ms")
        main.post {
            jumped = position
            invalidateState()
        }
    }

    /** A place a paused song was sent to, to be said as a jump; see [seekWhilePaused]. */
    private var jumped: Long? = null

    // -------------------------------------------------------------- commands

    override fun handlePrepare(): ListenableFuture<*> {
        prepared = true
        return done()
    }

    /** Where a pause was heard, in which song, and when; see [backToHeard]. */
    private class PausedAt(val serial: Any?, val positionMs: Long, val atMs: Long, val aheadMs: Long)
    private var pausedHeard: PausedAt? = null

    /**
     * Takes Soloist back to where the music was last heard, before a play,
     * when the output no longer has what followed: emptied during the pause, it
     * would go on from where Soloist had got to, a second or so further.
     * Usually it has it all, and goes on from the very sample.
     */
    private fun backToHeard(): Long? {
        val paused = pausedHeard ?: return null
        pausedHeard = null
        val engine = SoloistEngine.state.value
        if (engine.trackSerial != paused.serial || engine.playing) return null
        if (output.whole) return null
        if (android.os.SystemClock.elapsedRealtime() - paused.atMs < BACK_TO_HEARD_AFTER_MS) return null
        val soloistAt = engine.anchor?.positionMs ?: return null
        android.util.Log.i("SoloistPlayer", "back to heard: Soloist at $soloistAt ms, heard ${paused.positionMs} ms")
        if (soloistAt - paused.positionMs < BACK_TO_HEARD_MIN_MS) return null
        // Further on than libpulse held at the pause: not the buffer Soloist
        // wrote ahead but a seek made meanwhile (from another device, the
        // Spotify app), which is where the listener wants to be.
        if (soloistAt - paused.positionMs > paused.aheadMs + BACK_TO_HEARD_SLACK_MS) return null
        // Sent after the play, by the caller: a seek sent to Soloist paused
        // was said by Soloist (its next word had the place asked for) but at
        // times not done, the music going on from where Soloist had paused,
        // the seconds Square had not played yet lost with the crossfade
        // reckoned on them.
        hold(null, paused.positionMs)
        return paused.positionMs
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (!playWhenReady) dropLead()
        if (inFile && mirrored() == null) {
            if (playWhenReady) focus.requestFocus() else focus.abandonFocus()
            stoppedForOther = false
            turn(if (playWhenReady) Turns.Event.Play else Turns.Event.Pause)
            return done()
        }
        // The list is on its way to Soloist, paused: the file is all there is
        // to play or pause.
        if (early && sentUri != null && mirrored() == null) {
            if (playWhenReady) focus.requestFocus() else focus.abandonFocus()
            stoppedForOther = false
            wantPlay = playWhenReady
            turns = turns.copy(want = playWhenReady)
            if (playWhenReady) voice?.play() else voice?.pause()
            invalidateState()
            return done()
        }
        var backTo: Long? = null
        if (playWhenReady) stoppedAt = 0L
        if (playWhenReady && local != null && android.os.SystemClock.elapsedRealtime() - givenAt < GIVEN_TO_PLAY_MS) chosenHere = true
        // The other device's play and pause, while it is the one playing.
        if (toRemote(if (playWhenReady) "play" else "pause") { id ->
                if (playWhenReady) dev.lelonio.square.data.RemoteConnect.play(id)
                else dev.lelonio.square.data.RemoteConnect.pause(id)
            }
        ) {
            remote = remote?.copy(playing = playWhenReady)
            invalidateState()
            return done()
        }
        if (playWhenReady) focus.requestFocus() else focus.abandonFocus()
        if (!playWhenReady) SoloistAudio.pauseAskedAt = android.os.SystemClock.elapsedRealtime()
        if (playWhenReady) stoppedForOther = false
        if (!playWhenReady) {
            // Where the listener stopped hearing it, for the play that follows.
            if (local == null && state.song != null && wantPlay) {
                pausedHeard = PausedAt(
                    SoloistEngine.state.value.trackSerial,
                    currentPosition(),
                    android.os.SystemClock.elapsedRealtime(),
                    SoloistAudio.aheadMs.toLong(),
                )
            }
            // A skip's flag still up made libpulse take this pause for a
            // change of song and play the old one on.
            main.removeCallbacks(dropFlag)
            dropFlag.run()
            unfreeze()
            SoloistAudio.pauseNow()
        } else if (local == null && state.song != null) {
            backTo = backToHeard()
            SoloistAudio.resumeNow()
        }
        if (local == null) hold(playWhenReady, null)
        wantPlay = playWhenReady
        if (local != null) {
            val waiting = local
            if (playWhenReady) {
                if (waiting == null || !sendOrHandOver(waiting, localIndex, localPosition)) send()
            } else if (sentUri != null) {
                SoloistEngine.pause()
            }
        } else if (playWhenReady) {
            SoloistEngine.resume()
            backTo?.let(SoloistEngine::seek)
        } else {
            SoloistEngine.pause()
        }
        invalidateState()
        return done()
    }

    override fun handleSeek(index: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (mirrored() != null) {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                    toRemote("next", dev.lelonio.square.data.RemoteConnect::next)
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                    toRemote("previous", dev.lelonio.square.data.RemoteConnect::previous)
                else -> if (index == 0) {
                    toRemote("seek") { id -> dev.lelonio.square.data.RemoteConnect.seek(id, positionMs.coerceAtLeast(0)) }
                } else {
                    // A song further down that device's queue: played there
                    // from it, the rest of the queue after it.
                    val playing = mirrored()
                    val uris = listOfNotNull(playing?.uri) + playing?.next.orEmpty().map { it.uri }
                    val from = uris.drop(index)
                    if (from.isNotEmpty()) toRemote("jump") { id -> SoloistEngine.playListOn(id, from, 0, 0, playing?.realContext) }
                }
            }
            return done()
        }
        val target = positionMs.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
        dropLead()
        if (inFile && skipping == null && index == currentIndex()) {
            turn(Turns.Event.Seek(target))
            return done()
        }
        if (early && index == localIndex) {
            localPosition = target
            voice?.seek(target)
            invalidateState()
            return done()
        }
        if (inFile) behind?.let { was ->
            goOnWithout(was, index)
            return done()
        }
        // Another song, from one played from its file: the skip below is
        // Soloist's, which starts it by itself, and the file makes way.
        if (inFile) {
            endFile()
            turns = turns.copy(want = true, moving = true)
            wantPlay = true
        }
        var mediaItemIndex = index
        frozen?.let { before ->
            // The list on screen is the one from before the dissolve: the
            // song shown next is the one already coming in.
            unfreeze()
            if (index == before.previous.size + 1 && positionMs == C.TIME_UNSET) return done()
            mediaItemIndex = index + (state.previous.size - before.previous.size)
        }
        // A song of the list played from its download: librespot's, before
        // Soloist streams any of it (and plays it twice, once on each).
        (skipping?.items ?: soloistItems()).getOrNull(mediaItemIndex)?.takeIf { local == null }?.let { chosen ->
            val whole = handOverList(chosen.mediaId)
            if (whole != null && sendOrHandOver(whole.first, whole.second, target)) return done()
        }
        val waiting = local
        if (waiting != null) {
            if (mediaItemIndex !in waiting.indices) return done()
            localIndex = mediaItemIndex
            localPosition = target
            if (sendOrHandOver(waiting, localIndex, localPosition)) return done()
            if (wantPlay || sentUri != null) afterFadeOut { send() }
            invalidateState()
            return done()
        }
        val current = state.previous.size
        when {
            // Within a run of skips the list shown is the one they began on.
            skipping != null -> skipTo(mediaItemIndex, target)
            mediaItemIndex == current -> {
                hold(null, target)
                SoloistEngine.seek(target)
                invalidateState()
            }
            mediaItemIndex == current + 1 || mediaItemIndex == current - 1 || mediaItemIndex > current + 1 ->
                skipTo(mediaItemIndex, target)
            else -> {
                // Further back than one song: the list from there, sent again.
                keepAsLocal(state)
                localIndex = mediaItemIndex
                localPosition = target
                afterFadeOut { send() }
            }
        }
        return done()
    }

    /**
     * A skip by hand to [index] of the list shown: shown at once (the song it
     * goes to, at its start, buffering) and sent at once, the first of a run.
     * The taps after it, while Soloist has not got there yet, are shown as
     * they come and gathered: only where they end is sent, named, so Soloist
     * loads the one song and not each on the way.
     *
     * Called from [handleSeek], whose answer shows the change (as a seek):
     * no state is put out from in here.
     */
    private fun skipTo(index: Int, positionMs: Long) {
        val run = skipping
        val base = run?.base ?: state
        val items = run?.items ?: soloistItems()
        val item = items.getOrNull(index) ?: return
        val offset = index - base.previous.size
        if (run != null && index == run.index) return
        if (offset == 0 || offset < -1 || (run != null && offset < 0)) {
            // Back to where the run began, or further back than one song: the
            // list from there, sent again.
            keepAsLocal(base)
            localIndex = index.coerceIn(0, maxOf(0, (local?.size ?: 1) - 1))
            localPosition = positionMs
            afterFadeOut { send() }
            return
        }
        val now = System.currentTimeMillis()
        heldPosition = null
        skipping = Skip(items, base, index, item.mediaId)
        main.removeCallbacks(skipExpired)
        main.postDelayed(skipExpired, SKIP_SHOWN_MS)
        awaitSince = now
        awaitSerial = state.trackSerial
        if (run == null) {
            dispatchSkip(base, offset, first = true)
            return
        }
        skipJob?.cancel()
        skipJob = scope.launch {
            kotlinx.coroutines.delay(SKIP_GATHER_MS)
            dispatchSkip(base, offset, first = false)
        }
    }

    /** Sends a skip [offset] songs on from where [base] was; see [skipTo]. */
    private fun dispatchSkip(base: SoloistEngine.State, offset: Int, first: Boolean) {
        awaitSince = System.currentTimeMillis()
        awaitSerial = state.trackSerial
        when {
            first && offset == 1 -> afterFadeOut { SoloistEngine.next() }
            first && offset == -1 -> afterFadeOut { SoloistEngine.previous() }
            offset > 0 -> {
                val entry = base.upcoming.getOrNull(offset - 1) ?: return
                afterFadeOut { scope.launch(Dispatchers.IO) { SoloistEngine.skipTo(entry) } }
            }
        }
    }

    /**
     * The whole list this player was last given, with what was queued and
     * edited since: Soloist reports only a window of it, and right after a
     * change of song not even that, so a handover to librespot goes from this.
     */
    private var fullList: List<MediaItem> = emptyList()

    /**
     * Hands [items] to librespot when the song at [index] is one it plays
     * from a download, pausing Soloist meanwhile. Returns whether it did.
     */
    private fun sendOrHandOver(items: List<MediaItem>, index: Int, positionMs: Long): Boolean {
        val uri = items.getOrNull(index)?.mediaId ?: return false
        if (!playsElsewhere(uri)) return false
        // At once, without a fade first: librespot starts a download in a few
        // milliseconds and fades it in, and this player, let go of, fades its
        // song out over it. Faded first and then handed over, the two had a
        // silence between them.
        elsewhere(items, index, positionMs, wantPlay)
        return true
    }

    /**
     * Whether what this player shows is a queue it was given. A new one shows
     * whatever the account plays meanwhile, librespot's song included, and
     * that is no song of its own to hand back.
     */
    val showsOwnQueue: Boolean get() = local != null || sentUri != null

    /**
     * The next list given is Soloist's own queue coming back from a song
     * librespot played in the middle of it: Soloist goes on in it, at the song
     * given. Played anew, a shuffled playlist was shuffled again, by Soloist
     * always the same way: the same songs came next, the downloaded one among
     * them, and the two or three went round without end.
     */
    var goingOn = false

    /** Whether the queue is shuffled, for the player it is handed to. */
    val shuffled: Boolean get() = shuffleShown()

    /** The songs of the list in its own order, whatever order they play in; see [handOverList]. */
    val ownOrder: List<String> get() = fullList.map { it.mediaId }

    /** The list's own order, for one that came over from librespot shuffled. */
    fun takeOwnOrder(uris: List<String>) {
        val byUri = fullList.groupBy { it.mediaId }.mapValues { it.value.toMutableList() }
        val ordered = uris.mapNotNull { byUri[it]?.removeFirstOrNull() }
        fullList = ordered + byUri.values.flatten()
    }

    /**
     * The list to hand to another player at [uri], and where in it [uri] is.
     *
     * Shuffled, in the order Soloist plays it: what played, what plays, what
     * it said comes next, and the rest of the list, mixed up, after that.
     * Handed over in the list's own order, the shuffle ended at the first
     * song played from a download.
     */
    fun handOverList(uri: String): Pair<List<MediaItem>, Int>? {
        val list = fullList
        val now = SoloistEngine.state.value
        if (shuffleShown() && now.song != null) {
            val known = list.filter { (it.mediaMetadata.durationMs ?: 0) > 0 }.associateBy { it.mediaId }
            fun of(entry: SoloistEngine.QueueEntry) = known[entry.song.uri] ?: item(entry.song, entry.source, now.contextUri)
            val said = now.previous.reversed().map(::of) +
                (known[now.song.uri] ?: item(now.song, "context", now.contextUri)) +
                now.upcoming.map(::of)
            // From where Soloist is, on: skipped to, the song is still one of
            // those to come when it is handed over.
            val from = now.previous.size
            val at = (from until said.size).firstOrNull { said[it].mediaId == uri }
            if (at != null) {
                val heard = said.mapTo(HashSet()) { it.mediaId }
                return (said + list.filter { it.mediaId !in heard }.shuffled()) to at
            }
        }
        val at = list.indexOfFirst { it.mediaId == uri }
        return if (at >= 0) list to at else null
    }

    /** [fullList] with [edit] made to what follows the song Soloist plays. */
    private fun editFullList(edit: (after: List<MediaItem>) -> List<MediaItem>) {
        val list = fullList
        val at = state.uri?.let { uri -> list.indexOfFirst { it.mediaId == uri } } ?: -1
        if (at < 0) return
        fullList = list.take(at + 1) + edit(list.drop(at + 1))
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        dropLead()
        remember(mediaItems)
        givenAt = android.os.SystemClock.elapsedRealtime()
        chosenHere = false
        if (voice?.uri != null) dropFile()
        refusedFile = null
        fullList = mediaItems
        // The song before is gone from the screen at once: nothing held of
        // it (a place, the old song kept through its dissolve, a skip) runs
        // on into the new one, which waits at its start until it is heard.
        clearSkip()
        heldPlay = null
        heldPosition = null
        if (heldSong != null) {
            heldSong = null
            main.removeCallbacks(heardYet)
        }
        main.removeCallbacks(thaw)
        frozen = null
        local = mediaItems
        localIndex = startIndex.takeIf { it != C.INDEX_UNSET }?.coerceIn(0, maxOf(0, mediaItems.lastIndex)) ?: 0
        localPosition = startPositionMs.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
        sentUri = null
        if (wantPlay && sendOrHandOver(mediaItems, localIndex, localPosition)) return done()
        // A song tapped while another plays is a skip by hand like any other,
        // and dissolves out of it the same way.
        if (wantPlay) afterFadeOut { send() }
        invalidateState()
        return done()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        remember(mediaItems)
        val waiting = local
        if (waiting != null && sentUri == null) {
            // Not sent yet: they wait in the list, after the song and before
            // the rest, and go with it.
            val at = (localIndex + 1).coerceAtMost(waiting.size)
            local = waiting.take(at) + mediaItems + waiting.drop(at)
        } else {
            val playable = mediaItems.filter {
                it.mediaId.startsWith("spotify:track:") || it.mediaId.startsWith("spotify:episode:")
            }
            val (chosen, appended) = playable.partition {
                it.mediaMetadata.extras?.getBoolean(dev.lelonio.square.ui.EXTRA_PLAY_NEXT) == true
            }
            // Songs queued by hand: Soloist's own queue, which is Spotify's,
            // where Spotify puts them: after the song and what is queued.
            if (chosen.isNotEmpty()) {
                editFullList { after -> chosen + after }
                chosen.map { it.mediaId }.forEach(SoloistEngine::addToQueue)
            }
            // The rest (autoplay, the DJ's next page) go on at the end as the
            // list's own songs. Queued, they were "queued" to Spotify, fifty
            // of them, and every song queued by hand afterwards went in line
            // behind the whole radio, out of sight.
            if (appended.isNotEmpty()) appendToSoloist(appended)
        }
        invalidateState()
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        val waiting = local ?: return editSoloistQueue { next, current ->
            // Only what is still to come: what played and what plays are
            // Soloist's. A removal reaching them is the player being emptied
            // as it is let go (a handover to librespot), not an edit, and sent
            // on it emptied Soloist's queue and left its device refusing plays.
            if (fromIndex <= current) return@editSoloistQueue null
            val from = fromIndex - current - 1
            val to = (toIndex - current - 1).coerceAtMost(next.size)
            if (from >= to) null else next.filterIndexed { i, _ -> i !in from until to }
        }
        if (sentUri != null) return done()
        val kept = waiting.filterIndexed { i, _ -> i !in fromIndex until toIndex }
        if (localIndex in fromIndex until toIndex) localPosition = 0
        localIndex = when {
            localIndex >= toIndex -> localIndex - (toIndex - fromIndex)
            localIndex >= fromIndex -> fromIndex
            else -> localIndex
        }.coerceIn(0, maxOf(0, kept.lastIndex))
        local = kept
        invalidateState()
        return done()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        val waiting = local?.toMutableList() ?: return editSoloistQueue { next, current ->
            val from = fromIndex - current - 1
            val to = toIndex - current - 1
            val at = newIndex - current - 1
            if (from < 0 || to > next.size || at < 0 || from >= to) {
                null
            } else {
                val edited = next.toMutableList()
                val moved = edited.subList(from, to).toList()
                edited.subList(from, to).clear()
                edited.addAll(at.coerceAtMost(edited.size), moved)
                edited
            }
        }
        if (sentUri != null) return done()
        val currentItem = waiting.getOrNull(localIndex)
        val moved = waiting.subList(fromIndex, toIndex).toList()
        waiting.subList(fromIndex, toIndex).clear()
        waiting.addAll(newIndex, moved)
        local = waiting
        localIndex = waiting.indexOf(currentItem).coerceAtLeast(0)
        invalidateState()
        return done()
    }

    /** [items] after everything Soloist has still to play, as songs of the list, not queued ones. */
    private fun appendToSoloist(items: List<MediaItem>) {
        // Square's own (autoplay, the DJ's next page): not smart shuffle's.
        items.forEach { SoloistEngine.queuedByHand.add(it.mediaId) }
        unfreeze()
        val now = state
        val added = items.map { item ->
            SoloistEngine.QueueEntry(
                uid = SoloistEngine.ownUid(),
                // Spotify's own name for songs that carry on past a list.
                source = "autoplay",
                song = SoloistEngine.Song(
                    uri = item.mediaId,
                    name = item.mediaMetadata.title?.toString().orEmpty(),
                    artists = listOfNotNull(item.mediaMetadata.artist?.toString()?.let { it to null }),
                    album = item.mediaMetadata.albumTitle?.toString().orEmpty(),
                    coverUrl = item.mediaMetadata.artworkUri?.toString(),
                    durationMs = item.mediaMetadata.durationMs ?: 0,
                ),
            )
        }
        val next = now.upcoming + added
        fullList = fullList + items
        SoloistEngine.expectQueue(next)
        state = SoloistEngine.state.value
        invalidateState()
        val previous = now.previous.reversed()
        scope.launch(Dispatchers.IO) { SoloistEngine.setQueue(previous, next) }
    }

    /**
     * An edit of Soloist's own queue, made in the songs still to come: [edit]
     * gets them and the playing song's index in the list shown, and returns
     * them changed, or null when there is nothing it may change. Shown at
     * once; Soloist is told with a Connect `set_queue`.
     */
    private fun editSoloistQueue(
        edit: (next: List<SoloistEngine.QueueEntry>, current: Int) -> List<SoloistEngine.QueueEntry>?,
    ): ListenableFuture<*> {
        unfreeze()
        val now = state
        val edited = edit(now.upcoming, now.previous.size) ?: return done()
        val kept = edited.map { it.song.uri }
        editFullList { after ->
            // In the edited order where Soloist's window reaches, the rest as it was.
            val window = after.take(now.upcoming.size)
            val byUri = window.groupBy { it.mediaId }.mapValues { it.value.toMutableList() }
            kept.mapNotNull { uri -> byUri[uri]?.removeFirstOrNull() } + after.drop(now.upcoming.size)
        }
        SoloistEngine.expectQueue(edited)
        state = SoloistEngine.state.value
        invalidateState()
        val previous = now.previous.reversed()
        scope.launch(Dispatchers.IO) { SoloistEngine.setQueue(previous, edited) }
        return done()
    }

    /**
     * The shuffle button: off, shuffle, smart shuffle (Spotify's
     * recommendations mixed in, chosen by Spotify for the context), off, as
     * in Spotify's own app.
     *
     * Smart shuffle is Spotify's for a context it knows: a playlist played as
     * Square's own list (a page sorted its way, or picked from) is handed to
     * Soloist as the playlist first, at the same song and time, and smart
     * shuffle is asked for once Soloist plays it.
     */
    fun cycleShuffle() {
        val ownList = state.contextUri == null || state.contextUri == SoloistEngine.LIST_CONTEXT ||
            state.contextUri?.startsWith("spotify:track:") == true
        val source = (if (ownList) SoloistEngine.listSource else state.contextUri)
            ?.takeIf { smartable(it) && smartRefusedFor != it }
        val on = shuffleShown()
        val wantSmart = on && !state.smartShuffle && source != null && local == null
        val shuffle = !on || wantSmart
        android.util.Log.i("SoloistPlayer", "shuffle ${if (wantSmart) "smart on $source" else if (shuffle) "on" else "off"}")
        askedShuffle = (shuffle to wantSmart) to System.currentTimeMillis()
        invalidateState()
        SoloistEngine.smartWanted = wantSmart
        if (!wantSmart && !state.smartShuffle) {
            handleSetShuffleModeEnabled(shuffle)
            return
        }
        // A context of Spotify's: one `set_options`, as Spotify's app sends
        // for each press of the button, and nothing played again.
        if (!ownList && state.contextUri?.startsWith("spotify:") == true) {
            thread {
                if (!SoloistEngine.setShuffleMode(shuffle, wantSmart) && wantSmart) refuseSmart(source!!)
            }
            return
        }
        if (!wantSmart) {
            // Out of smart shuffle on a context of Spotify's: the context sent
            // again as Spotify's app sends it, from where it is. Smart shuffle
            // had it played with its songs mixed up as its pages, and with
            // shuffle merely turned off Soloist put them back in that order,
            // not the playlist's.
            val context = state.contextUri?.takeIf { !ownList && it.startsWith("spotify:") }
            val current = currentMediaItem?.mediaId
            val position = currentPosition
            val paused = !wantPlay
            thread {
                if (context != null && current != null) {
                    SoloistEngine.dropOwnLeftovers(null)
                    val sent = SoloistEngine.playSpotifyContext(context, current, position, paused, ContextSort.of(context))
                    if (sent && paused) kotlinx.coroutines.runBlocking { seekWhilePaused(position) }
                    if (sent) return@thread
                }
                if (!SoloistEngine.setShuffleMode(false, false)) SoloistEngine.setShuffle(false)
            }
            return
        }
        val shown = showing().map { it.mediaId }.filter { it.startsWith("spotify:track:") || it.startsWith("spotify:episode:") }
        val current = currentMediaItem?.mediaId
        val position = currentPosition
        val paused = !wantPlay
        thread {
            // The whole playlist, not the part of it in the queue: given the
            // eighty songs a queue put back holds, Soloist shuffled those and
            // smart shuffle came out the same every time.
            val whole = runCatching {
                val list = org.json.JSONArray(dev.lelonio.square.nativecore.NativeBridge.contextTracks(source!!))
                (0 until list.length()).map { list.getString(it) }
            }.getOrNull()?.takeIf { it.isNotEmpty() }
            whole?.let { ownTracks = source!! to it.toSet() }
            val uris = mixedUp(whole?.takeIf { current in it } ?: shown, current)
            val index = uris.indexOf(current)
            val replay = ownList || (whole != null && whole.size > SoloistEngine.state.value.let { it.previous.size + it.upcoming.size + 1 })
            if (replay) {
                if (index < 0 || !SoloistEngine.playContext(source!!, uris, index, position, paused)) {
                    if (ownList) {
                        refuseSmart(source!!)
                        return@thread
                    }
                }
                // Soloist answers the play before it has the context open;
                // asked at once, the options went to the list still playing.
                val until = System.currentTimeMillis() + 5_000
                while (SoloistEngine.state.value.contextUri != source && System.currentTimeMillis() < until) Thread.sleep(150)
                // The same context again: nothing to wait for in its name, so
                // a moment for Soloist to open it.
                if (!ownList) Thread.sleep(1_500)
            }
            // Before smart shuffle is asked for: the queue stays ahead of any
            // context, and the list's songs would play before the playlist.
            SoloistEngine.dropOwnList()
            if (!SoloistEngine.setShuffleMode(true, true)) refuseSmart(source!!)
        }
    }

    /**
     * The shuffle mode the button last asked for, and when: shown until
     * Soloist has it. Smart shuffle goes by way of a new play of the
     * playlist, which turns shuffle off, and the button showed plain play a
     * moment before it showed smart shuffle.
     */
    private var askedShuffle: Pair<Pair<Boolean, Boolean>, Long>? = null

    private fun askedMode(): Pair<Boolean, Boolean>? {
        val (mode, at) = askedShuffle ?: return null
        val (shuffle, smart) = mode
        if (System.currentTimeMillis() - at > ASKED_SHOWN_MS || (state.shuffle == shuffle && state.smartShuffle == smart)) {
            askedShuffle = null
            return null
        }
        return mode
    }

    private fun shuffleShown() = askedMode()?.first ?: if (local != null) SoloistEngine.shuffleWanted(context) else state.shuffle
    private fun smartShown() = askedMode()?.second ?: state.smartShuffle

    /**
     * Whether a song was put in by smart shuffle. Soloist gives them out as
     * the context's own, with nothing to tell them apart: a song in the queue
     * that is not in the playlist is one Spotify added.
     */
    private fun recommended(uri: String, source: String): Boolean {
        if (!smartShown() || source == "queue" || uri in SoloistEngine.queuedByHand) return false
        if (source.contains("recommendation") || uri in SoloistEngine.recommended) return true
        val context = state.contextUri?.takeIf { smartable(it) } ?: return false
        val own = ownTracks?.takeIf { it.first == context }?.second
        if (own == null) {
            loadOwnTracks(context)
            return false
        }
        return uri !in own
    }

    /** The songs of the context smart shuffle plays, as Spotify lists them; see [recommended]. */
    @Volatile private var ownTracks: Pair<String, Set<String>>? = null
    @Volatile private var loadingOwn: String? = null

    private fun loadOwnTracks(context: String) {
        if (loadingOwn == context) return
        loadingOwn = context
        thread {
            val tracks = runCatching {
                val list = org.json.JSONArray(dev.lelonio.square.nativecore.NativeBridge.contextTracks(context))
                (0 until list.length()).map { list.getString(it) }.toSet()
            }.onFailure { android.util.Log.w("SoloistPlayer", "songs of $context not known: ${it.message}") }.getOrNull()
            main.post {
                loadingOwn = null
                if (tracks.isNullOrEmpty()) return@post
                android.util.Log.i("SoloistPlayer", "smart shuffle: ${tracks.size} songs of the playlist, the rest added")
                ownTracks = context to tracks
                invalidateState()
            }
        }
    }

    /**
     * [uris] in a new random order, [current] first. Smart shuffle orders a
     * context the same way every time it is given the same songs in the same
     * order: sent in the playlist's own order, every press came out as the
     * same list.
     */
    private fun mixedUp(uris: List<String>, current: String?): List<String> {
        val rest = uris.filter { it != current }.shuffled()
        return if (current != null && current in uris) listOf(current) + rest else rest
    }

    /** The context smart shuffle was last refused for; see [cycleShuffle]. */
    @Volatile private var smartRefusedFor: String? = null

    /** Contexts Spotify mixes recommendations into: the listener's playlists and Liked Songs. */
    private fun smartable(uri: String) =
        uri.startsWith("spotify:playlist:") || uri.endsWith(":collection") || uri.startsWith("spotify:collection")

    /**
     * Refused for this context (Spotify's own playlists, the Daily Mixes
     * among them, take no smart shuffle): said, and the next press turns
     * shuffle off.
     */
    private fun refuseSmart(uri: String) {
        smartRefusedFor = uri
        main.post {
            android.widget.Toast.makeText(context, dev.lelonio.square.R.string.smart_shuffle_unavailable, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        SoloistEngine.setShuffle(shuffleModeEnabled)
        if (!shuffleModeEnabled) SoloistEngine.smartWanted = false
        invalidateState()
        // Spotify's shuffle leaves the queue alone, and a list of Square's
        // own is in the queue; see SoloistEngine.reorderOwnList.
        SoloistEngine.reorderOwnList(shuffleModeEnabled)
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        val mode = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> "track"
            Player.REPEAT_MODE_ALL -> "context"
            else -> "off"
        }
        askedRepeat = mode
        askedRepeatAt = System.currentTimeMillis()
        SoloistEngine.setRepeat(mode)
        return done()
    }

    /**
     * The repeat last asked for: what the button shows until Soloist says it
     * too. A queue still waiting to be sent (one put back as the app starts)
     * has no word of Soloist's to go by, and showed the button off whatever
     * it was, and whatever was pressed.
     */
    private var askedRepeat: String? = null
    private var askedRepeatAt = 0L

    private fun repeatShown(): String {
        val asked = askedRepeat ?: return state.repeat
        if (local == null && (asked == state.repeat || System.currentTimeMillis() - askedRepeatAt > ASKED_SHOWN_MS)) {
            askedRepeat = null
            return state.repeat
        }
        return asked
    }

    /**
     * Tempo and pitch, done by Square's output on the way out of Soloist, as
     * for the Spotify engine.
     */
    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        parameters = playbackParameters
        output.setSpeedAndPitch(playbackParameters.speed, playbackParameters.pitch)
        AudioEffects.rememberSpeedAndPitch(playbackParameters.speed, playbackParameters.pitch)
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        dropLead()
        focus.abandonFocus()
        dropFile()
        wantPlay = false
        stoppedForOther = true
        // A play still being asked again gives up: it is retried for several
        // seconds while Soloist's device is being registered, and one that
        // got through after the queue had gone to librespot (a local file, a
        // download) made Soloist the account's active device. librespot was
        // made inactive, dropped the song it had just loaded, and Soloist
        // played on from a queue of its own (#293).
        SoloistEngine.supersedePlays()
        clearSkip()
        // The music already given out goes too, faded: stopped for another
        // player (a downloaded song, on librespot), Soloist paused but the ten
        // seconds or so libpulse holds played on at full level under the new
        // song. A skip's flag still up would have it taken for a change of
        // song and played on as well.
        main.removeCallbacks(dropFlag)
        dropFlag.run()
        unfreeze()
        // Not once a newer Soloist player has the music: handed straight
        // back (a skip off a download), its song would be stopped and
        // dropped; the output this fade closed is opened again for it.
        // At a crossfade into a download, Soloist's song goes under the
        // download's as one song into the next; let go of for a skip, as a
        // skip goes: over the skip fade, or cut when that is off.
        val skipFade = (context.applicationContext as? dev.lelonio.square.SquareApplication)?.preferences?.skipFadeMs() ?: 0
        val fade = if (handingAtCrossfade) STOP_FADE_MS else skipFade.toLong().coerceAtLeast(CUT_FADE_MS)
        handingAtCrossfade = false
        output.fadeOutThen(fade) {
            if (built == generation) SoloistAudio.letGoNow() else output.finishTrackChange()
        }
        // Soloist itself paused a moment later, unless another player has
        // taken over meanwhile (this one released, the pause with it): paused
        // at once, Soloist told the account it was the device playing, and
        // librespot, taking a downloaded song, was made inactive and dropped
        // the song.
        main.postDelayed({ if (!wantPlay) SoloistEngine.pause() }, STOP_PAUSE_DELAY_MS)
        stoppedAt = android.os.SystemClock.elapsedRealtime()
        return done()
    }

    /** The queue is going to librespot at a crossfade, not a skip; see [handleStop]. */
    private var handingAtCrossfade = false

    /** When [handleStop] let Soloist go for another player (elapsed realtime), 0 if not. */
    private var stoppedAt = 0L

    /** Which Soloist player this is, counted from the first; see [handleRelease]. */
    private val generation = ++built

    override fun handleRelease(): ListenableFuture<*> {
        // As in handleStop: no play of this player's may land after it.
        SoloistEngine.supersedePlays()
        dropFile()
        if (FileVoice.current === voice) FileVoice.current = null
        focus.release()
        output.duck(false)
        dev.lelonio.square.playback.Mixes.soloistMixing(false)
        main.removeCallbacksAndMessages(null)
        // The pause handleStop put off still comes, released or not, if
        // Soloist is then still the account's device and playing: let go of
        // for a download on librespot, it played on to the end of its song
        // and into the next, and the account, hearing from it, took the
        // playback back from librespot (which stopped the download's song).
        // Not if librespot has taken the playback by then, as it should:
        // Soloist has stopped itself, and a pause to it now told the account
        // it was the device playing (#293).
        if (stoppedAt > 0 && !wantPlay) {
            val left = (STOP_PAUSE_DELAY_MS - (android.os.SystemClock.elapsedRealtime() - stoppedAt)).coerceAtLeast(0)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                val soloist = SoloistEngine.state.value
                // Not once another Soloist player has been built: Soloist
                // playing then is that one's, handed back a song later (a
                // skip off a download), and the pause stopped it under it.
                if (built == generation && soloist.active && soloist.playing) {
                    android.util.Log.i("SoloistPlayer", "let go of, and still the account's device playing: paused")
                    SoloistEngine.pause()
                }
            }, left)
        }
        scope.cancel()
        return done()
    }

    // ----------------------------------------------------------------- fades

    /** A skip faded the music out; it comes back up with the new song. */
    private var pendingFadeIn = false

    /**
     * A change of song asked for by hand. With the skip fade on, libpulse
     * dissolves the old song into the new one (the flag says this cork is a
     * skip); otherwise the output is faded out shortly, so nothing is cut off
     * mid-note.
     */
    private fun afterFadeOut(action: () -> Unit) {
        // Nothing of Soloist's to fade while it waits behind a file, and what
        // it holds of that song is not to be laid under the next one.
        if (!wantPlay || inFile) return action()
        val skip = (context.applicationContext as? dev.lelonio.square.SquareApplication)?.preferences?.skipFadeMs() ?: 0
        if (skip > 0) {
            raiseSkipFlag(skip.toLong())
            return action()
        }
        // The fade and the command together: Soloist starts on the new song
        // at once, the old one fading meanwhile. Faded first and sent after,
        // every skip waited the fade out before Soloist even heard of it.
        pendingFadeIn = true
        main.removeCallbacks(fadeInFallback)
        main.postDelayed(fadeInFallback, FADE_IN_FALLBACK_MS)
        output.fadeOutThen(SHORT_FADE_MS) {}
        action()
    }

    private val dropFlag = Runnable { runCatching { SoloistEngine.skipFlag(context).delete() } }

    /** Tells libpulse the cork Soloist is about to make is a change of song, and its dissolve. */
    private fun raiseSkipFlag(ms: Long, holdTitle: Boolean = false) {
        // Only a song ending into the next one waits to show it: a skip by
        // hand is answered at once, as a button should be.
        if (holdTitle) freeze()
        runCatching { SoloistEngine.skipFlag(context).writeText(ms.toString()) }
        main.removeCallbacks(dropFlag)
        main.postDelayed(dropFlag, 6000)
    }

    private fun crossfadeMs(): Long = dev.lelonio.square.data.CrossfadeStore(context).durationMs().toLong()

    /**
     * The crossfade between songs that end by themselves. Soloist has none it
     * can be told to make, so the next song is skipped to as the old one has
     * the crossfade left to play, and libpulse lays the rest of the old one
     * under it.
     */
    /** The song a crossfade was last started out of, so each song makes one. */
    private var crossfadedFrom: Int = -1

    /** The song a blocked crossfade was last logged for; see [crossfade]. */
    private var blockedNoted: Int = -1
    private var waitNoted: Int = -1
    private var lastLeft = 0L

    /** Soloist's words on its place since libpulse's last flush; see [crossfade]. */
    private var flushSeen = 0L
    private var wordsSinceFlush = 0
    private var wordSeen: SoloistEngine.Anchor? = null

    /**
     * The crossfade between songs that end by themselves. Soloist has none it
     * can be told to make, so the next song is skipped to as the old one has
     * the crossfade left to play, and libpulse lays the rest of the old one
     * under it. Looked at four times a second rather than set once on a
     * timer: a timer was cancelled by any passing state of Soloist's with no
     * position in it (while it buffers), and the song then ran out without a
     * dissolve.
     */
    private val crossfade = object : Runnable {
        override fun run() {
            main.postDelayed(this, CROSSFADE_WATCH_MS)
            if (inFile) return
            val cross = crossfadeMs()
            val anchor = state.anchor ?: return
            if (cross <= 0 || !state.playing || state.durationMs <= 0) return
            if (state.repeat == "track" || crossfadedFrom == state.trackSerial) return
            val blocked = when {
                local != null -> "a queue still to be sent"
                skipping != null -> "a skip on its way"
                frozen != null -> "the last title still held"
                state.upcoming.isEmpty() -> "nothing up next"
                SoloistEngine.ownCrossfade -> "Soloist's own crossfade"
                // A playlist mixed in Spotify's app, played as itself: Soloist
                // makes its transitions (see SoloistRuntime's audio.automix),
                // and skipping ahead for a dissolve of Square's took the song
                // away before its transition came. Soloist 2.0 no longer says
                // so in its log, so the playlist's own mix is what decides.
                SoloistEngine.automixing.value ||
                    dev.lelonio.square.playback.Mixes.playing.value -> "Soloist's own mix"
                else -> null
            }
            if (blocked != null) {
                // Said once a song, near its end: a dissolve that never came
                // has its reason in the report.
                val near = state.durationMs - (heldPosition?.now() ?: anchor.now()) < cross + 5_000
                if (near && blockedNoted != state.trackSerial) {
                    blockedNoted = state.trackSerial
                    android.util.Log.i("SoloistPlayer", "no crossfade for this song: $blocked")
                }
                return
            }
            // Before Soloist has decoded to the end of the song, which it does
            // as far ahead of the music as libpulse keeps (more than the
            // crossfade, with a longer skip fade): reached first, Soloist went
            // on to the next song by itself, with no dissolve at all.
            // Decided only on what is known to be so: libpulse's word since
            // the last flush, and a place that is this song's own and heard.
            // Decided on less (what libpulse held before a seek, the last
            // song's place a moment after the change), a song was taken to
            // be past the point of no return and ran out with no dissolve.
            // A seek asked for counts only once Soloist has done it, which
            // its flush says: libpulse's words between the two are still the
            // music before the seek.
            val seekPending = heldPosition != null && SoloistAudio.flushedAt < heldElapsed
            val since = maxOf(SoloistAudio.flushedAt, if (heldPosition != null) heldElapsed else 0L)
            val fresh = !seekPending && SoloistAudio.aheadAt > since && SoloistAudio.aheadMs > 0
            val ownPlace = heldPosition != null || (state.anchorUri == state.uri && state.heard && !awaitingSong())
            if (!fresh || !ownPlace) {
                val near = state.durationMs - (heldPosition?.now() ?: anchor.now()) < cross + 8_000
                if (near && waitNoted != state.trackSerial) {
                    waitNoted = state.trackSerial
                    android.util.Log.i(
                        "SoloistPlayer",
                        "crossfade waits: fresh=$fresh (said ${SoloistAudio.aheadAt - since} ms after) heard=${state.heard} " +
                            "own=${state.anchorUri == state.uri} awaiting=${awaitingSong()} held=${heldPosition != null}",
                    )
                }
                return
            }
            // Not only what libpulse held at its last word but what it may
            // hold by the next look: it lets Soloist fill it in bursts, up to
            // what it offers, which grows a second each second from a flush
            // (RING_MS in pulse.c) to the most asked for. Taken from its last
            // word alone, a burst between two looks put the next song in it
            // and the dissolve was lost, after every pause near a song's end.
            val sinceFlush = android.os.SystemClock.elapsedRealtime() - since
            val most = SoloistEngine.aheadMs(context)
            val held = SoloistAudio.aheadMs.toLong()
            val speed = AudioEffects.speed.value.coerceAtLeast(0.1f)
            // Where the song is as the listener sees it: just after a seek,
            // Soloist's own word still has the place before it, and the end
            // was found only once Soloist had gone on to the next song.
            val left = state.durationMs - (heldPosition?.now() ?: anchor.now())
            // Close to the point, looked at fifty times a second: the skip
            // goes out as the song has just what libpulse holds left to play,
            // all of it the dissolve's tail. A quarter of a second apart, it
            // went out with up to that much more (two seconds more just after
            // a seek, where the margin had to be wide), and the end of the
            // song was cut.
            val watch = if (left - maxOf(held, most) < CROSSFADE_CLOSE_MS + CROSSFADE_JUMP_MS) CROSSFADE_CLOSE_WATCH_MS else CROSSFADE_WATCH_MS
            if (watch != CROSSFADE_WATCH_MS) {
                main.removeCallbacks(this)
                main.postDelayed(this, watch)
            }
            val offered = (LIBPULSE_RING_MS + sinceFlush + watch).coerceIn(LIBPULSE_RING_MS, most)
            val ahead = maxOf(held, offered)
            // Soloist's place after a seek (the listener's, or one back to what
            // was heard at a play) is to be trusted from its second word on:
            // its first had the place asked for while its music went on from
            // further, by up to four seconds, which the next word said, and
            // the window went by between two looks. Until then the skip goes
            // out that much sooner: a few seconds of the song's end lost
            // under the dissolve rather than no dissolve at all.
            if (SoloistAudio.flushedAt != flushSeen) {
                flushSeen = SoloistAudio.flushedAt
                wordsSinceFlush = 0
                wordSeen = anchor
            }
            if (anchor !== wordSeen) {
                wordSeen = anchor
                wordsSinceFlush++
            }
            val young = android.os.SystemClock.elapsedRealtime() - flushSeen < CROSSFADE_YOUNG_MS && wordsSinceFlush < 2
            val due = ahead + CROSSFADE_MARGIN_MS + (if (young) CROSSFADE_JUMP_MS else 0) + (watch * speed).toLong()
            if (lastLeft - left > 600 && lastLeft - left < 30_000) {
                android.util.Log.i(
                    "SoloistPlayer",
                    "crossfade look: the end came ${lastLeft - left} ms nearer in one look " +
                        "(held=${heldPosition?.now()} anchor=${anchor.now()} pos=${anchor.positionMs} audioAt=${anchor.audioAtMs.toLong()} " +
                        "audible=${SoloistAudio.audiblePlayedMs().toLong()} played=${SoloistAudio.playedMs().toLong()})",
                )
            }
            if (left > due) {
                lastLeft = left
                return
            }
            crossfadedFrom = state.trackSerial
            if (left < ahead) {
                android.util.Log.i("SoloistPlayer", "crossfade missed: $left ms left (last look $lastLeft), Soloist has the next song already (libpulse ahead $ahead ms)")
                return
            }
            state.upcoming.firstOrNull()?.song?.uri?.takeIf(::hasFile)?.let { nextUri ->
                return leadInto(nextUri, (minOf(left, cross) / speed).toLong())
            }
            // The next song played from a download: librespot's, handed the
            // list here, at the same well-timed point, rather than Soloist
            // skipping into it and streaming it. The engine change planned
            // for it elsewhere (PlaybackService.planEngineChange) hangs on
            // more than this does, and missed it.
            state.upcoming.firstOrNull()?.song?.uri?.takeIf(playsElsewhere)?.let { nextUri ->
                val whole = handOverList(nextUri)
                if (whole != null) {
                    android.util.Log.i("SoloistPlayer", "crossfade into a download: $left ms before the end, librespot takes $nextUri")
                    handingAtCrossfade = true
                    elsewhere(whole.first, whole.second, 0L, true)
                    return
                }
            }
            android.util.Log.i("SoloistPlayer", "crossfade of $cross ms into the next song, $left ms before the end (libpulse held $held ms, may hold $ahead)")
            raiseSkipFlag(cross, holdTitle = true)
            SoloistEngine.next()
        }
    }

    private fun scheduleCrossfade() {
        main.removeCallbacks(crossfade)
        main.post(crossfade)
    }

    // --------------------------------------------------------------- effects

    private fun bindEffects() {
        scope.launch {
            kotlinx.coroutines.flow.combine(AudioEffects.speed, AudioEffects.pitch) { s, p -> s to p }
                .collect { (speed, pitch) -> output.setSpeedAndPitch(speed, pitch) }
        }
        scope.launch { AudioEffects.reverb.collect(output::setReverbAmount) }
        (context.applicationContext as? dev.lelonio.square.SquareApplication)?.effectQuality?.let { quality ->
            scope.launch {
                quality.quality.collect { output.setLightEffects(it == dev.lelonio.square.data.EffectQuality.Light) }
            }
        }
    }

    // ----------------------------------------------------------------- items

    /** The songs seen coming after the end of [carriedOnFrom]'s own, by address. */
    private val carriedOn = mutableSetOf<String>()
    private var carriedOnFrom: String? = null

    /**
     * The song playing. Soloist gives the context for it whatever it came
     * from, so one that goes on after the list is known by having been seen
     * coming as such, and is not named after the list.
     */
    private fun playingItem(song: SoloistEngine.Song, from: SoloistEngine.State): MediaItem {
        if (carriedOnFrom != from.contextUri) {
            carriedOnFrom = from.contextUri
            carriedOn.clear()
        }
        from.upcoming.forEach { if (it.source == "autoplay") carriedOn += it.song.uri }
        return item(song, "context", from.contextUri, after = song.uri in carriedOn)
    }

    /**
     * A song of Soloist's as a queue item, with what the app reads from one;
     * [after] for one that goes on where the list was over.
     */
    private fun item(
        song: SoloistEngine.Song,
        source: String,
        contextUri: String?,
        after: Boolean = source == "autoplay",
    ): MediaItem {
        val fromContext = source == "context" && contextUri != null && contextUri != SoloistEngine.LIST_CONTEXT &&
            !contextUri.startsWith("spotify:track:")
        // A song queued by hand is from nowhere: it was named after the
        // playlist playing around it, which read as the song being in it.
        val byHand = source == "queue" || song.uri in SoloistEngine.queuedByHand
        val label = when {
            // What goes on after a list is not in it, and is not named after
            // it. Square's own additions may come with a name (the DJ's).
            after -> labels[song.uri]
            byHand -> null
            else -> labelFor(song.uri, contextUri)
        }
        if (song.name.isEmpty()) {
            known[song.uri]?.let { described ->
                val extras = Bundle(described.extras ?: Bundle()).apply {
                    if (fromContext) putString(EXTRA_CONTEXT_URI, contextUri) else remove(EXTRA_CONTEXT_URI)
                    putBoolean(EXTRA_CONTEXT_ORDERED, fromContext)
                    if (label != null) {
                        putString(dev.lelonio.square.ui.EXTRA_CONTEXT_LABEL, label)
                    } else {
                        remove(dev.lelonio.square.ui.EXTRA_CONTEXT_LABEL)
                    }
                    putBoolean(dev.lelonio.square.data.SmartShuffle.MODE, smartShown())
                    putBoolean(dev.lelonio.square.data.SmartShuffle.RECOMMENDED, recommended(song.uri, source))
                }
                return MediaItem.Builder().setMediaId(song.uri).setUri(song.uri)
                    .setMediaMetadata(described.buildUpon().setExtras(extras).build()).build()
            }
        }
        return MediaItem.Builder()
            .setMediaId(song.uri)
            .setUri(song.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.name)
                    .setArtist(dev.lelonio.square.data.ImportedFiles.artistOf(song.uri, song.artists.joinToString(", ") { it.first }))
                    .setAlbumTitle(song.album.takeIf { it.isNotEmpty() })
                    .setDurationMs(song.durationMs.takeIf { it > 0 } ?: known[song.uri]?.durationMs)
                    .setArtworkUri(song.coverUrl?.let(android.net.Uri::parse) ?: known[song.uri]?.artworkUri)
                    .setExtras(
                        Bundle().apply {
                            if (fromContext) putString(EXTRA_CONTEXT_URI, contextUri)
                            putBoolean(EXTRA_CONTEXT_ORDERED, fromContext)
                            label?.let { putString(dev.lelonio.square.ui.EXTRA_CONTEXT_LABEL, it) }
                            putBoolean(dev.lelonio.square.data.SmartShuffle.MODE, smartShown())
                            putBoolean(dev.lelonio.square.data.SmartShuffle.RECOMMENDED, recommended(song.uri, source))
                            song.artists.firstOrNull()?.second?.let { putString(EXTRA_ARTIST_URI, it) }
                            song.albumUri?.let { putString(EXTRA_ALBUM_URI, it) }
                            if (song.explicit) putBoolean(EXTRA_EXPLICIT, true)
                            val credited = song.artists.filter { it.second != null }
                            if (credited.isNotEmpty()) {
                                putStringArrayList(EXTRA_ARTIST_NAMES, ArrayList(credited.map { it.first }))
                                putStringArrayList(EXTRA_ARTIST_URIS, ArrayList(credited.map { it.second!! }))
                            }
                        },
                    )
                    .build(),
            )
            .build()
    }

    // ------------------------------------------------------------- at launch

    /**
     * On opening, the account's own playback rather than this app's last
     * queue, when the account has one and Soloist is not playing it: what the
     * desktop app played is what play here carries on.
     */
    private suspend fun adoptAccount() {
        SoloistEngine.state.first { it.loggedIn }
        var seen: org.json.JSONObject? = null
        for (attempt in 0 until 20) {
            seen = withContext(Dispatchers.IO) {
                runCatching { org.json.JSONObject(dev.lelonio.square.nativecore.NativeBridge.remoteState()) }.getOrNull()
            }?.takeIf { it.optString("uri").isNotEmpty() }
            if (seen != null) break
            kotlinx.coroutines.delay(500)
        }
        val account = seen ?: return
        val uri = account.optString("uri")
        val contextUri = account.optString("contextUri").takeIf { it.startsWith("spotify:") && it != SoloistEngine.LIST_CONTEXT && !it.startsWith("spotify:track:") }
        if (state.playing || wantPlay) return
        val shown = showing().getOrNull(currentIndex())?.mediaId
        if (shown == uri) return
        var found = runCatching { resolve(contextUri, uri) }.getOrNull().orEmpty()
        var at = found.indexOfFirst { it.mediaId == uri }
        if (at < 0) {
            found = runCatching { resolve(null, uri) }.getOrNull().orEmpty().take(1) + found
            at = 0
        }
        if (found.isEmpty() || state.playing || wantPlay) return
        remember(found)
        local = found
        localIndex = at
        localPosition = account.optLong("positionMs")
        sentUri = null
        invalidateState()
    }

    init {
        check(looper == Looper.getMainLooper())
        begin()
    }

    companion object {
        /**
         * What is known of songs Soloist names without describing (the songs of
         * a list sent from here come back as bare URIs): the items this app
         * sent, and catalogue reads for the rest. Not the player's own: each song from a download is a
         * new player afterwards, and what was known of a queued song went with
         * the old one.
         */
        private val known = object : LinkedHashMap<String, MediaMetadata>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, MediaMetadata>?) = size > 3_000
        }

        /** Soloist players built so far; see [generation]. */
        private var built = 0
        /**
         * The song Soloist last named. Of all players: back on the network a
         * new one takes over from librespot, and the song Soloist names again
         * is the one it told the player before.
         */
        @Volatile
        private var lastNamed: String? = null

        /** How long after a play Soloist may still name the song it had. */
        private const val OLD_SONG_MS = 3_000L

        /** Whether the account's playback has been looked at since the app started. */
        @Volatile
        private var adoptedAtLaunch = false

        private const val REMOTE_STEPS = 16
        private const val REMOTE_HOLD_MS = 2_000L
        private val REMOTE_COMMANDS: Player.Commands by lazy {
            COMMANDS.buildUpon().addAll(
                Player.COMMAND_GET_DEVICE_VOLUME,
                Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
            ).build()
        }

        /** How often a sleep timer's fade lowers the music, and how long the pause after it takes. */
        private const val SLEEP_STEP_MS = 100L
        private const val SLEEP_SETTLE_MS = 800L

        /** How much of a list of Square's own is queued after its song; see send. */
        private const val QUEUE_AFTER = 80
        private const val HOLD_MS = 4000L

        /** Below this, where Soloist is in a song played from its file is its start. */
        private const val FILE_FROM_START_MS = 3_000L

        /** A streamed song skipped into a file fades in no more than this: Soloist drops it then. */
        private const val FILE_SKIP_FADE_MS = 500L

        /** How often Soloist, back from having no network, is asked to be the account's player. */
        private const val ACTIVATE_EVERY_MS = 6_000L

        /** Less left of a streamed song than this is no dissolve into a file. */
        private const val OVERLAP_MIN_MS = 300L

        /** How long a file's end goes on for want of Soloist's next song. */
        private const val FILE_TAIL_MS = 6_000L

        /** A play this soon after a list was given is that list's; see [chosenHere]. */
        private const val GIVEN_TO_PLAY_MS = 3_000L

        /** Songs of Soloist's queue shown ahead. */
        private const val MAX_UPCOMING = 200

        /** A skip's fade when the listener's own is off: long enough not to click. */
        private const val SHORT_FADE_MS = 120L

        /** How long the gate a short fade shuts stays shut without a new song; see [fadeInFallback]. */
        private const val FADE_IN_FALLBACK_MS = 12_000L

        /** How long a skip is shown ahead of Soloist; see [skipping]. */
        private const val SKIP_SHOWN_MS = 10_000L

        /** How long the taps of a run of skips are gathered before the last is sent. */
        private const val SKIP_GATHER_MS = 250L

        /** How long plays picked one after another are gathered; see [send]. */
        private const val SEND_GATHER_MS = 300L

        /** How long a song asked for is shown waiting for its music at most; see [awaitingSong]. */
        private const val AWAIT_MAX_MS = 15_000L

        /** Less than this to wait before a song is heard is shown at once; see holdUntilHeard. */
        private const val HELD_MIN_MS = 30.0

        /** More than this is no song's start Square has the music for; see holdUntilHeard. */
        private const val HELD_MAX_MS = 15_000.0
        private const val AWAIT_RECHECK_MS = 1_000L

        /** How often the music is looked at, and how long it may stand before the song counts as loading. */
        private const val MUSIC_WATCH_MS = 500L
        private const val DRY_MS = 1_500L

        /** Below this a song not heard yet is shown at its start; see [startOf]. */
        private const val SONG_START_MS = 2_000L

        /**
         * How long before Soloist decodes to the end a crossfade is asked for.
         * Wider than the look's own step: each word of Soloist's on its place
         * moves the reckoned end by up to some 800 ms, and with 300 ms a jump
         * stepped over the whole window, the song running out undissolved.
         */
        private const val CROSSFADE_MARGIN_MS = 1_000L

        /** A pause shorter than this is still held in the output; see backToHeard. */
        private const val BACK_TO_HEARD_AFTER_MS = 600L

        /** Less ahead than this is not heard as a jump; see backToHeard. */
        private const val BACK_TO_HEARD_MIN_MS = 200L

        /** What Soloist may be ahead of the music at a pause beyond what libpulse held; see backToHeard. */
        private const val BACK_TO_HEARD_SLACK_MS = 1_500L

        /** How long Soloist's music fades as another player takes over; see [handleStop]. */
        private const val STOP_FADE_MS = 1_500L
        /** A cut, with the click taken off it. */
        private const val CUT_FADE_MS = 30L
        private const val STOP_PAUSE_DELAY_MS = 5_000L

        /** How long a queue put back waits for Soloist to sign in; see [preload]. */
        private const val PRELOAD_WAIT_MS = 60_000L

        /** How long the shuffle mode asked for is shown before Soloist says it; see [askedShuffle]. */
        private const val ASKED_SHOWN_MS = 8_000L

        /** How far from the skip's point the end is looked for fifty times a second; see [crossfade]. */
        private const val CROSSFADE_CLOSE_MS = 2_000L
        private const val CROSSFADE_CLOSE_WATCH_MS = 20L

        /** How long after a flush Soloist's place may still jump, and by how much; see [crossfade]. */
        private const val CROSSFADE_YOUNG_MS = 4_000L
        private const val CROSSFADE_JUMP_MS = 4_000L

        /** How often the end of the song is looked for. */
        private const val CROSSFADE_WATCH_MS = 250L

        /** libpulse's own ring, what it offers just after a flush; RING_MS in soloist/pulse/pulse.c. */
        private const val LIBPULSE_RING_MS = 1_500L

        private val COMMANDS = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA, Player.COMMAND_RELEASE,
            Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_SET_SHUFFLE_MODE,
            Player.COMMAND_SET_SPEED_AND_PITCH,
        ).build()
    }
}

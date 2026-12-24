package dev.lelonio.square.playback.soloist

import android.util.Log
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Soloist's audio into Square's own output.
 *
 * Soloist plays through our libpulse.so.0, which with SQUARE_PCM_FIFO set
 * writes packets to a FIFO this reads: a format packet when a stream begins,
 * 16-bit PCM, and pause, resume and flush. The PCM goes to the same
 * AudioOutput the Spotify engine writes to, so karaoke, tempo and pitch, the
 * equaliser and the reverb apply to it as they do to everything else. The
 * pace is the AudioTrack's: a write blocks until it has room, the read stops
 * with it, and Soloist's writes stop behind that.
 */
object SoloistAudio {
    /** How soon after a flush a cork is Soloist changing song rather than pausing. */
    private const val CHANGE_CORK_MS = 3_000L

    /** How long after a pause asked for here a cork is that pause; see 'P'. */
    private const val PAUSE_ASKED_MS = 2_000L

    /** When a pause was last asked for here (elapsed realtime); see 'P'. */
    @Volatile
    var pauseAskedAt = 0L

    /** A cork played through as a change of song, until Soloist says whether it was a pause; see [corkWasPause]. */
    @Volatile
    private var corkPlayedOn = false

    /**
     * Soloist paused after a cork that was played through as a change of song
     * (a pause from another device, in a dissolve's first seconds): the
     * output stopped now, as it would have been then.
     */
    fun corkWasPause() {
        if (!corkPlayedOn) return
        corkPlayedOn = false
        Log.i(TAG, "the cork played through was a pause")
        pauseNow()
    }

    private const val TAG = "SoloistAudio"

    @Volatile
    private var reader: Thread? = null

    /**
     * Bumped when the song after a dissolve is first heard (libpulse's 'N'):
     * the player shows the new song then, not at the skip, which comes a
     * second or so before while the new one loads under the old.
     */
    val newSongHeard = kotlinx.coroutines.flow.MutableStateFlow(0)

    /**
     * Bumped when music reaches the output after a stop: the moment a player
     * handing over to Soloist can let its own song go without a silence.
     */
    val sounding = kotlinx.coroutines.flow.MutableStateFlow(0)

    /**
     * How much music has gone to the output, in milliseconds of the song: it
     * moves at the tempo the output plays it at (whatever the listener set, as
     * the stretcher makes it) and stops when the music does.
     */
    fun playedMs(): Double = output.musicMs()

    /** How much of it has come out of the speaker; see AudioOutput.heardMs. */
    fun audiblePlayedMs(): Double = output.heardMs()

    /** Which moment of Soloist's is which piece of music, and where its song began in it. */
    internal val stamps = dev.lelonio.square.playback.core.Stamps()

    /**
     * The piece of music ([playedMs]) Soloist's word is of, the song at
     * [positionMs] at [wallMs], and whether that is known yet: a word is often
     * here before the music it is about, which is up to a third of a second in
     * the FIFO. Until then it is reckoned.
     */
    fun placed(positionMs: Long, wallMs: Long): Pair<Double, Boolean> =
        stamps.place(positionMs, wallMs.toDouble(), playedMs(), speed())

    /** The same of a moment nobody said anything about. */
    fun musicAt(wallMs: Long): Pair<Double, Boolean> = stamps.musicAt(wallMs.toDouble(), playedMs(), speed())

    private fun speed() = dev.lelonio.square.playback.AudioEffects.speed.value.toDouble()

    /** Where on the music the song, or the run of it, that is at [atMusic] began; see Stamps.partStart. */
    fun partStart(atMusic: Double): Double = stamps.partStart(atMusic)

    /**
     * How much music Soloist has handed libpulse that is not heard yet, as
     * libpulse tells it five times a second: Soloist's word on the song runs
     * this far ahead of the music.
     */
    @Volatile
    var aheadMs: Int = 0

    /** When libpulse last said [aheadMs] (elapsed realtime): after a flush, nothing it said before counts. */
    @Volatile
    var aheadAt: Long = 0L
        private set

    /** When libpulse last dropped what it held (a skip, a seek), elapsedRealtime. */
    @Volatile
    var flushedAt: Long = 0
        private set

    /**
     * Where in the music the DJ's voice starts or stops, by [playedMs]: Soloist
     * says so as it prepares each piece, as far ahead of the music as libpulse
     * holds, and the switch is made when that point is written.
     */
    private val speechAt = java.util.ArrayDeque<Pair<Double, Boolean>>()

    /** Whether what is being written is the DJ talking; see AudioOutput.writeVoice. */
    @Volatile
    private var speaking = false

    /** Soloist began preparing speech ([speech]) or music: heard once what is ahead of it is. */
    fun speechNext(speech: Boolean) {
        val at = playedMs() + aheadMs
        synchronized(speechAt) { speechAt.addLast(at to speech) }
    }
    @Volatile
    private var awaitingSound = true

    /** Soloist's output, for the player to start and stop with the music. */
    val output = dev.lelonio.square.playback.AudioOutput()

    /** Whether the output is stopped: by Soloist's pause, or by a button ahead of it. */
    @Volatile
    private var stopped = true

    /**
     * Whether the output was stopped outright (faded, flushed, its track let
     * go of) rather than only held, and so has to be started again, not just
     * let go on. Before the first music, too.
     */
    private var needsStart = true

    /** A stop running on [stopper] now, which a resume waits behind. */
    private var stopping = false

    /** Counts the pauses, so a stop left over from an older one does nothing. */
    private var pauseGeneration = 0
    private val gate = Any()
    private val stopper = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()

    /**
     * Soloist let go of for another player (a download on librespot): the
     * music it still sends until its own pause, a few seconds later, is
     * dropped until the next flush or the next stream, or until its music is
     * asked for again after a file ([hush]): handed back once it has paused,
     * there may be no flush. Written to the stopped output, it waited
     * there, and the queue handed back to Soloist began with a moment of the
     * song left behind.
     */
    @Volatile
    var letGo = false

    fun letGoNow() {
        letGo = true
        pauseNow(keeping = false)
    }

    /**
     * Soloist waiting on a song played from its file: nothing it sends is
     * heard, whatever it says of flushes and resumes, until it is let again.
     */
    @Volatile
    var hushed = false
        private set

    fun hush(on: Boolean) {
        if (hushed == on) return
        if (on) {
            hushed = true
            pauseNow(keeping = false)
        } else {
            hushed = false
            // Handed back at a song played from its file, there was no flush
            // since: the next song was dropped too, and played in silence.
            letGo = false
            awaitingSound = true
            stamps.broken()
            // Shut by the fade a file came in over; see SoloistPlayer.overlap.
            if (output.isDiscarding()) output.finishTrackChange()
            if (SoloistEngine.state.value.playing) resumeNow()
        }
    }

    /**
     * Stops the sound now, ahead of Soloist's own pause, which comes a second
     * or so later: the track is stopped where it is and nothing thrown away.
     * What Soloist goes on sending until then is kept behind it, and a play
     * carries on from the very sample, however long after.
     *
     * Not [keeping], for a song let go of, the output is emptied a moment later.
     */
    fun pauseNow(keeping: Boolean = true) {
        val generation = synchronized(gate) {
            if (stopped && keeping) return
            stopped = true
            ++pauseGeneration
        }
        output.setPlaybackActive(false)
        if (keeping) return
        stopper.schedule({
            synchronized(gate) {
                if (!stopped || pauseGeneration != generation) return@schedule
                stopping = true
            }
            try {
                output.stop()
            } finally {
                synchronized(gate) {
                    stopping = false
                    needsStart = true
                }
            }
        }, FLUSH_AFTER_PAUSE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /**
     * The sound back at once: the held track let go on, or, once it was
     * stopped for good, started again (which fades it in). Only a stop already
     * under way is waited for, and that at most the fade it is in.
     */
    fun resumeNow() {
        if (hushed) return
        val start = synchronized(gate) {
            if (!stopped) return
            stopped = false
            pauseGeneration++
            needsStart || stopping
        }
        if (!start) {
            output.setPlaybackActive(true)
            return
        }
        stopper.execute {
            synchronized(gate) { if (stopped) return@execute }
            output.start()
            synchronized(gate) { needsStart = false }
        }
    }

    // ------------------------------------------------- where a song begins

    /**
     * Whether the music has a gap that its next sound ends: a flush (a skip, a
     * seek), a cork (a pause, or Soloist loading the next song) or a new
     * stream (a new context). The first music after it is where a song (or a
     * seek's new place) begins, and is told to [SoloistEngine.audioBegan].
     */
    @Volatile
    var gapOpen = true
        private set

    /**
     * Whether the gap ends only at libpulse's 'N': the song being left was
     * kept to dissolve into the next one, and the music written meanwhile is
     * still the old song's.
     */
    @Volatile
    private var awaitingNew = false

    /** How much of the old song's dissolve [awaitingNew] waits through, in ms of music. */
    private var dissolveLimitMs = 0.0

    /** [playedMs] at the first music after the gap, while [awaitingNew]. */
    private var firstAfterGap = -1.0

    private fun openGap(dissolving: Boolean) {
        gapOpen = true
        awaitingNew = dissolving
        firstAfterGap = -1.0
        dissolveLimitMs = if (dissolving) SoloistEngine.dissolveMs().toDouble() + DISSOLVE_SLACK_MS else 0.0
    }

    /** Music written after a gap, from [before] on: the song's beginning, unless a dissolve is still playing. */
    private fun soundAfterGap(before: Double) {
        if (!gapOpen) return
        if (!awaitingNew) {
            gapOpen = false
            stamps.sound(before)
            SoloistEngine.audioBegan(dissolved = false)
            return
        }
        if (firstAfterGap < 0) {
            firstAfterGap = before
            return
        }
        // Longer than any dissolve and still no 'N': nothing was kept of the
        // old song (there was none ahead), and the new one began with the
        // first of this music.
        if (before - firstAfterGap > dissolveLimitMs) {
            gapOpen = false
            awaitingNew = false
            stamps.sound(firstAfterGap)
            SoloistEngine.audioBegan(dissolved = false)
        }
    }

    fun open(fifo: File) {
        // A Soloist that was just stopped closes its end a moment after the
        // next one starts; its reader is let finish rather than kept, or the
        // new Soloist writes into a FIFO nobody reads and nothing is heard.
        reader?.let { old ->
            old.join(3000)
            if (old.isAlive) old.interrupt()
        }
        if (fifo.exists()) fifo.delete()
        android.system.Os.mkfifo(fifo.path, "600".toInt(8))
        // Its own output, not the Spotify engine's: the engine's Connect device
        // goes idle when Soloist takes playback on the same account and
        // releases its track, and a write into that track crashed the app.
        // Same class, so the same effects.
        val output = this.output
        reader = thread(name = "soloist-audio") {
            try {
                // A piece at a time. Read in gulps, the FIFO filled in gulps
                // too, a fifth of a second each, and Soloist, who takes what
                // is in it for played, was as far off in its word on the song.
                DataInputStream(BufferedInputStream(FileInputStream(fifo), 1 shl 12)).use { input ->
                    pump(input, output)
                }
            } catch (_: EOFException) {
                Log.i(TAG, "Soloist closed the stream")
            } catch (t: Throwable) {
                Log.e(TAG, "reader failed", t)
            } finally {
                output.stop()
                synchronized(gate) { needsStart = true }
                gapOpen = true
                reader = null
            }
        }
    }

    /** How long a song let go of is held before its output is emptied; see [pauseNow]. */
    private const val FLUSH_AFTER_PAUSE_MS = 350L

    /** Past the dissolve's own length, how long the old song's tail may still be heard. */
    private const val DISSOLVE_SLACK_MS = 500.0

    private var shortBuffer: ByteBuffer = ByteBuffer.allocateDirect(1 shl 15).order(ByteOrder.LITTLE_ENDIAN)

    /** Float samples as 16-bit, for the voice's path, which takes nothing else. */
    private fun toShorts(floats: ByteBuffer, length: Int): ByteBuffer {
        val count = length / 4
        if (shortBuffer.capacity() < count * 2) shortBuffer = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        val out = shortBuffer
        out.clear()
        val f = floats.duplicate().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        for (i in 0 until count) out.putShort((f.get(i) * 32767f).coerceIn(-32768f, 32767f).toInt().toShort())
        out.flip()
        return out
    }

    private fun pump(input: DataInputStream, output: dev.lelonio.square.playback.AudioOutput) {
        val head = ByteArray(12)
        var bytes = ByteArray(1 shl 16)
        var direct = ByteBuffer.allocateDirect(1 shl 16)
        var rate = 44100
        var channels = 2
        var float = false
        var audioBytes = 0L
        synchronized(gate) {
            stopped = true
            needsStart = true
        }
        openGap(false)
        while (true) {
            input.readFully(head)
            check(head[0] == 'S'.code.toByte() && head[1] == 'Q'.code.toByte() &&
                head[2] == 'P'.code.toByte() && head[3] == 'C'.code.toByte()) { "lost framing" }
            val length = ByteBuffer.wrap(head, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
            when (head[4].toInt().toChar()) {
                'H' -> {
                    val format = ByteArray(length).also { input.readFully(it) }
                    val b = ByteBuffer.wrap(format).order(ByteOrder.LITTLE_ENDIAN)
                    rate = b.int
                    channels = b.int
                    // 2 is float, Soloist's own; 1 (or a header without it) 16-bit.
                    float = length >= 12 && b.int == 2
                    Log.i(TAG, "stream: $rate Hz, $channels ch, ${if (float) "float" else "16-bit"}")
                    // Only music asked for since opens one, and it may come
                    // without a flush: a song after a download, handed back
                    // from librespot, played in silence.
                    letGo = false
                    // A new stream: a new context, with the song left behind
                    // dissolving into it only when Square said this was a skip.
                    val at = if (length >= 20) b.long / 1000.0 else System.currentTimeMillis().toDouble()
                    stamps.gap(at, playedMs())
                    openGap(float && SoloistEngine.skipFlagUp())
                }
                'A' -> {
                    // Let go of for another player: thrown away, not queued
                    // in the stopped output to be heard when it starts again.
                    if (letGo || hushed) {
                        input.skipBytes(length)
                        continue
                    }
                    if (length > bytes.size) {
                        bytes = ByteArray(length)
                        direct = ByteBuffer.allocateDirect(length)
                    }
                    input.readFully(bytes, 0, length)
                    direct.clear()
                    direct.put(bytes, 0, length)
                    direct.flip()
                    val now = playedMs()
                    synchronized(speechAt) {
                        while (speechAt.isNotEmpty() && speechAt.peekFirst().first <= now) speaking = speechAt.pollFirst().second
                    }
                    // Not an episode, all of which Soloist calls speech: a
                    // podcast has its speed to be played at, and a file the
                    // listener uploaded is a song, with the karaoke and the
                    // rest to go through (see ImportedFiles).
                    val narrated = speaking && SoloistEngine.state.value.uri?.startsWith("spotify:episode:") != true
                    val beforeTaken = output.musicMs()
                    when {
                        // The DJ's voice as it was recorded: no tempo, pitch or
                        // room on it, as on the Spotify engine.
                        narrated -> {
                            val shorts = if (float) toShorts(direct, length) else direct
                            val bytes = if (float) length / 2 else length
                            output.writeVoice(shorts, bytes, rate, channels)
                        }
                        float -> output.writeFloat(direct, length, rate, channels)
                        else -> output.write(direct, length, rate, channels)
                    }
                    // When AudioOutput's PCM gate is closed (e.g. during a
                    // short skip fade), discarded packets must never advance
                    // the playback clock or mark a replacement track as heard.
                    val accepted = narrated || output.musicMs() > beforeTaken
                    if (!accepted) stamps.broken()
                    if (accepted) {
                        if (awaitingSound) {
                            awaitingSound = false
                            sounding.value++
                        }
                        audioBytes += length
                        val perSecond = rate * channels * (if (float) 4L else 2L)
                        soundAfterGap(now)
                        // Paused, nothing holds the music back but this: read
                        // as fast as it comes, libpulse's whole ring would be
                        // here by the time Soloist pauses.
                        if (stopped) Thread.sleep(length * 1000L / perSecond)
                        if (audioBytes / (perSecond * 10) != (audioBytes - length) / (perSecond * 10)) {
                            Log.i(TAG, "${audioBytes / perSecond} s of audio played")
                        }
                    }
                }
                // Only a real pause stops the output and only a resume after
                // one starts it again: a new stream opening after a change of
                // song resumes too, and starting a running output faded it to
                // nothing in the middle of the dissolve.
                'R' -> { Log.i(TAG, "resume"); corkPlayedOn = false; resumeNow() }
                // Soloist corks the stream while it loads the next song, a
                // moment after the change of song's flush. That is no pause: the
                // song being left is still coming, to be dissolved into the new
                // one, and stopping the output for it silenced those seconds,
                // so the music stopped and then jumped into the next song.
                // Only a cork while Soloist is not playing, or not just after a
                // change of song, stops the output.
                'P' -> {
                    stamps.still(System.currentTimeMillis().toDouble(), playedMs())
                    val now = android.os.SystemClock.elapsedRealtime()
                    val changing = now - flushedAt < CHANGE_CORK_MS
                    // A pause asked for here is one, whenever it comes: told
                    // apart by Soloist's state, which comes after the cork, a
                    // pause in a dissolve's first seconds was played through.
                    val asked = now - pauseAskedAt < PAUSE_ASKED_MS
                    if (changing && !asked && SoloistEngine.state.value.playing) {
                        Log.i(TAG, "pause in a change of song, playing on")
                        corkPlayedOn = true
                        if (!gapOpen) openGap(false)
                    } else {
                        Log.i(TAG, "pause")
                        pauseNow()
                        openGap(false)
                    }
                    awaitingSound = true
                }
                'F' -> {
                    val told = ByteArray(length).also { input.readFully(it) }
                    val at = if (length >= 8) ByteBuffer.wrap(told).order(ByteOrder.LITTLE_ENDIAN).long / 1000.0
                    else System.currentTimeMillis().toDouble()
                    Log.i(TAG, "flush, ${(System.currentTimeMillis() - at).toLong()} ms ago")
                    // Whatever comes after a flush is the music asked for next.
                    if (letGo) Log.i(TAG, "music taken again after being let go of")
                    letGo = false
                    // What was ahead is gone, and the points in it with it;
                    // and nothing is ahead any more until libpulse says so.
                    synchronized(speechAt) { speechAt.clear() }
                    // Moved in the song, or to another, while paused: what the
                    // pause kept is not what plays next.
                    if (synchronized(gate) { stopped }) output.flushForSeek()
                    stamps.gap(at, playedMs())
                    aheadMs = 0
                    flushedAt = android.os.SystemClock.elapsedRealtime()
                    // libpulse keeps what was ahead to dissolve into what comes
                    // next when it has a dissolve to make and was playing.
                    openGap(float && !synchronized(gate) { stopped } && SoloistEngine.dissolveMs() > 0)
                }
                'T' -> {
                    val told = ByteArray(length).also { input.readFully(it) }
                    if (length >= 8) stamps.stamp(ByteBuffer.wrap(told).order(ByteOrder.LITTLE_ENDIAN).long / 1000.0, playedMs())
                }
                'N' -> {
                    gapOpen = false
                    awaitingNew = false
                    stamps.sound(playedMs(), surely = true)
                    SoloistEngine.audioBegan(dissolved = true)
                    newSongHeard.value++
                }
                'L' -> {
                    val told = ByteArray(length).also { input.readFully(it) }
                    if (length >= 4) {
                        aheadMs = ByteBuffer.wrap(told).order(ByteOrder.LITTLE_ENDIAN).int
                        aheadAt = android.os.SystemClock.elapsedRealtime()
                    }
                }
                else -> input.skipBytes(length)
            }
        }
    }
}

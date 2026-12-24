package dev.lelonio.square.playback

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.audiofx.EnvironmentalReverb
import java.nio.ByteBuffer

/**
 * PCM output for the native engine.
 *
 * The Rust sink calls [write] from librespot's playback thread with interleaved
 * little-endian 16-bit samples. Writes are blocking, which is deliberate: the
 * track's own buffer is the only queue in the pipeline, and blocking on it is
 * what paces the decoder. Adding a queue here would just move the underrun.
 *
 * Every method is called from native code and must keep its name and signature
 * in step with `native/src/sink.rs`.
 */
class AudioOutput {

    private var track: AudioTrack? = null
    private var configuredSampleRate = 0
    private var configuredChannels = 0
    private var configuredEncoding = AudioFormat.ENCODING_PCM_16BIT

    private var reverb: EnvironmentalReverb? = null
    private var auxAttached = false

    private var writtenFrames = 0L
    private var lastPlaybackHead = 0L
    private var playbackHeadWraps = 0L

    @Volatile
    private var bufferGeneration = 0L

    private val stretcherLock = Any()
    private var stretcherGeneration = -1L

    /**
     * Tempo and pitch, independently, done by [Stretcher] rather than by
     * AudioTrack.
     *
     * `setPlaybackParams` was the first implementation and is not used any more:
     * it runs the platform's Sonic stretcher, which is tuned for speech and
     * audibly poor on music. Bungee costs a buffer copy and some CPU per packet
     * and sounds like the same recording played differently, which is the point.
     */
    @Volatile
    private var speed = 1f

    @Volatile
    private var pitch = 1f

    private var stretcher: Stretcher? = null

    /** Logged once rather than per packet, which would be several a second. */
    private var stretchFailureReported = false

    /**
     * Which stretcher does the work; see EffectQuality.
     *
     * Read on the audio thread, set from the settings, so it is volatile like
     * the rest of the values that cross that line.
     */
    @Volatile
    private var lightEffects = false

    /** Reverb amount, 0 (off) to 1. */
    @Volatile
    private var reverbAmount = 0f

    /** Where the fade currently is, so a new ramp starts from it. */
    @Volatile
    private var currentGain = 1f

    /**
     * How far another app has asked this output to step back (a voice note, a
     * navigation prompt), on top of whatever fade is running: 1 for not at all.
     */
    @Volatile
    private var duckFactor = 1f

    /** How far a sleep timer has this output down on its way to silence: 1 for not at all. */
    @Volatile
    private var lowered = 1f

    /** Turns the output down on top of a [duck], the reverb's room with it. */
    fun lower(factor: Float) = synchronized(this) {
        lowered = factor.coerceIn(0f, 1f)
        track?.runCatching {
            setVolume(currentGain * duckFactor * lowered)
            if (auxAttached) setAuxEffectSendLevel(ReverbTuning.sendLevel(reverbAmount) * duckFactor * lowered)
        }
        Unit
    }

    /**
     * Decibels put on what is written as float (Soloist's music, normalised by
     * Soloist to Spotify's target): the listener's normalisation amount, as
     * librespot's pregain is for its own. A limiter keeps the loudest moments
     * from clipping, as librespot's does. 0 leaves the samples untouched.
     */
    @Volatile
    private var floatGain = 1f
    private var limiterGain = 1f

    fun setFloatGainDb(db: Float) {
        floatGain = Math.pow(10.0, db / 20.0).toFloat()
    }

    /** [floatGain] on [samples] floats, in place, held under full scale. */
    private fun applyFloatGain(floats: java.nio.FloatBuffer, samples: Int, channels: Int) {
        val gain = floatGain
        if (gain == 1f && limiterGain == 1f) return
        val step = channels.coerceAtLeast(1)
        var reduction = limiterGain
        var i = 0
        while (i + step <= samples) {
            var peak = 0f
            for (c in 0 until step) peak = maxOf(peak, kotlin.math.abs(floats.get(i + c) * gain))
            // At once on a peak, back over a tenth of a second or so.
            val wanted = if (peak > LIMIT) LIMIT / peak else 1f
            reduction = if (wanted < reduction) wanted else reduction + (1f - reduction) * LIMITER_RELEASE
            for (c in 0 until step) floats.put(i + c, floats.get(i + c) * gain * reduction)
            i += step
        }
        limiterGain = if (reduction > 0.9999f) 1f else reduction
    }

    /**
     * Steps back under another app's sound, or comes back from it, the way the
     * system does it for a player that leaves it to it: to a fifth, over half
     * a second, and back as gently. The reverb's room goes with the music,
     * which is why it is done here at all; see AudioFocusController.
     */
    fun duck(ducked: Boolean) {
        val target = if (ducked) DUCKED else 1f
        val generation = duckGeneration.incrementAndGet()
        if (target == duckFactor) return
        ducker.execute {
            val start = duckFactor
            val steps = (DUCK_MS / FADE_STEP_MS).toInt()
            for (step in 1..steps) {
                if (duckGeneration.get() != generation) return@execute
                // With nothing playing there is no one to be gentle with.
                val heard = !held && track?.playState == AudioTrack.PLAYSTATE_PLAYING
                val factor = if (heard) start + (target - start) * step / steps else target
                synchronized(this) {
                    duckFactor = factor
                    track?.runCatching {
                        setVolume(currentGain * factor * lowered)
                        if (auxAttached) setAuxEffectSendLevel(ReverbTuning.sendLevel(reverbAmount) * factor * lowered)
                    }
                }
                if (factor == target) return@execute
                Thread.sleep(FADE_STEP_MS)
            }
        }
    }

    private val duckGeneration = java.util.concurrent.atomic.AtomicLong(0)
    private val ducker = java.util.concurrent.Executors.newSingleThreadExecutor { work ->
        Thread(work, "duck").apply { isDaemon = true }
    }

    /**
     * Whether the sink has been told to play.
     *
     * Kept because [start] can arrive before there is an AudioTrack to start —
     * the sink is started when playback begins, and the track is built by the
     * first packet that follows. Without this the track was created silent and
     * nothing ever raised it: the dry signal stayed at zero while the reverb's
     * send, which does not go through the track's volume, carried on at full
     * level. That is the "everything is reverb and muffled until I change
     * track" this fixes — a track change ran start() again, this time with a
     * track present.
     */
    @Volatile
    private var playing = false

    /** Paused by the player while the sink stays open; see [setPlaybackActive]. */
    @Volatile
    private var held = false

    /**
     * Drops incoming PCM instead of writing it.
     *
     * Set while a track change is in flight. Fading the volume down and flushing
     * the buffer is not enough on its own: librespot's decoder keeps pushing the
     * *old* track's packets for as long as it takes the load to take effect on
     * its side, and those land in the freshly emptied buffer and play at full
     * level the moment the fade-in starts. That is the fragment of the previous
     * song heard after the silence. Discarding at the door is the only place
     * that can tell the two apart, because by the time audio is in the track's
     * buffer it is just samples.
     */
    @Volatile
    private var discarding = false

    /**
     * Runs fade-ins off the caller's thread.
     *
     * Fade-*outs* deliberately block instead: they have to finish before the
     * track is flushed.
     */
    private val fadeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "SpotFade").apply { isDaemon = true }
    }

    fun setSpeedAndPitch(speed: Float, pitch: Float) {
        // Outside this range the stretcher produces artefacts bad enough to be
        // mistaken for a bug, and AudioTrack throws outright on non-positive
        // values.
        this.speed = speed.coerceIn(MIN_RATE, MAX_RATE)
        this.pitch = pitch.coerceIn(MIN_RATE, MAX_RATE)
    }

    /**
     * Chooses between the phase vocoder and the platform's own stretcher.
     *
     * Switching throws away whichever one was running: the Bungee stretcher
     * holds a window of audio that would otherwise be resynthesised over the
     * first moments of the new path, and the platform's has to be told to stop
     * altering a stream this app is about to alter itself.
     */
    fun setLightEffects(light: Boolean) {
        if (light == lightEffects) return
        lightEffects = light
        synchronized(this) {
            synchronized(stretcherLock) { resetStretcher() }
            applyPlatformRate()
        }
    }

    fun setReverbAmount(amount: Float) {
        reverbAmount = amount.coerceIn(0f, 1f)
        synchronized(this) { applyReverb() }
    }

    /**
     * Attaches, tunes or detaches the reverb.
     *
     * [EnvironmentalReverb] rather than PresetReverb: the preset version only
     * exposes a handful of named rooms, so a slider over it would quantise into
     * four steps and pretend to be continuous. This one takes the room's decay
     * and level directly, which is what makes a real amount control possible.
     *
     * Wired as an **auxiliary** effect, not an insert one. That distinction is
     * why the first attempt was silent: an effect built on the track's own
     * session is created, enabled and reports no error, but nothing is routed
     * into it. A reverb needs a send — the track has to be pointed at the effect
     * with `attachAuxEffect` and given a send level above zero. Auxiliary
     * effects live on the global output mix, hence session 0.
     *
     * That last part is also why [suspendReverb] exists. An effect on the output
     * mix processes the *mix*, not this track: left running while playback is
     * paused it keeps ringing out its tail, and any other sound the phone makes
     * — a notification, another app — arrives into a room it was never meant to
     * be in. So the effect is only alive while this player is actually playing.
     */
    /**
     * Whether the room is inside this track's session rather than on the mix.
     *
     * A session effect needs no send level and no attachment: it is part of the
     * track. See [applyReverb] for why that is worth preferring.
     */
    private var reverbOnSession = false

    private fun applyReverb() {
        val output = track
        val amount = reverbAmount

        // Only while this output is the one making sound. The room lives on the
        // phone's output mix and is shared by every handle to it (Soloist's
        // output and the Spotify engine's open the same one): built here for a
        // new track, a slider moved or a duck while paused, it stayed enabled
        // after the music stopped and every other app played into it.
        if (output == null || amount <= 0f || !playing || held || voice) {
            suspendReverb()
            return
        }

        val fresh = reverb == null
        // On the output mix, always. It used to go inside this track's own
        // session where the device allowed it, so that the system's own
        // ducking took the room down with the music. But on a session the
        // platform builds the *insert* Environmental Reverb, which takes over
        // the track's volume (EFFECT_FLAG_VOLUME_CTRL) and on some phones
        // never applies it: with the reverb on, the music played at full
        // volume whatever the volume keys said, muted included (OnePlus,
        // Android 17). The ducking that the session was for is now the app's
        // own (AudioFocusController asks to be told rather than ducked), and
        // [duck] takes the room down with it.
        val effect = reverb ?: run {
            runCatching {
                // Priority 0: no reason to outbid anything else on the mix.
                reverbOnSession = false
                EnvironmentalReverb(0, 0)
            }.onFailure {
                android.util.Log.w(TAG, "reverb unavailable: ${it.message}")
            }.getOrNull()
        } ?: return

        reverb = effect
        runCatching {
            // The room itself is described in one place, since the players that
            // are not this one put a listener in the same one; see ReverbTuning.
            ReverbTuning.tune(effect, amount)
            effect.enabled = true

            // A session effect is already in the path; only an auxiliary one
            // has to be sent to.
            if (!reverbOnSession) {
                if (!auxAttached) auxAttached = output.attachAuxEffect(effect.id) == AudioTrack.SUCCESS
                output.setAuxEffectSendLevel(ReverbTuning.sendLevel(amount) * duckFactor * lowered)
            }
            if (fresh) android.util.Log.i(TAG, "reverb on at $amount, id ${effect.id}")
        }.onFailure { android.util.Log.w(TAG, "reverb not applied: ${it.message}") }
    }

    /** Called by the sink when playback begins. */
    @Suppress("unused")
    fun start() {
        // A gate left closed by a load that never got its fade-in — a track
        // loaded paused, say — would otherwise silence the next play outright.
        synchronized(this) {
            val generation = fadeGeneration.incrementAndGet()
            discarding = false
            playing = true
            held = false
            val output = track?.takeIf { it.state == AudioTrack.STATE_INITIALIZED } ?: return
            runCatching {
                output.setVolume(0f)
                currentGain = 0f
                output.play()
            }
            applyReverb()
            fadeExecutor.execute { ramp(output, 1f, riseMs(), generation) }
            goOn(output)
        }
    }

    /**
     * Called by the sink when playback stops; fades out, then drops anything
     * still buffered.
     *
     * The fade is run here, on the caller's thread, and finishes before the
     * track is flushed — the whole point is that the last samples are quiet
     * before they are thrown away. It is the librespot playback thread, and
     * holding it for the length of a fade is exactly the delay being asked for.
     */
    @Suppress("unused")
    fun stop() {
        val (output, generation) = synchronized(this) {
            playing = false
            if (voice) {
                voice = false
                dev.lelonio.square.backend.spotify.SpotifyDj.setSpeaking(false)
            }
            track to fadeGeneration.incrementAndGet()
        }
        if (output != null && !held && output.playState == AudioTrack.PLAYSTATE_PLAYING) {
            ramp(output, 0f, FADE_OUT_MS, generation)
        }
        synchronized(this) {
            if (generation != fadeGeneration.get() || output !== track) return
            discarding = false
            if (output != null) flushBuffered(output, resume = false)
            suspendReverb()
        }
    }

    /**
     * Called by the sink instead of [stop] when the engine pauses: the track
     * stopped where it is and nothing thrown away, so that the play goes on
     * from the very sample. Emptied at every pause, the half second it holds
     * was lost, and the song came back that much further on.
     */
    @Suppress("unused")
    fun hold() {
        synchronized(this) {
            playing = false
            stoppedHeld = true
            track?.runCatching { if (playState == AudioTrack.PLAYSTATE_PLAYING) pause() }
            suspendReverb()
        }
    }

    /**
     * Takes the reverb off the output mix until playback resumes.
     *
     * Not merely muted: the effect is disabled, because an enabled reverb on the
     * mix processes whatever the phone plays next. Muting the send alone left
     * the tail of the last few seconds ringing on after the pause, and every
     * system sound afterwards arriving through it.
     */
    /**
     * Called by the player on pause and on resume.
     *
     * The sink's own [start]/[stop] are not enough: librespot keeps the sink
     * open across a pause, so nothing here would run and the reverb would sit on
     * the output mix ringing out and colouring every other sound the phone
     * makes. This is the pause the *player* knows about.
     */
    fun setPlaybackActive(active: Boolean) {
        synchronized(this) {
            val resumed = active && held
            if (!active && !held) whole = track != null
            held = !active
            val output = track?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }
            if (resumed) {
                val generation = fadeGeneration.incrementAndGet()
                if (output != null && !discarding) {
                    fadeExecutor.execute { ramp(output, 1f, riseMs(), generation) }
                }
            }
            output?.runCatching {
                if (active && playState != AudioTrack.PLAYSTATE_PLAYING) play()
                if (!active && playState == AudioTrack.PLAYSTATE_PLAYING) pause()
            }
            if (active) applyReverb() else suspendReverb()
            if (resumed && output != null) goOn(output)
        }
    }

    private fun suspendReverb() {
        // Only an auxiliary effect has a send to close; a session one goes with
        // the track it lives in.
        if (auxAttached) {
            track?.runCatching {
                setAuxEffectSendLevel(0f)
                attachAuxEffect(0)
            }
            auxAttached = false
        }
        reverbOnSession = false
        dropReverb()
    }

    /**
     * Throws away the reverb, and with it whatever is still ringing inside it.
     *
     * Released, not just disabled. Disabling stops the effect processing but
     * leaves it on the output mix, and the tail already inside it went on
     * ringing out over whatever came next. Releasing it takes it off the mix
     * entirely; the next play builds a fresh one, which starts silent by
     * definition.
     */
    private fun dropReverb() {
        reverb?.let { android.util.Log.i(TAG, "reverb off, id ${it.id}") }
        reverb?.runCatching {
            enabled = false
            release()
        }
        reverb = null
    }

    /**
     * Fades out, then runs [action] — used when the player is about to load a
     * different track.
     *
     * librespot does not stop the sink on every transition, so [stop] alone
     * would leave skips as hard cuts. Off the caller's thread because this is
     * called from the main looper.
     */
    fun fadeOutThen(action: () -> Unit) {
        fadeOutThen(SKIP_FADE_OUT_MS, action)
    }

    /**
     * The music that starts here next comes up over [durationMs], under the end
     * of what another output is playing: a crossfade's other half. Started as
     * ever, in a quarter of a second, the new song stood at full level over the
     * old one for as long as that took to go.
     */
    fun riseOver(durationMs: Long) {
        riseAskedAt = android.os.SystemClock.elapsedRealtime()
        riseAsked = durationMs
        riseUntil = 0
    }

    @Volatile private var riseAsked = 0L
    @Volatile private var riseAskedAt = 0L
    @Volatile private var riseUntil = 0L

    /** How long the music takes to come up now: what is left of the rise asked for, or a start's own moment. */
    private fun riseMs(): Long {
        val now = android.os.SystemClock.elapsedRealtime()
        if (riseAsked > 0) {
            if (now - riseAskedAt < RISE_WAIT_MS) riseUntil = now + riseAsked
            riseAsked = 0
        }
        return (riseUntil - now).coerceAtLeast(FADE_IN_MS)
    }

    fun fadeOutThen(durationMs: Long, action: () -> Unit) {
        riseAsked = 0
        riseUntil = 0
        val output = synchronized(this) {
            track?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }
        }
        if (output == null) {
            action()
            return
        }
        val generation = fadeGeneration.incrementAndGet()
        fadeExecutor.execute {
            ramp(output, 0f, durationMs, generation)
            // Order matters: the gate closes before the buffer is emptied, so
            // nothing can slip back in between the two.
            synchronized(this) {
                if (generation == fadeGeneration.get() && output === track) {
                    discarding = true
                    flushBuffered(output, resume = !held)
                    suspendReverb()
                }
            }
            action()
        }
    }

    /** Brings the level back up after a load. */
    fun fadeIn() {
        val output = synchronized(this) {
            track?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }
        } ?: return
        val generation = fadeGeneration.incrementAndGet()
        fadeExecutor.execute {
            // Whatever arrived while the gate was closing is still old audio.
            synchronized(this) {
                if (generation != fadeGeneration.get() || output !== track) return@execute
                flushBuffered(output, resume = !held)
                suspendReverb()
                discarding = false
            }
            ramp(output, 1f, riseMs(), generation)
        }
    }

    /**
     * Which fade is the current one.
     *
     * Fades run one at a time on a single thread, and a fade-in takes a quarter
     * of a second: a skip during one used to wait for it to finish before its
     * own fade could even start, which is a quarter of a second between the tap
     * and the engine hearing about it. A ramp now stops as soon as a later one
     * is asked for, and the later one begins immediately.
     */
    private val fadeGeneration = java.util.concurrent.atomic.AtomicLong(0)

    /** Reopens the PCM gate when the player confirms the replacement track. */
    fun finishTrackChange() {
        synchronized(this) {
            val generation = fadeGeneration.incrementAndGet()
            discarding = false
            val output = track ?: return
            fadeExecutor.execute { ramp(output, 1f, riseMs(), generation) }
        }
    }

    fun isDiscarding(): Boolean = discarding

    fun flushForSeek() {
        synchronized(this) {
            track?.let {
                flushBuffered(it, resume = !held && (playing || it.playState == AudioTrack.PLAYSTATE_PLAYING))
            }
        }
    }

    // ------------------------------------------------------ what is heard

    /** What of the music given here has been heard; see HeardClock. */
    private val clock = dev.lelonio.square.playback.core.HeardClock()
    private var speaker = dev.lelonio.square.playback.core.Speaker(44_100)

    /** Music given to this output, ever, in ms: a clock the music heard follows. */
    fun musicMs(): Double = clock.taken()

    /** How much of it has come out of the speaker, or of the headphones. */
    fun heardMs(): Double = clock.heard(heardFrames())

    /** Music given and not heard yet. */
    fun bufferedMediaLatencyMs(): Long = (musicMs() - heardMs()).toLong().coerceAtLeast(0)

    /**
     * The next music is [uri]'s, from [positionMs] in it: said by the engine
     * when it begins, runs into a song or [seeked] in the one playing. What
     * was still to be heard is not, after a seek, nor is what a pause kept of
     * another place.
     */
    @Suppress("unused")
    fun place(uri: String, positionMs: Double, seeked: Boolean) {
        synchronized(this) {
            val output = track
            if (output != null && (seeked || kept.isNotEmpty() || stoppedHeld)) flushBuffered(output, resume = !held)
        }
        clock.at(uri, positionMs)
    }

    /** Where in [uri] the music heard is, by what was said since [since]; see HeardClock.placeIn. */
    fun placeIn(uri: String, since: Long = 0): Long? = clock.placeIn(uri, heardFrames(), since)

    fun lastPlace(): Long = clock.lastPlace()

    private fun missed(sizeInBytes: Int, sampleRate: Int, channels: Int, sampleBytes: Int) =
        clock.missed(sizeInBytes * 1_000.0 / (sampleRate.toLong() * channels * sampleBytes).coerceAtLeast(1))

    private fun heardFrames(): Long = synchronized(this) {
        val output = track ?: return@synchronized 0L
        val now = android.os.SystemClock.elapsedRealtime()
        val head = output.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        if (lastPlaybackHead - head > 0x80000000L) playbackHeadWraps++
        lastPlaybackHead = head
        val off = (playbackHeadWraps shl 32) + head
        val playing = !held && output.playState == AudioTrack.PLAYSTATE_PLAYING
        // What the phone says of a track just started is of before it stopped.
        if (playing && !wasPlaying) delayMeasuredAt = now
        wasPlaying = playing
        if (playing) measureDelay(output, off, now)
        speaker.heard(off, deviceDelayMs, playing)
    }

    private val stamp = android.media.AudioTimestamp()
    private var delayMeasuredAt = 0L
    private var delaySaid = 0L
    private var wasPlaying = false
    private var dryTimes = 0

    /**
     * How long after a frame leaves the track it is heard, as the phone's
     * audio says it: the mixer, and wireless headphones most of all. Looked at
     * every so often and followed slowly, each look being a little off;
     * nothing where the phone does not say, as before.
     */
    private fun measureDelay(output: AudioTrack, off: Long, now: Long) {
        val every = if (deviceDelayMs == 0L) DELAY_FIRST_MS else DELAY_EVERY_MS
        if (now - delayMeasuredAt < every || configuredSampleRate <= 0) return
        delayMeasuredAt = now
        // Heard as a crackle or a hole, and told of by nothing else.
        val dry = output.underrunCount
        if (dry > dryTimes) android.util.Log.w(TAG, "the track ran dry ${dry - dryTimes} times, $writtenFrames frames in")
        dryTimes = dry
        // Waiting for music, it has nothing on its way to go by.
        if (off >= writtenFrames) return
        if (!runCatching { output.getTimestamp(stamp) }.getOrDefault(false) || stamp.framePosition <= 0) return
        val since = (System.nanoTime() - stamp.nanoTime) / 1_000_000L
        if (since !in 0..DELAY_STALE_MS) return
        val delay = (off - stamp.framePosition) * 1000 / configuredSampleRate - since
        if (delay !in 0..DELAY_MAX_MS) return
        val known = deviceDelayMs
        deviceDelayMs = if (known == 0L || kotlin.math.abs(delay - known) > 80) delay else known + (delay - known) / 4
        if (kotlin.math.abs(deviceDelayMs - delaySaid) > 40) {
            delaySaid = deviceDelayMs
            android.util.Log.i(TAG, "heard $deviceDelayMs ms after leaving the track")
        }
    }

    /** What the effects have taken and not given back yet, in ms of music. */
    private fun behindMs(): Double {
        val rate = configuredSampleRate.takeIf { it > 0 } ?: return 0.0
        val stretched = if (stretching) stretcher?.latencyFrames() ?: 0.0 else 0.0
        return ((stems?.latencyFrames() ?: 0L) + stretched) * 1000.0 / rate
    }

    /** Whether the last piece went through the stretcher. */
    @Volatile
    private var stretching = false

    /** Sound a pause came in the middle of, or that came during it, up to [upTo] in the music. */
    private class Kept(val sound: ByteBuffer, val upTo: Double)

    private val kept = ArrayDeque<Kept>()
    private var keptBytes = 0

    /** Stopped by [hold], and nothing written since: what the track holds is to be gone on with. */
    private var stoppedHeld = false

    /**
     * Whether a play now goes on from the very sample the last pause stopped
     * at: false once anything of what was still to be heard has been dropped.
     */
    @Volatile
    var whole = false
        private set

    /** One piece at a time to the track, whoever writes it. */
    private val writing = Any()
    private val keeper = java.util.concurrent.Executors.newSingleThreadExecutor { work ->
        Thread(work, "kept-audio").apply { isDaemon = true }
    }

    /**
     * Playing again: what the pause kept follows what the track holds, without
     * waiting for the engine's next piece, a second or more away.
     */
    private fun goOn(output: AudioTrack) {
        if (kept.isEmpty()) return
        val generation = bufferGeneration
        val bytesPerFrame = configuredChannels * bytesPerSample(configuredEncoding)
        keeper.execute { synchronized(writing) { writeKept(output, bytesPerFrame, generation) } }
    }

    /** What a pause kept, to the track; false when it did not all go. */
    private fun writeKept(output: AudioTrack, bytesPerFrame: Int, generation: Long): Boolean {
        while (true) {
            val next = synchronized(this) {
                if (generation != bufferGeneration || held) return false
                kept.firstOrNull()
            } ?: return true
            if (!writeOut(output, next.sound, next.upTo, bytesPerFrame, generation)) return false
            synchronized(this) {
                if (generation != bufferGeneration) return false
                kept.removeFirst()
                keptBytes -= next.sound.limit()
            }
        }
    }

    private fun keep(sound: ByteBuffer, upTo: Double, bytesPerFrame: Int) {
        if (!sound.hasRemaining()) return
        // More than an engine makes before its own pause: it is not pausing.
        if (keptBytes + sound.remaining() > KEPT_MAX_S * configuredSampleRate * bytesPerFrame) {
            whole = false
            return
        }
        val copy = ByteBuffer.allocateDirect(sound.remaining()).order(sound.order())
        copy.put(sound)
        copy.flip()
        kept.addLast(Kept(copy, upTo))
        keptBytes += copy.limit()
    }

    // The next writer resets the stretcher before processing this generation.
    private fun resetBufferedPosition() {
        clock.emptied()
        speaker.emptied()
        kept.clear()
        keptBytes = 0
        stoppedHeld = false
        whole = false
        bufferGeneration++
        writtenFrames = 0L
        lastPlaybackHead = 0L
        playbackHeadWraps = 0L
    }

    private fun flushBuffered(output: AudioTrack, resume: Boolean) {
        // What the separator holds is ahead of the track: gone with it.
        stems?.reset()
        runCatching {
            if (output.playState == AudioTrack.PLAYSTATE_PLAYING) output.pause()
            output.flush()
            resetBufferedPosition()
            if (resume) output.play()
        }
    }

    /**
     * Walks the track's volume to [target].
     *
     * A volume ramp rather than a gain applied to the samples: it costs nothing
     * per frame, and it reaches the audio already queued in the track's buffer —
     * scaling the PCM on the way in would leave whatever is already buffered
     * playing at full level after the fade had supposedly finished.
     */
    private fun ramp(
        output: AudioTrack,
        target: Float,
        durationMs: Long,
        generation: Long,
    ) {
        val steps = (durationMs / FADE_STEP_MS).toInt().coerceAtLeast(1)
        val start = currentGain
        // A crossfade's halves on a quarter of a sine: at a constant power
        // together, where straight lines sink in the middle. A short fade is
        // only there to spare the ear a click.
        val curved = durationMs > CURVED_FROM_MS
        for (step in 1..steps) {
            if (fadeGeneration.get() != generation) return
            val along = step.toFloat() / steps
            val gone = when {
                !curved -> along
                target > start -> kotlin.math.sin(along * Math.PI / 2).toFloat()
                else -> 1f - kotlin.math.cos(along * Math.PI / 2).toFloat()
            }
            val gain = start + (target - start) * gone
            currentGain = gain
            if (runCatching { output.setVolume(gain * duckFactor * lowered) }.isFailure) return
            try {
                Thread.sleep(durationMs * step / steps - durationMs * (step - 1) / steps)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
        if (fadeGeneration.get() == generation) currentGain = target
    }

    /**
     * Writes one packet of PCM.
     *
     * @param data direct buffer owned by the caller, valid only for this call
     * @param sizeInBytes bytes to consume from [data]
     */
    @Suppress("unused")
    fun write(data: ByteBuffer, sizeInBytes: Int, sampleRate: Int, channels: Int) {
        // Returning rather than blocking: the sink is being told this audio is
        // unwanted, and holding the decoder here would only delay the load that
        // closed the gate in the first place.
        if (discarding) return missed(sizeInBytes, sampleRate, channels, 2)
        if (!floatIn) {
            AudioLevel.ofShorts(data.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer(), sizeInBytes / 2)
        }
        // 16-bit through the effects: not what a DAC opened bit-perfect is for.
        HiFi.release()

        val (output, generation) = synchronized(this) {
            val output = ensureTrack(sampleRate, channels) ?: return
            clock.took(sizeInBytes * 1_000.0 / (sampleRate.toLong() * channels * 2).coerceAtLeast(1))
            output to bufferGeneration
        }
        if (voice) leaveVoice()

        // Before anything else touches the audio: the vocals are found in the
        // two channels as recorded, and a stretcher that has resynthesised them
        // no longer has the same two. The karaoke, or turned round, the a
        // cappella, by the separation model (see Stems), the music then coming
        // out about two seconds late.
        val vocal = AudioEffects.vocalAmount()
        val separator = separatorFor(vocal, channels)
        if (separator != null) {
            val frames = sizeInBytes / 4
            if (stemsIn.size < frames * 2) stemsIn = ShortArray(frames * 2)
            data.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(stemsIn, 0, frames * 2)
            separator.push(stemsIn, frames)
            // As much out as came in, and more only to come back down to the
            // separator's target lag: written all at once, a block ready would
            // hold this thread at the track for two seconds, the separator
            // meanwhile left without the music it needs for the next one; let
            // the lag shrink, and the next block late a moment leaves the track
            // with nothing.
            val over = separator.latencyFrames() - separator.targetLatencyFrames
            // Turned off, the music held runs out twice as fast as it comes,
            // until the separator is empty and let go.
            val atMost = if (vocal == 0f) frames * 2 else frames + over.coerceIn(0L, frames.toLong()).toInt()
            drainSeparator(separator, vocal, output, sampleRate, channels, generation, atMost)
            return
        }
        // Until the model is here the music goes on as it is: the player shows
        // that it is on its way (see VocalsNotice).
        afterVocals(output, data, sizeInBytes, sampleRate, channels, generation)
    }

    /**
     * The separator for this output while the karaoke or the a cappella is on
     * and the model is here; also while it still holds music after they are
     * turned off, which goes out as it came in before anything newer.
     */
    private fun separatorFor(vocal: Float, channels: Int): dev.lelonio.square.playback.stems.StemSeparator? {
        val held = stems
        if (vocal == 0f || channels != 2) {
            if (held != null && held.latencyFrames() > 0) return held
            if (held != null) {
                held.close()
                stems = null
            }
            return null
        }
        // Another model chosen in the meantime: this one's let go, the new
        // one's taken up when it is ready.
        if (held != null && held.model !== dev.lelonio.square.playback.stems.Stems.current()) {
            held.close()
            stems = null
        } else if (held != null) {
            return held
        }
        dev.lelonio.square.playback.stems.Stems.want()
        return dev.lelonio.square.playback.stems.Stems.separator()?.also {
            stems = it
            android.util.Log.i(TAG, "vocals by the separation model from here")
        }
    }

    private fun drainSeparator(
        separator: dev.lelonio.square.playback.stems.StemSeparator,
        vocal: Float,
        output: AudioTrack,
        sampleRate: Int,
        channels: Int,
        generation: Long,
        atMost: Int,
    ) {
        var left = atMost
        while (left > 0) {
            val chunk = minOf(STEMS_CHUNK, left)
            val frames = if (vocal == 0f) {
                separator.drainDry(stemsOut, chunk)
            } else {
                separator.pull(stemsOut, chunk, vocal)
            }
            if (frames <= 0) return
            left -= frames
            if (stemsBytes.capacity() < frames * 4) {
                stemsBytes = java.nio.ByteBuffer.allocateDirect(frames * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            }
            stemsBytes.clear()
            stemsBytes.asShortBuffer().put(stemsOut, 0, frames * 2)
            stemsBytes.limit(frames * 4)
            afterVocals(output, stemsBytes, frames * 4, sampleRate, channels, generation)
        }
    }

    @Volatile private var stems: dev.lelonio.square.playback.stems.StemSeparator? = null
    private var stemsIn = ShortArray(0)
    private val stemsOut = ShortArray(STEMS_CHUNK * 2)
    private var stemsBytes: java.nio.ByteBuffer = java.nio.ByteBuffer.allocateDirect(STEMS_CHUNK * 4)
        .order(java.nio.ByteOrder.LITTLE_ENDIAN)

    /** Everything after the vocals: the 8D, then the tempo, the curve, the track. */
    private fun afterVocals(
        output: AudioTrack,
        data: ByteBuffer,
        sizeInBytes: Int,
        sampleRate: Int,
        channels: Int,
        generation: Long,
    ) {
        val currentSpeed = speed
        val currentPitch = pitch
        eightD.apply(data, sizeInBytes, channels, sampleRate, AudioEffects.eightD.value)

        // The platform does it below this app when the light path is chosen, so
        // the packets go out untouched and the rate is set on the track itself.
        stretching = false
        if (lightEffects) {
            synchronized(this) { applyPlatformRate() }
            equalizer.apply(data, sizeInBytes, channels, sampleRate)
            writeAll(output, data, sizeInBytes, generation)
            return
        }

        // Only pay for the stretcher when it would actually change something.
        // At 1.0/1.0 Bungee is not a no-op — it still analyses and resynthesises
        // every grain — so bypassing it keeps normal playback exactly as it was.
        val stretched = if (currentSpeed != 1f || currentPitch != 1f) {
            synchronized(stretcherLock) {
                if (generation != bufferGeneration) return
                if (stretcherGeneration != generation) {
                    resetStretcher()
                    stretcherGeneration = generation
                }
                stretcher(sampleRate, channels)
                    ?.process(data.duplicate(), sizeInBytes, currentSpeed, currentPitch)
            }
        } else {
            null
        }

        if (stretched != null) {
            stretching = true
            val size = stretched.remaining()
            // After the stretch, as in the other players' chain; see
            // EqualizerAudioProcessor. Its own view of the buffer, so the
            // equaliser's reads leave the position the write starts from.
            equalizer.apply(stretched.duplicate(), size, channels, sampleRate)
            writeAll(output, stretched, size, generation)
            return
        }

        equalizer.apply(data, sizeInBytes, channels, sampleRate)
        writeAll(output, data, sizeInBytes, generation)
    }

    /** Nothing the listener set changes the sound: no curve, no karaoke, no stretch, no room. */
    private fun effectsNeutral(): Boolean =
        AudioEffects.vocalAmount() == 0f && AudioEffects.eightD.value == 0f && speed == 1f && pitch == 1f &&
            !equalizer.isActive && reverbAmount == 0f &&
            // Not while the separator still holds music after the karaoke or
            // the a cappella is turned off: only [write] plays it out and lets
            // the separator go. Lossless straight away, Soloist's music skipped
            // the seconds held, and the separator, never let go, went on
            // counting them in the delay, so the lyrics ran that far behind
            // the song from then on (#339).
            stems == null

    /**
     * Interleaved little-endian 32-bit float, as Soloist decodes lossless
     * FLAC (up to 24-bit).
     *
     * With every effect neutral it goes out as it is: a float track, or, with
     * a USB DAC that takes it, the format the DAC is opened in bit-perfect
     * ([HiFi]), so Android neither mixes nor resamples it. With any effect on,
     * the sound is reworked anyway and goes through the same 16-bit chain as
     * everything else.
     */
    /** Set while [writeFloat] hands its samples on to [write], so they are counted once. */
    @Volatile
    private var floatIn = false

    fun writeFloat(data: ByteBuffer, sizeInBytes: Int, sampleRate: Int, channels: Int) {
        if (discarding) return missed(sizeInBytes, sampleRate, channels, 4)
        val samples = sizeInBytes / 4
        // A view of its own: the caller's buffer keeps the byte order it had.
        val floats = data.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        applyFloatGain(floats, samples, channels)
        AudioLevel.ofFloats(floats, samples)

        val neutral = effectsNeutral()
        if (neutral != wasNeutral) {
            wasNeutral = neutral
            android.util.Log.i(
                TAG,
                if (neutral) "lossless path: as decoded" else "lossless path off: equaliser ${equalizer.isActive}, " +
                    "karaoke ${AudioEffects.karaoke.value}, speed $speed, pitch $pitch, reverb $reverbAmount",
            )
        }
        if (!neutral) {
            HiFi.release()
            val out = scratch(samples * 2)
            for (i in 0 until samples) {
                out.putShort((floats.get(i) * 32767f).coerceIn(-32768f, 32767f).toInt().toShort())
            }
            out.flip()
            floatIn = true
            try {
                write(out, samples * 2, sampleRate, channels)
            } finally {
                floatIn = false
            }
            return
        }

        stretching = false
        val encoding = HiFi.encodingFor(sampleRate, channels)
        val (output, generation) = synchronized(this) {
            val output = ensureTrack(sampleRate, channels, encoding) ?: return
            clock.took(sizeInBytes * 1_000.0 / (sampleRate.toLong() * channels * 4).coerceAtLeast(1))
            output to bufferGeneration
        }
        if (voice) leaveVoice()
        when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> writeAll(output, data, sizeInBytes, generation)
            AudioFormat.ENCODING_PCM_32BIT -> {
                val out = scratch(samples * 4)
                for (i in 0 until samples) {
                    out.putInt((floats.get(i).toDouble() * 2147483647.0).coerceIn(-2147483648.0, 2147483647.0).toInt())
                }
                out.flip()
                writeAll(output, out, samples * 4, generation)
            }
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                val out = scratch(samples * 3)
                for (i in 0 until samples) {
                    val v = (floats.get(i) * 8388607f).coerceIn(-8388608f, 8388607f).toInt()
                    out.put(v.toByte()).put((v shr 8).toByte()).put((v shr 16).toByte())
                }
                out.flip()
                writeAll(output, out, samples * 3, generation)
            }
            else -> {
                val out = scratch(samples * 2)
                for (i in 0 until samples) {
                    out.putShort((floats.get(i) * 32767f).coerceIn(-32768f, 32767f).toInt().toShort())
                }
                out.flip()
                writeAll(output, out, samples * 2, generation)
            }
        }
    }

    private var wasNeutral: Boolean? = null

    private var scratchBuffer: ByteBuffer? = null

    private fun scratch(bytes: Int): ByteBuffer {
        val current = scratchBuffer
        val buffer = if (current != null && current.capacity() >= bytes) current else {
            ByteBuffer.allocateDirect(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { scratchBuffer = it }
        }
        buffer.clear()
        return buffer
    }

    /**
     * Puts the current speed and pitch on the AudioTrack itself.
     *
     * Only for the light path, and set rather than left alone even at 1.0: a
     * track keeps whatever rate it was given, so returning to normal speed has
     * to say so. Failures are ignored on purpose, since a device that refuses a
     * rate should still play the music.
     */
    private fun applyPlatformRate() {
        val output = track?.takeIf { it.state == AudioTrack.STATE_INITIALIZED } ?: return
        val wantedSpeed = if (lightEffects) speed else 1f
        val wantedPitch = if (lightEffects) pitch else 1f
        if (wantedSpeed == platformSpeed && wantedPitch == platformPitch) return
        runCatching {
            output.playbackParams = output.playbackParams
                .setSpeed(wantedSpeed)
                .setPitch(wantedPitch)
            platformSpeed = wantedSpeed
            platformPitch = wantedPitch
        }.onFailure { android.util.Log.w(TAG, "the platform refused $wantedSpeed x: ${it.message}") }
    }

    /**
     * Writes one packet of Spotify's DJ talking: as it is, past every effect.
     *
     * Speed, pitch, karaoke and the room are the listener's choices about the
     * music, and the DJ is not the music: slowed and reverbed it was a voice
     * nobody chose to hear that way, and the karaoke took its words out. The
     * effects come back with the next packet of music. See `speaking` in the
     * vendored player for how the engine tells the two apart.
     */
    @Suppress("unused")
    fun writeVoice(data: ByteBuffer, sizeInBytes: Int, sampleRate: Int, channels: Int) {
        if (discarding) return
        val (output, generation) = synchronized(this) {
            val output = ensureTrack(sampleRate, channels) ?: return
            output to bufferGeneration
        }
        if (!voice) enterVoice(output)
        dev.lelonio.square.backend.spotify.SpotifyDj.hear(data, sizeInBytes)
        stretching = false
        clock.took(sizeInBytes * 1_000.0 / (sampleRate.toLong() * channels * 2).coerceAtLeast(1))
        // The one thing the voice does go through: the curve is about the
        // headphones, not the music, and a voice on them needs it as much.
        equalizer.apply(data, sizeInBytes, channels, sampleRate)
        writeAll(output, data, sizeInBytes, generation)
    }

    /** Whether the packets being written are the DJ's voice; see [writeVoice]. */
    @Volatile
    private var voice = false

    private fun enterVoice(output: AudioTrack) {
        voice = true
        synchronized(this) {
            // What the stretcher holds is music, and would be heard after the
            // line; the room would ring with the voice.
            synchronized(stretcherLock) { resetStretcher() }
            suspendReverb()
            if (platformSpeed != 1f || platformPitch != 1f) {
                runCatching {
                    output.playbackParams = output.playbackParams.setSpeed(1f).setPitch(1f)
                    platformSpeed = 1f
                    platformPitch = 1f
                }
            }
        }
        dev.lelonio.square.backend.spotify.SpotifyDj.setSpeaking(true)
    }

    private fun leaveVoice() {
        voice = false
        synchronized(this) {
            if (reverbAmount > 0f) applyReverb()
            if (lightEffects) applyPlatformRate()
        }
        dev.lelonio.square.backend.spotify.SpotifyDj.setSpeaking(false)
    }

    private val eightD = EightD()

    /** The listener's curve for whatever is plugged in; see [Equalizer]. */
    private val equalizer = EqualizerFilter()

    /** What the track was last told, so it is not told again every packet. */
    private var platformSpeed = 1f
    private var platformPitch = 1f

    /**
     * [sizeInBytes] of [buffer] to the track, after what a pause kept.
     *
     * Paused, a track takes what it has room for and no more: the rest is kept
     * for the play. It was thrown away, and with the track's own buffer
     * emptied too the song came back a second or so further on than where it
     * had stopped.
     */
    private fun writeAll(output: AudioTrack, buffer: ByteBuffer, sizeInBytes: Int, generation: Long) {
        val piece = buffer.duplicate().order(buffer.order())
        piece.limit((piece.position() + sizeInBytes).coerceAtMost(piece.capacity()))
        val bytesPerFrame: Int
        val upTo: Double
        synchronized(this) {
            if (output !== track || generation != bufferGeneration || discarding) return
            bytesPerFrame = configuredChannels * bytesPerSample(configuredEncoding)
            upTo = clock.taken() - behindMs()
            stoppedHeld = false
        }
        synchronized(writing) {
            val went = writeKept(output, bytesPerFrame, generation) && writeOut(output, piece, upTo, bytesPerFrame, generation)
            if (went) return
            synchronized(this) { if (generation == bufferGeneration && held) keep(piece, upTo, bytesPerFrame) }
        }
    }

    /** [sound] to the track; false when it did not all go. */
    private fun writeOut(output: AudioTrack, sound: ByteBuffer, upTo: Double, bytesPerFrame: Int, generation: Long): Boolean {
        while (sound.hasRemaining()) {
            if (generation != bufferGeneration || discarding) return false
            val result = runCatching { output.write(sound, sound.remaining(), AudioTrack.WRITE_BLOCKING) }.getOrDefault(-1)
            if (result < 0 || (result == 0 && held)) return false
            // Paused and played again in between: it takes the rest in a moment.
            if (result == 0) {
                if (output.playState != AudioTrack.PLAYSTATE_PLAYING) return false
                Thread.sleep(2)
                continue
            }
            synchronized(this) {
                if (generation != bufferGeneration) return false
                writtenFrames += result / bytesPerFrame
                val left = sound.remaining() / bytesPerFrame * 1000.0 / configuredSampleRate.coerceAtLeast(1)
                clock.wrote(writtenFrames, upTo - left * if (lightEffects) 1f else speed)
            }
        }
        return true
    }

    private fun resetStretcher() {
        stretcher?.release()
        stretcher = null
    }

    private fun bytesPerSample(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        else -> 2
    }

    /**
     * The stretcher for the current stream format, built on first use.
     *
     * Tied to the format because the native side is constructed with a sample
     * rate and channel count and keeps streaming state across calls; a format
     * change has to start a new one rather than reuse the old.
     */
    private fun stretcher(sampleRate: Int, channels: Int): Stretcher? {
        stretcher?.let { return it }

        val created = Stretcher.create(sampleRate, channels, MAX_STRETCH_FRAMES)
        if (created == null) {
            if (!stretchFailureReported) {
                stretchFailureReported = true
                android.util.Log.w(TAG, "stretcher unavailable; playing at normal speed")
            }
            return null
        }
        stretcher = created
        return created
    }

    fun release() {
        synchronized(this) {
            fadeGeneration.incrementAndGet()
            suspendReverb()
            resetBufferedPosition()
            synchronized(stretcherLock) { resetStretcher() }
            track?.run {
                runCatching { pause() }
                runCatching { flush() }
                release()
            }
            track = null
            stems?.close()
            stems = null
            configuredSampleRate = 0
            configuredChannels = 0
        }
    }

    /** Rebuilds the track when the stream format changes, otherwise reuses it. */
    private fun ensureTrack(
        sampleRate: Int,
        channels: Int,
        encoding: Int = AudioFormat.ENCODING_PCM_16BIT,
    ): AudioTrack? {
        val existing = track
        if (existing != null &&
            configuredSampleRate == sampleRate &&
            configuredChannels == channels &&
            configuredEncoding == encoding
        ) {
            return existing
        }

        existing?.run {
            runCatching { pause() }
            release()
        }
        auxAttached = false
        resetBufferedPosition()

        val channelMask = if (channels == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }

        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            channelMask,
            encoding,
        )
        if (minBuffer <= 0) {
            android.util.Log.e(TAG, "unsupported output format: $sampleRate Hz, $channels ch")
            track = null
            return null
        }

        // Four times the reported minimum, with a floor of at least 500 ms of audio.
        // The minimum is the point at which the track underruns if anything at all is late,
        // and decoding competes with the UI and the network on a phone. Sizing for at least
        // 500 ms ensures that UI garbage collection (GC) or Compose frame animation bursts
        // will never cause audible dropouts or buffer starvation.
        val bytesPerMs = sampleRate * channels * bytesPerSample(encoding) / 1000
        val minBuffer500ms = bytesPerMs * 500
        val bufferSize = maxOf(minBuffer * BUFFER_MULTIPLIER, minBuffer500ms)

        val created = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build(),
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (created.state != AudioTrack.STATE_INITIALIZED) {
            android.util.Log.e(TAG, "AudioTrack failed to initialise")
            created.release()
            track = null
            return null
        }

        android.util.Log.i(
            TAG,
            "AudioTrack ready: $sampleRate Hz, $channels ch, encoding $encoding, buffer ${bufferSize}B " +
                "(min ${minBuffer}B)",
        )

        // Silent until something fades it up, so the first track of a session
        // arrives the same way every later one does — and if playback has
        // already started, that something is here: `start` may well have run
        // before this track existed.
        runCatching { created.setVolume(0f) }
        currentGain = 0f
        if (!held) created.play()
        if (playing && !held) {
            val generation = fadeGeneration.incrementAndGet()
            fadeExecutor.execute { ramp(created, 1f, riseMs(), generation) }
        }
        track = created
        speaker = dev.lelonio.square.playback.core.Speaker(sampleRate)
        dryTimes = 0
        configuredSampleRate = sampleRate
        configuredChannels = channels
        configuredEncoding = encoding
        // A new track knows nothing of the rate the old one was given.
        platformSpeed = 1f
        platformPitch = 1f
        applyPlatformRate()
        // The old track took its effect and its playback params with it, so both
        // have to be put back or a format change silently resets the sound.
        applyReverb()
        return created
    }

    companion object {
        /**
         * How long after leaving the track the sound is heard now, as the
         * phone says it. Counted in the time on screen; see measureDelay.
         */
        @Volatile
        var deviceDelayMs = 0L
            private set

        /** Android's own ducking; see PlaybackActivityMonitor's DUCK_VSHAPE. */
        private const val DUCKED = 0.2f
        private const val DUCK_MS = 500L

        private const val DELAY_FIRST_MS = 300L
        private const val DELAY_EVERY_MS = 1_000L
        private const val DELAY_STALE_MS = 2_000L
        private const val DELAY_MAX_MS = 1_000L

        /** The most a pause keeps of what an engine goes on making. */
        private const val KEPT_MAX_S = 8

        /** Where the limiter holds the music: half a decibel under full scale. */
        const val LIMIT = 0.944f

        /** How far back to no reduction each frame: about a tenth of a second at 44.1 kHz. */
        const val LIMITER_RELEASE = 0.0002f

        const val TAG = "SpotAudio"
        const val BUFFER_MULTIPLIER = 4

        const val MIN_RATE = 0.25f
        const val MAX_RATE = 3f

        /**
         * Fade lengths. Long enough to soften the edge, short enough that
         * pressing pause still feels like it happened when you pressed it —
         * past about a quarter of a second the control starts to feel laggy
         * rather than smooth.
         */
        const val FADE_IN_MS = 260L
        const val FADE_OUT_MS = 25L

        /** Default fade for a track change. */
        const val SKIP_FADE_OUT_MS = 70L
        /** Frames taken from the separator at a time: a tenth of a second. */
        const val STEMS_CHUNK = 4410
        const val FADE_STEP_MS = 10L

        /** How long a rise asked for waits for its music; see riseOver. */
        const val RISE_WAIT_MS = 6_000L

        /** Longer than any skip's fade: a crossfade. */
        const val CURVED_FROM_MS = 1_500L

        /** Decay range, in milliseconds: a live room up to a large hall. */
        const val MIN_DECAY_MS = 500f
        const val MAX_DECAY_MS = 4500f

        /**
         * Reverb level in millibels. The API allows down to -9000, which is
         * inaudible, so the useful part of the range starts much higher.
         */
        const val MIN_LEVEL_MB = -2600f
        const val MAX_LEVEL_MB = -200f

        /**
         * Master room level, in millibels. 0 is unattenuated; the API default
         * of -9000 is inaudible.
         */
        const val MIN_ROOM_MB = -2000f
        const val MAX_ROOM_MB = 0f

        /**
         * Largest packet the stretcher is sized for. librespot's packets are a
         * few thousand frames; this leaves generous room, and anything larger
         * falls back to unmodified playback rather than being dropped.
         */
        const val MAX_STRETCH_FRAMES = 16384
    }
}

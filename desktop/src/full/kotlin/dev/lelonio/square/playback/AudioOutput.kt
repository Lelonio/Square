package dev.lelonio.square.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.FloatControl
import kotlin.math.log10
import javax.sound.sampled.SourceDataLine

/**
 * Where the engine's PCM goes on a PC; the counterpart of the Android app's
 * AudioTrack wrapper. The method names are the ones `native/src/sink.rs` calls.
 *
 * [write] blocks while the line is full, and that is what paces the decoder.
 */
class AudioOutput {
    private var line: SourceDataLine? = null
    private var chunk = ByteArray(0)

    @Synchronized
    private fun open(sampleRate: Int, channels: Int): SourceDataLine = line ?: run {
        val format = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)
        AudioSystem.getSourceDataLine(format).also {
            // A fifth of a second: enough not to stutter, little enough that
            // pause and skip are felt at once.
            it.open(format, sampleRate / 5 * channels * 2)
            it.start()
            line = it
        }
    }

    fun start() {
        line?.start()
    }

    /** A skip or a stop: what was waiting to be heard is no longer wanted. */
    fun stop() {
        line?.run {
            stop()
            discard()
        }
    }

    /** A pause: keep it, so that playback resumes from the same point. */
    fun hold() {
        line?.stop()
    }

    fun write(data: ByteBuffer, sizeInBytes: Int, sampleRate: Int, channels: Int) {
        val output = open(sampleRate, channels)
        val music = data.duplicate().apply { limit(position() + sizeInBytes) }
        val changed = stretched(music, sampleRate, channels)
        val size = changed.remaining()
        if (chunk.size < size) chunk = ByteArray(size)
        changed.get(chunk, 0, size)
        reverb(sampleRate, channels).apply(chunk, size, reverbAmount)
        turn(size, sampleRate, channels)
        given += sizeInBytes / output.format.frameSize
        if (!output.isRunning) output.start()
        output.write(chunk, 0, size)
    }

    // Speed and pitch, by the same processor the phone's own players use.
    private val sonic = SonicAudioProcessor()
    private var sonicFormat: AudioProcessor.AudioFormat? = null
    private var input = ByteBuffer.allocateDirect(0)
    @Volatile private var speed = 1f
    @Volatile private var pitch = 1f
    @Volatile private var retune = true

    fun setSpeedAndPitch(speed: Float, pitch: Float) {
        val wantedSpeed = speed.coerceIn(0.25f, 4f)
        val wantedPitch = pitch.coerceIn(0.25f, 4f)
        if (wantedSpeed == this.speed && wantedPitch == this.pitch) return
        this.speed = wantedSpeed
        this.pitch = wantedPitch
        retune = true
    }

    private fun stretched(music: ByteBuffer, sampleRate: Int, channels: Int): ByteBuffer {
        val format = AudioProcessor.AudioFormat(sampleRate, channels, C.ENCODING_PCM_16BIT)
        if (retune || format != sonicFormat) {
            retune = false
            sonicFormat = format
            sonic.setSpeed(speed)
            sonic.setPitch(pitch)
            sonic.configure(format)
            sonic.flush(AudioProcessor.StreamMetadata.DEFAULT)
        }
        if (!sonic.isActive) return music
        if (input.capacity() < music.remaining()) {
            input = ByteBuffer.allocateDirect(music.remaining()).order(ByteOrder.nativeOrder())
        }
        input.clear()
        input.put(music).flip()
        sonic.queueInput(input)
        return sonic.output
    }

    @Volatile private var reverbAmount = 0f
    private var room: Reverb? = null

    fun setReverbAmount(amount: Float) {
        reverbAmount = amount.coerceIn(0f, 1f)
    }

    private fun reverb(sampleRate: Int, channels: Int) =
        room?.takeIf { it.sampleRate == sampleRate && it.channels == channels }
            ?: Reverb(sampleRate, channels).also { room = it }

    fun writeVoice(data: ByteBuffer, sizeInBytes: Int, sampleRate: Int, channels: Int) =
        write(data, sizeInBytes, sampleRate, channels)

    /** Frames handed to the line that have been or will be heard. */
    @Volatile private var given = 0L

    private fun pending(): Long = line?.let { ((it.bufferSize - it.available()) / it.format.frameSize).toLong() } ?: 0L

    private fun waiting(): Long = (pending() * speed).toLong()

    /** Throws away what waits to be heard, so that it is not counted as played. */
    private fun SourceDataLine.discard() {
        given -= waiting()
        flush()
        retune = true
    }

    /** From frame [frame] on, the music is [uri]'s from [positionMs] into it. */
    private class Place(val uri: String, val positionMs: Long, val frame: Long, val number: Long)

    @Volatile private var said: Place? = null

    /** The engine says where the music it sends next is from: at a start, a new song or a seek. */
    fun place(uri: String, positionMs: Double, seeked: Boolean) {
        if (seeked) line?.discard()
        said = Place(uri, positionMs.toLong(), given, lastPlace() + 1)
    }

    fun lastPlace(): Long = said?.number ?: 0L

    /** Where in [uri] the music heard is, counted on from what the engine said since [since]. */
    fun placeIn(uri: String, since: Long = 0): Long? {
        val place = said?.takeIf { it.uri == uri && it.number > since } ?: return null
        val rate = line?.format?.frameRate ?: return place.positionMs
        return (place.positionMs + ((given - waiting() - place.frame) * 1000 / rate).toLong()).coerceAtLeast(0)
    }

    /** Music given and not heard yet. */
    fun bufferedMediaLatencyMs(): Long = line?.let { (pending() * 1000 / it.format.frameRate).toLong() } ?: 0L

    fun flushForSeek() {
        line?.discard()
    }

    fun finishTrackChange() = Unit

    // The phone's own "8D", which is plain arithmetic.
    private val eightD = EightD()
    private var turned = ByteBuffer.allocateDirect(0)

    private fun turn(size: Int, sampleRate: Int, channels: Int) {
        if (AudioEffects.eightD.value == 0f) return
        if (turned.capacity() < size) turned = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
        turned.clear()
        turned.put(chunk, 0, size).flip()
        eightD.apply(turned, size, channels, sampleRate, AudioEffects.eightD.value)
        turned.position(0)
        turned.get(chunk, 0, size)
    }

    // Fades, on the line's own volume so that what already waits in it fades too.
    private val fader = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "SquareFade").apply { isDaemon = true }
    }
    @Volatile private var loudness = 1f
    @Volatile private var fade = 0

    private fun level(value: Float) {
        loudness = value
        val gain = runCatching { line?.getControl(FloatControl.Type.MASTER_GAIN) as? FloatControl }.getOrNull() ?: return
        gain.value = (20 * log10(value.coerceAtLeast(0.0001f))).coerceIn(gain.minimum, gain.maximum)
    }

    private fun ramp(to: Float, durationMs: Long, turn: Int) {
        val from = loudness
        val steps = (durationMs / 10).toInt().coerceAtLeast(1)
        for (step in 1..steps) {
            if (turn != fade) return
            level(from + (to - from) * step / steps)
            Thread.sleep(10)
        }
    }

    fun fadeOutThen(action: () -> Unit) = fadeOutThen(25, action)

    /** Waits for the fade, as on the phone: what follows throws the sound away. */
    fun fadeOutThen(durationMs: Long, action: () -> Unit) {
        ramp(0f, durationMs, ++fade)
        action()
        // Loud again even if no fade in follows, or the next song would be silent.
        val turn = fade
        fader.execute {
            Thread.sleep(400)
            if (turn == fade) level(1f)
        }
    }

    fun fadeIn() {
        val turn = ++fade
        fader.execute { ramp(1f, 260, turn) }
    }

    fun setPlaybackActive(active: Boolean) = Unit
    fun duck(ducked: Boolean) = Unit
}

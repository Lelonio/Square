package dev.lelonio.square.playback

import java.nio.ByteBuffer
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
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
        if (chunk.size < sizeInBytes) chunk = ByteArray(sizeInBytes)
        data.duplicate().get(chunk, 0, sizeInBytes)
        if (!output.isRunning) output.start()
        given += output.write(chunk, 0, sizeInBytes) / output.format.frameSize
    }

    fun writeVoice(data: ByteBuffer, sizeInBytes: Int, sampleRate: Int, channels: Int) =
        write(data, sizeInBytes, sampleRate, channels)

    /** Frames handed to the line that have been or will be heard. */
    @Volatile private var given = 0L

    private fun pending(): Long = line?.let { ((it.bufferSize - it.available()) / it.format.frameSize).toLong() } ?: 0L

    /** Throws away what waits to be heard, so that it is not counted as played. */
    private fun SourceDataLine.discard() {
        given -= pending()
        flush()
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
        return (place.positionMs + ((given - pending() - place.frame) * 1000 / rate).toLong()).coerceAtLeast(0)
    }

    /** Music given and not heard yet. */
    fun bufferedMediaLatencyMs(): Long = line?.let { (pending() * 1000 / it.format.frameRate).toLong() } ?: 0L

    fun flushForSeek() {
        line?.discard()
    }

    fun finishTrackChange() = Unit

    // Speed, fades and ducking are not done on Windows yet; what a fade leads to still happens.
    fun setSpeedAndPitch(speed: Float, pitch: Float) = Unit
    fun fadeOutThen(action: () -> Unit) = action()
    fun fadeIn() = Unit
    fun setPlaybackActive(active: Boolean) = Unit
    fun duck(ducked: Boolean) = Unit
}

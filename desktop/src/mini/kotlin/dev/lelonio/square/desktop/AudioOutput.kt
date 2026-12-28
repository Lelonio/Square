package dev.lelonio.square.desktop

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
            flush()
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
        output.write(chunk, 0, sizeInBytes)
    }

    fun writeVoice(data: ByteBuffer, sizeInBytes: Int, sampleRate: Int, channels: Int) =
        write(data, sizeInBytes, sampleRate, channels)

    /** The phone uses this to time its lyrics; nothing here does yet. */
    @Suppress("UNUSED_PARAMETER")
    fun place(uri: String, positionMs: Double, seeked: Boolean) = Unit
}

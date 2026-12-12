package dev.lelonio.square.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * "8D audio": the song turning slowly round the listener's head.
 *
 * What the videos with that name do, done live: the two channels drawn
 * together towards the middle, then panned round a circle at constant power,
 * and darkened a little while the sound is behind, which is what the ear
 * takes a source behind it to sound like. [amount] is how far it goes, from 0
 * (as recorded) to 1 (the whole song on the circle).
 *
 * Interleaved 16-bit stereo, in place, one instance per output: it keeps where
 * on the circle it is from one packet to the next.
 */
class EightD {
    private var angle = 0.0
    private var lowLeft = 0f
    private var lowRight = 0f
    private var scratch = ShortArray(0)

    fun apply(data: java.nio.ByteBuffer, sizeInBytes: Int, channels: Int, sampleRate: Int, amount: Float) {
        if (amount <= 0f || channels != 2 || sizeInBytes < 4 || sampleRate <= 0) return
        val frames = sizeInBytes / 4
        if (scratch.size < frames * 2) scratch = ShortArray(frames * 2)
        val at = data.position()
        val shorts = data.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        shorts.get(scratch, 0, frames * 2)
        process(scratch, frames, sampleRate, amount)
        shorts.position(0)
        shorts.put(scratch, 0, frames * 2)
        data.position(at)
    }

    fun process(pcm: ShortArray, frames: Int, sampleRate: Int, amount: Float) {
        val step = 2.0 * PI * TURNS_PER_SECOND / sampleRate
        val narrow = NARROW * amount
        for (i in 0 until frames) {
            val left = pcm[i * 2].toFloat()
            val right = pcm[i * 2 + 1].toFloat()
            val mid = (left + right) * 0.5f
            val l = left + (mid - left) * narrow
            val r = right + (mid - right) * narrow

            // Where on the circle: side to side, and in front or behind.
            val pan = (sin(angle) * amount).toFloat()
            val behind = (-cos(angle)).coerceAtLeast(0.0).toFloat() * amount
            val gainLeft = sqrt(1f - pan)
            val gainRight = sqrt(1f + pan)

            lowLeft += (l - lowLeft) * BEHIND_LOWPASS
            lowRight += (r - lowRight) * BEHIND_LOWPASS
            val dark = behind * BEHIND_DARK
            val outLeft = (l + (lowLeft - l) * dark) * gainLeft * (1f - behind * BEHIND_QUIETER)
            val outRight = (r + (lowRight - r) * dark) * gainRight * (1f - behind * BEHIND_QUIETER)

            pcm[i * 2] = outLeft.coerceIn(-32768f, 32767f).toInt().toShort()
            pcm[i * 2 + 1] = outRight.coerceIn(-32768f, 32767f).toInt().toShort()

            angle += step
            if (angle > 2.0 * PI) angle -= 2.0 * PI
        }
    }

    private companion object {
        /** One turn every eight seconds, as the videos go. */
        const val TURNS_PER_SECOND = 0.125
        /** How far the channels are drawn together, so the whole song turns rather than its sides. */
        const val NARROW = 0.75f
        /** A gentle one-pole low pass for the half of the circle behind. */
        const val BEHIND_LOWPASS = 0.18f
        const val BEHIND_DARK = 0.6f
        const val BEHIND_QUIETER = 0.12f
    }
}

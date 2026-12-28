package dev.lelonio.square.playback

/**
 * A room for 16-bit little-endian sound: four feedback combs into two all-pass
 * filters for each channel (Schroeder's design). Android has an effect for this
 * built in; Windows does not.
 */
internal class Reverb(val sampleRate: Int, val channels: Int) {
    private class Line(length: Int) {
        val samples = FloatArray(length)
        var at = 0
        var damped = 0f

        fun comb(input: Float, feedback: Float): Float {
            val out = samples[at]
            damped = out * 0.7f + damped * 0.3f
            samples[at] = input + damped * feedback
            at = (at + 1) % samples.size
            return out
        }

        fun allPass(input: Float): Float {
            val held = samples[at]
            samples[at] = input + held * 0.5f
            at = (at + 1) % samples.size
            return held - input
        }
    }

    // Lengths that share no factor, so the echoes do not pile up; the second
    // channel a little longer, so that the room has width.
    private fun line(length: Int, channel: Int) = Line(((length + channel * 23) * sampleRate.toLong() / 44_100).toInt())
    private val combs = List(channels) { c -> listOf(1557, 1617, 1491, 1422).map { line(it, c) } }
    private val passes = List(channels) { c -> listOf(556, 441).map { line(it, c) } }
    private var quiet = true

    fun apply(sound: ByteArray, size: Int, amount: Float) {
        if (amount <= 0f) {
            if (!quiet) (combs + passes).flatten().forEach { it.samples.fill(0f); it.damped = 0f }
            quiet = true
            return
        }
        quiet = false
        val feedback = 0.72f + 0.16f * amount
        val wet = 0.3f * amount
        var i = 0
        var channel = 0
        while (i + 1 < size) {
            val dry = ((sound[i].toInt() and 0xff) or (sound[i + 1].toInt() shl 8)).toFloat()
            var out = 0f
            for (comb in combs[channel]) out += comb.comb(dry * 0.25f, feedback)
            for (pass in passes[channel]) out = pass.allPass(out)
            val mixed = (dry * (1f - wet * 0.3f) + out * wet).toInt().coerceIn(-32768, 32767)
            sound[i] = mixed.toByte()
            sound[i + 1] = (mixed shr 8).toByte()
            i += 2
            channel = (channel + 1) % channels
        }
    }
}

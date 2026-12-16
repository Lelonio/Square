package dev.lelonio.square.playback.stems

import kotlin.math.PI
import kotlin.math.cos

/**
 * The singing taken out of a song as it plays, by one of the [VocalNet]s.
 *
 * The models work on a spectrogram, each its own size of transform, and answer
 * the same of the vocals alone. Trained on long stretches, but convolutional
 * in time, so they are run on short blocks: some frames kept, with a few
 * either side for them to hear what comes before and after.
 *
 * Streaming, then: the audio pushed in is kept, transformed frame by frame,
 * sent to the model a block at a time on a thread of its own, and put back
 * into sound by overlap-add. What comes out is the same audio, about two
 * seconds later ([latencyFrames]), with the vocals beside it, mixed as
 * asked: the karaoke takes them away, the a cappella keeps them alone.
 *
 * Interleaved 16-bit stereo in and out, the rate the music is at.
 */
internal class StemSeparator(private val net: VocalNet) {
    private val N_FFT = net.nFft
    private val HOP = net.hop
    private val HALF = N_FFT / 2
    private val DIM_F = net.bins
    private val CORE = net.core
    private val CONTEXT = net.context
    private val BLOCK = net.block
    /** 1/N for the inverse transform, over Hann² summed at this hop (3N/8 a hop). */
    private val NORMALISE = 1f / (N_FFT * (0.375f * N_FFT / HOP))

    /**
     * How far behind the music the output is kept: what one more block
     * needs to have heard before it can run, and a second for running it.
     * Held there, not let shrink: the output would otherwise wait on the
     * model whenever a block is a moment late.
     */
    val targetLatencyFrames = (CORE + CONTEXT).toLong() * HOP + HALF + 44_100L
    /** How far behind the model may fall before the music waits for it. */
    private val maxBacklogFrames = targetLatencyFrames + 44_100L

    /** Which model this separates with, for the output to tell when another is chosen. */
    val model: VocalNet get() = net

    private val fft = Fft(N_FFT)
    private val window = FloatArray(N_FFT) { (0.5 - 0.5 * cos(2.0 * PI * it / N_FFT)).toFloat() }

    private val lock = Object()

    /** The music in, interleaved floats; [inBase] is the absolute frame of its first. */
    private var input = FloatArray(0)
    private var inBase = 0L
    /** Absolute frames received. */
    private var received = 0L
    /** Absolute frames given back out. */
    private var given = 0L

    /** The vocals, overlap-added; [vocBase] is the absolute frame of its first. */
    private var vocals = FloatArray(0)
    private var vocBase = 0L
    /** Vocals final up to here (absolute frames). */
    private var vocReady = 0L

    /** Spectra of the frames computed so far, [frameBase] the first kept. */
    private val spectra = ArrayList<FloatArray>()
    private var frameBase = 0
    private var framesDone = 0
    private var blocksDone = 0

    /** Bumped by [reset], so a block worked out for music thrown away is dropped. */
    private var generation = 0
    private var closed = false

    private val worker = Thread({ work() }, "stems").apply {
        // Below the UI: what is held ahead covers for a moment of waiting.
        priority = Thread.NORM_PRIORITY - 1
        isDaemon = true
        start()
    }

    /** Frames held back: given in, not yet given out. */
    fun latencyFrames(): Long = synchronized(lock) { received - given }

    /** Everything held thrown away: a seek, a skip, a stop. */
    fun reset() = synchronized(lock) {
        generation++
        input = FloatArray(0)
        inBase = 0L
        received = 0L
        given = 0L
        vocals = FloatArray(0)
        vocBase = 0L
        vocReady = 0L
        spectra.clear()
        frameBase = 0
        framesDone = 0
        blocksDone = 0
        lock.notifyAll()
    }

    fun close() = synchronized(lock) {
        closed = true
        lock.notifyAll()
    }

    /** The music in; waits while the model is more than [maxBacklogFrames] behind. */
    fun push(pcm: ShortArray, frames: Int) {
        synchronized(lock) {
            var waited = 0L
            while (!closed && received - vocReady > maxBacklogFrames && waited < MAX_WAIT_MS) {
                lock.wait(20)
                waited += 20
            }
            val used = ((received - inBase) * 2).toInt()
            if (input.size < used + frames * 2) input = input.copyOf(maxOf(used + frames * 2, input.size * 2))
            for (i in 0 until frames * 2) input[used + i] = pcm[i] / SCALE
            received += frames
            lock.notifyAll()
        }
    }

    /**
     * What is ready, mixed, into [out]: up to [maxFrames]; how many frames.
     * [amount] is the karaoke's (positive) or the a cappella's (negative).
     */
    fun pull(out: ShortArray, maxFrames: Int, amount: Float): Int = synchronized(lock) {
        val ready = (vocReady - given).toInt().coerceAtMost(maxFrames)
        if (ready <= 0) return 0
        val inAt = ((given - inBase) * 2).toInt()
        val vocAt = ((given - vocBase) * 2).toInt()
        for (i in 0 until ready * 2) {
            val dry = input[inAt + i]
            val voice = vocals[vocAt + i]
            val mixed = if (amount >= 0f) dry - amount * voice else dry + (-amount) * (voice - dry)
            out[i] = (mixed * SCALE).coerceIn(-32768f, 32767f).toInt().toShort()
        }
        given += ready
        trim()
        ready
    }

    /** What is left, as it came in, for when the effect is turned off. */
    fun drainDry(out: ShortArray, maxFrames: Int): Int = synchronized(lock) {
        val left = (received - given).toInt().coerceAtMost(maxFrames)
        if (left <= 0) return 0
        val inAt = ((given - inBase) * 2).toInt()
        for (i in 0 until left * 2) out[i] = (input[inAt + i] * SCALE).coerceIn(-32768f, 32767f).toInt().toShort()
        given += left
        left
    }

    /** Drops what is no longer needed from the front of the buffers. */
    private fun trim() {
        // The input is still read by frames not computed yet (half a window
        // back) and by the dry mix (from [given]).
        val firstNeeded = minOf(given, framesDone.toLong() * HOP - HALF).coerceAtLeast(inBase)
        val dropIn = (firstNeeded - inBase).toInt()
        if (dropIn > input.size / 4 && dropIn > 0) {
            val used = ((received - inBase) * 2).toInt()
            System.arraycopy(input, dropIn * 2, input, 0, used - dropIn * 2)
            inBase += dropIn
        }
        val dropVoc = (given - vocBase).toInt()
        if (dropVoc > vocals.size / 4 && dropVoc > 0) {
            val kept = vocals.size - dropVoc * 2
            System.arraycopy(vocals, dropVoc * 2, vocals, 0, kept)
            java.util.Arrays.fill(vocals, kept, vocals.size, 0f)
            vocBase += dropVoc
        }
    }

    /**
     * The music from absolute frame [from], [frames] long, copied out (zeros
     * where there is none), so the transforms can run without the lock the
     * audio thread waits on.
     */
    private fun copyInput(from: Long, frames: Int): FloatArray {
        val out = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val at = from + f
            if (at < inBase || at >= received) continue
            val i = ((at - inBase) * 2).toInt()
            out[2 * f] = input[i]
            out[2 * f + 1] = input[i + 1]
        }
        return out
    }

    private val re = FloatArray(N_FFT)
    private val im = FloatArray(N_FFT)

    /** Frame [j] of [music] (which starts at absolute frame [from]): left real, right imaginary. */
    private fun spectrum(j: Int, music: FloatArray, from: Long): FloatArray {
        val start = (j.toLong() * HOP - HALF - from).toInt()
        for (n in 0 until N_FFT) {
            val at = start + n
            val inside = at >= 0 && 2 * at + 1 < music.size
            re[n] = if (inside) music[2 * at] * window[n] else 0f
            im[n] = if (inside) music[2 * at + 1] * window[n] else 0f
        }
        fft.transform(re, im, inverse = false)
        // Planes as the model takes them: left real, left imaginary, right
        // real, right imaginary, bins 0 until DIM_F.
        val out = FloatArray(4 * DIM_F)
        for (k in 0 until DIM_F) {
            val m = (N_FFT - k) % N_FFT
            val zr = re[k]; val zi = im[k]; val cr = re[m]; val ci = -im[m]
            out[k] = (zr + cr) * 0.5f
            out[DIM_F + k] = (zi + ci) * 0.5f
            // (Z - conj Z[N-k]) / 2i
            out[2 * DIM_F + k] = (zi - ci) * 0.5f
            out[3 * DIM_F + k] = -(zr - cr) * 0.5f
        }
        return out
    }

    private fun work() {
        val tensorData = FloatArray(4 * DIM_F * BLOCK)
        while (true) {
            // What the next block needs, taken under the lock.
            val gen: Int
            val block: Int
            val firstNew: Int
            val music: FloatArray
            val musicFrom: Long
            synchronized(lock) {
                while (!closed) {
                    val needFrames = (blocksDone + 1) * CORE + CONTEXT
                    val needSamples = (needFrames - 1).toLong() * HOP + HALF
                    if (received >= needSamples) break
                    lock.wait()
                }
                if (closed) return
                gen = generation
                block = blocksDone
                firstNew = framesDone
                val until = (blocksDone + 1) * CORE + CONTEXT
                musicFrom = firstNew.toLong() * HOP - HALF
                music = copyInput(musicFrom, (until - 1 - firstNew) * HOP + N_FFT)
            }
            // The new frames' spectra, outside the lock.
            val fresh = ArrayList<FloatArray>()
            for (j in firstNew until (block + 1) * CORE + CONTEXT) fresh.add(spectrum(j, music, musicFrom))

            // The model's input: frames block*CORE - CONTEXT until + BLOCK.
            java.util.Arrays.fill(tensorData, 0f)
            synchronized(lock) {
                if (gen != generation) return@synchronized
                spectra.addAll(fresh)
                framesDone = firstNew + fresh.size
                val first = block * CORE - CONTEXT
                for (t in 0 until BLOCK) {
                    val j = first + t
                    if (j < frameBase || j >= frameBase + spectra.size) continue
                    System.arraycopy(spectra[j - frameBase], 0, tensorData, t * 4 * DIM_F, 4 * DIM_F)
                }
            }
            val began = android.os.SystemClock.elapsedRealtime()
            val result = net.vocals(tensorData)
            val took = android.os.SystemClock.elapsedRealtime() - began
            if (block % 40 == 0 || took > CORE * HOP * 1000L / 44_100 / 2) {
                android.util.Log.i(TAG, "block $block: $took ms for ${CORE * HOP * 1000L / 44_100} ms of music, held ${latencyFrames() * 1000 / 44_100} ms")
            }

            // Back into sound outside the lock too; only the adding is inside.
            val sound = result?.let { synthesise(it) }
            synchronized(lock) {
                if (gen != generation) return@synchronized
                if (sound != null) addInto(block, sound)
                blocksDone = block + 1
                // Vocals final up to where the next block's first frame begins.
                vocReady = (blocksDone * CORE).toLong() * HOP - HALF
                if (vocReady < 0) vocReady = 0
                // Spectra before the next block's context are done with.
                val keepFrom = blocksDone * CORE - CONTEXT
                while (frameBase < keepFrom && spectra.isNotEmpty()) {
                    spectra.removeAt(0)
                    frameBase++
                }
                lock.notifyAll()
            }
        }
    }

    /**
     * The block's kept frames back into sound, overlap-added among themselves:
     * interleaved stereo from the first kept frame's start, (CORE - 1) hops and
     * a window long.
     */
    private fun synthesise(result: FloatArray): FloatArray {
        val sound = FloatArray(((CORE - 1) * HOP + N_FFT) * 2)
        for (t in CONTEXT until CONTEXT + CORE) {
            // The full spectrum of left + i·right, from the two halves.
            java.util.Arrays.fill(re, 0f)
            java.util.Arrays.fill(im, 0f)
            for (k in 0 until DIM_F) {
                val lr = result[(t * 4 + 0) * DIM_F + k]
                val li = result[(t * 4 + 1) * DIM_F + k]
                val rr = result[(t * 4 + 2) * DIM_F + k]
                val ri = result[(t * 4 + 3) * DIM_F + k]
                // Z[k] = L[k] + i·R[k]
                re[k] = lr - ri
                im[k] = li + rr
                if (k > 0) {
                    // Z[N-k] = conj(L[k]) + i·conj(R[k])
                    val m = N_FFT - k
                    re[m] = lr + ri
                    im[m] = -li + rr
                }
            }
            fft.transform(re, im, inverse = true)
            val offset = (t - CONTEXT) * HOP * 2
            for (n in 0 until N_FFT) {
                val w = window[n] * NORMALISE
                sound[offset + 2 * n] += re[n] * w
                sound[offset + 2 * n + 1] += im[n] * w
            }
        }
        return sound
    }

    /** [sound] from [synthesise] added into [vocals], where its block belongs. */
    private fun addInto(block: Int, sound: FloatArray) {
        val start = (block * CORE).toLong() * HOP - HALF
        val needed = ((start - vocBase) * 2).toInt() + sound.size
        if (needed > vocals.size) vocals = vocals.copyOf(maxOf(needed, vocals.size * 2))
        for (i in 0 until sound.size / 2) {
            val at = start + i
            if (at < vocBase) continue
            val k = ((at - vocBase) * 2).toInt()
            vocals[k] += sound[2 * i]
            vocals[k + 1] += sound[2 * i + 1]
        }
    }

    companion object {
        private const val TAG = "SquareStems"
        private const val SCALE = 32768f
        private const val MAX_WAIT_MS = 2_000L
    }
}

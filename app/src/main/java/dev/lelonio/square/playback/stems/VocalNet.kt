package dev.lelonio.square.playback.stems

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import java.io.File

/**
 * A model that finds the vocals in a spectrogram, and the spectrogram it wants.
 *
 * [StemSeparator] does the rest the same for every model: the transform in and
 * out, the blocks, the overlap, the mix. A block is [block] frames, of which
 * the middle [core] are kept and [context] either side only heard.
 *
 * Frames go in and come out as four planes of [bins] each: left real, left
 * imaginary, right real, right imaginary.
 */
internal interface VocalNet {
    val nFft: Int
    val hop: Int
    val bins: Int
    val core: Int
    val context: Int
    val block: Int get() = core + 2 * context

    /**
     * The vocals in [frames] ([block] of them, frame by frame, plane by
     * plane, as above), laid out the same; null if the model failed.
     */
    fun vocals(frames: FloatArray): FloatArray?

    fun close() {}
}

/** KUIELab's MDX-Net, on the GPU in pieces: see [VocalModel]. */
internal class MdxNet(private val model: VocalModel) : VocalNet {
    override val nFft = 6144
    override val hop = 1024
    override val bins = 2048
    /** About two seconds kept of each run. */
    override val core = 88
    /**
     * Four frames heard either side are as good as sixteen (measured on
     * MUSDB18's excerpts: the same separation, a quarter less work); below
     * four it begins to show.
     */
    override val context = 4

    private val packed = FloatArray(4 * bins * block)
    private val planar = FloatArray(4 * bins * block)

    override fun vocals(frames: FloatArray): FloatArray? {
        // The GPU's layout: bin, then frame, then the four parts.
        for (t in 0 until block) {
            for (c in 0 until 4) {
                val from = (t * 4 + c) * bins
                for (f in 0 until bins) packed[(f * block + t) * 4 + c] = frames[from + f]
            }
        }
        val out = model.run(packed) ?: return null
        for (t in 0 until block) {
            for (c in 0 until 4) {
                val to = (t * 4 + c) * bins
                for (f in 0 until bins) planar[to + f] = out[(f * block + t) * 4 + c]
            }
        }
        return planar
    }
}

/**
 * Deezer's Spleeter, two stems (MIT), on the processor: a tenth of MDX-Net's
 * work for a separation that leaves more of the band in the voice. For phones
 * whose GPU cannot carry MDX-Net, or that would rather not.
 *
 * Two models, the voice's and the accompaniment's, each estimating its own
 * magnitude from the mix's, for the lowest 1024 bins of a 4096-point STFT
 * (up to 11 kHz); the voice is the mix under the soft mask the two make.
 * Above 11 kHz, where Spleeter itself leaves nothing and the a cappella came
 * out muffled, the mask of its highest eighth goes on up: on MUSDB18's
 * excerpts no worse a separation (5.96 dB against 5.90), and the voice keeps
 * its air.
 */
internal class SpleeterNet private constructor(
    private val voice: CompiledModel,
    private val band: CompiledModel,
) : VocalNet {
    override val nFft = 4096
    override val hop = 1024
    override val bins = 2048
    override val core = 96
    override val context = 16

    private val voiceIn = voice.createInputBuffers()
    private val voiceOut = voice.createOutputBuffers()
    private val bandIn = band.createInputBuffers()
    private val bandOut = band.createOutputBuffers()
    /** Channel, then frame, then bin, as both models take and give it. */
    private val magnitude = FloatArray(2 * block * MODEL_BINS)
    private val planar = FloatArray(4 * bins * block)

    override fun vocals(frames: FloatArray): FloatArray? = try {
        for (c in 0 until 2) {
            for (t in 0 until block) {
                val re = (t * 4 + 2 * c) * bins
                val im = re + bins
                val to = (c * block + t) * MODEL_BINS
                for (f in 0 until MODEL_BINS) {
                    val a = frames[re + f]
                    val b = frames[im + f]
                    magnitude[to + f] = kotlin.math.sqrt(a * a + b * b)
                }
            }
        }
        voiceIn[0].writeFloat(magnitude)
        bandIn[0].writeFloat(magnitude)
        voice.run(voiceIn, voiceOut)
        band.run(bandIn, bandOut)
        val v = voiceOut[0].readFloat()
        val a = bandOut[0].readFloat()
        for (c in 0 until 2) {
            for (t in 0 until block) {
                val re = (t * 4 + 2 * c) * bins
                val im = re + bins
                val from = (c * block + t) * MODEL_BINS
                var top = 0f
                for (f in 0 until MODEL_BINS) {
                    val vv = v[from + f] * v[from + f]
                    val aa = a[from + f] * a[from + f]
                    val mask = (vv + EPSILON / 2) / (vv + aa + EPSILON)
                    if (f >= MODEL_BINS - TOP_BINS) top += mask
                    planar[re + f] = frames[re + f] * mask
                    planar[im + f] = frames[im + f] * mask
                }
                top /= TOP_BINS
                for (f in MODEL_BINS until bins) {
                    planar[re + f] = frames[re + f] * top
                    planar[im + f] = frames[im + f] * top
                }
            }
        }
        planar
    } catch (e: Throwable) {
        android.util.Log.w("SquareStems", "spleeter failed: $e")
        null
    }

    override fun close() {
        voice.close()
        band.close()
    }

    companion object {
        private const val EPSILON = 1e-10f
        /** The bins the models take, up to 11 kHz. */
        private const val MODEL_BINS = 1024
        /** Those whose mask goes on above them. */
        private const val TOP_BINS = 128
        private const val THREADS = 2

        /** The two models as [VocalModel.unpack] left them: part0 the voice, part1 the rest. */
        fun open(dir: File): SpleeterNet {
            fun load(index: Int) = CompiledModel.create(
                File(dir, "part$index.tflite").absolutePath,
                CompiledModel.Options(Accelerator.CPU).apply {
                    cpuOptions = CompiledModel.CpuOptions(numThreads = THREADS)
                },
            )
            return SpleeterNet(load(0), load(1))
        }
    }
}

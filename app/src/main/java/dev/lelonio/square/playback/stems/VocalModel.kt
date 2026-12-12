package dev.lelonio.square.playback.stems

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import java.io.File

/**
 * The separation model, on the GPU through LiteRT, a piece at a time.
 *
 * On the phone's processor it cannot keep up with the music; on its graphics
 * chip a block takes a sixth of the music it separates. But in one piece that
 * is a third of a second the GPU gives to nothing else, every two seconds, and
 * the whole phone stuttered: the GPU does not set aside work it has started
 * for a screen that wants a frame, and a queue below the screens' priority
 * just never got its turn. So the model is cut into six pieces of about
 * the same work, run one after the other with a pause between, each short
 * enough to pass between two frames of whatever is on screen.
 *
 * The cuts are where little is held across them (the U-Net's skips aside),
 * and each after a ReLU: cut straight after one of the dense layers, what
 * crossed was in the hundreds and came out of the GPU's half precision 8% off,
 * which the pieces after it made into noise.
 * what one piece leaves for the next stays in the GPU's memory if one piece's
 * output buffer works as another's input (see [shared]), and is copied
 * through here otherwise.
 *
 * With no GPU it can use there is no separation: [open] fails and the
 * karaoke says so. One model for the whole app, one block at a time.
 */
internal class VocalModel private constructor(private val parts: List<Part>) {

    private class Part(
        val model: CompiledModel,
        val inputs: List<String>,
        val outputs: List<String>,
    ) {
        val inputBuffers: List<TensorBuffer> = model.createInputBuffers()
        val outputBuffers: List<TensorBuffer> = model.createOutputBuffers()
    }

    /**
     * Whether a piece's output can be handed on as the next piece's input.
     * Tried once, against the copy, before it is trusted. On a Nothing Phone
     * (3a) LiteRT takes the buffers without complaint and hands back the
     * previous block's answer: the vocals a block out of step, which the
     * karaoke took from the wrong music. So the check runs a different block
     * first, for an answer left over to show up as wrong.
     */
    @Volatile private var shared = false

    private fun checkSharing() {
        val first = FloatArray(4 * BINS * BLOCK) { ((it * 7919) % 1000) / 500f - 1f }
        val probe = FloatArray(first.size) { ((it * 104_729) % 997) / 300f - 1.5f }
        shared = try {
            runCopied(first)
            val handed = runShared(probe)
            val copied = runCopied(probe)
            var worst = 0f
            var largest = 0f
            for (i in copied.indices) {
                worst = maxOf(worst, kotlin.math.abs(copied[i] - handed[i]))
                largest = maxOf(largest, kotlin.math.abs(copied[i]))
            }
            (worst <= largest * 0.02f).also {
                android.util.Log.i(TAG, "pieces ${if (it) "share" else "copy"} what they pass on (differ by $worst of $largest)")
            }
        } catch (e: Exception) {
            android.util.Log.i(TAG, "pieces copy what they pass on: $e")
            false
        }
    }

    /** One block, laid out as [StemSeparator] describes; null if it failed. */
    fun run(block: FloatArray): FloatArray? = synchronized(this) {
        try {
            if (shared) runShared(block) else runCopied(block)
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "model failed: $e")
            null
        }
    }

    private fun runShared(block: FloatArray): FloatArray {
        val held = HashMap<String, TensorBuffer>()
        parts[0].inputBuffers[0].writeFloat(block)
        parts.forEachIndexed { index, part ->
            val inputs = if (index == 0) part.inputBuffers else part.inputs.map { held.getValue(it) }
            part.model.run(inputs, part.outputBuffers)
            part.outputs.forEachIndexed { i, name -> held[name] = part.outputBuffers[i] }
            pause(index)
        }
        return held.getValue(OUTPUT).readFloat()
    }

    private fun runCopied(block: FloatArray): FloatArray {
        val held = HashMap<String, FloatArray>()
        held[INPUT] = block
        parts.forEachIndexed { index, part ->
            part.inputs.forEachIndexed { i, name -> part.inputBuffers[i].writeFloat(held.getValue(name)) }
            part.model.run(part.inputBuffers, part.outputBuffers)
            part.outputs.forEachIndexed { i, name -> held[name] = part.outputBuffers[i].readFloat() }
            // Dropped as soon as nothing later reads them.
            part.inputs.forEach { name -> if (parts.drop(index + 1).none { name in it.inputs }) held.remove(name) }
            pause(index)
        }
        return held.getValue(OUTPUT)
    }

    /** Room after a piece for a frame or two of whatever is on screen. */
    private fun pause(index: Int) {
        if (index < parts.size - 1) Thread.sleep(PAUSE_MS)
    }

    companion object {
        private const val TAG = "SquareStems"
        /** The block the converted pieces take: [MdxNet]'s bins and frames. */
        private const val BINS = 2048
        private const val BLOCK = 96
        private const val PAUSE_MS = 8L
        private const val INPUT = "input"
        private const val OUTPUT = "output"

        /**
         * What each piece takes and gives, by the names the original graph had,
         * in the order the converted piece lists them.
         */
        private val PLAN = listOf(
            listOf(INPUT) to listOf("455", "459"),
            listOf("459", "455") to listOf("464", "476"),
            listOf("476") to listOf("485", "506", "527", "548", "557"),
            listOf("557", "548", "527", "506", "485") to listOf("642"),
            listOf("642", "464") to listOf("664"),
            listOf("664") to listOf(OUTPUT),
        )

        /** The pieces as [unpack] left them, in [dir]. */
        fun open(dir: File): VocalModel {
            val options = {
                CompiledModel.Options(Accelerator.GPU).apply {
                    gpuOptions = CompiledModel.GpuOptions(precision = CompiledModel.GpuOptions.Precision.FP16)
                }
            }
            return VocalModel(
                PLAN.mapIndexed { index, (inputs, outputs) ->
                    Part(CompiledModel.create(File(dir, "part$index.tflite").absolutePath, options()), inputs, outputs)
                },
            ).also { it.checkSharing() }
        }

        /**
         * The download, unpacked into [dir]: "SQSTEMS1", a count, each piece's
         * length (little-endian), then the pieces.
         */
        fun unpack(packed: File, dir: File) {
            java.io.DataInputStream(packed.inputStream().buffered()).use { input ->
                val magic = ByteArray(8).also { input.readFully(it) }
                check(String(magic) == "SQSTEMS1") { "not a model this app knows" }
                val count = Integer.reverseBytes(input.readInt())
                check(count in 1..16) { "$count pieces" }
                val sizes = List(count) { java.lang.Long.reverseBytes(input.readLong()) }
                dir.mkdirs()
                sizes.forEachIndexed { index, size ->
                    File(dir, "part$index.tflite").outputStream().use { out ->
                        val buffer = ByteArray(1 shl 16)
                        var left = size
                        while (left > 0) {
                            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                            check(n > 0) { "the model ends early" }
                            out.write(buffer, 0, n)
                            left -= n
                        }
                    }
                }
            }
        }
    }
}

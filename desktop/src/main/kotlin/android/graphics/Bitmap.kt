package android.graphics

import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import java.io.InputStream
import java.io.OutputStream

/** Android's bitmap over a Skia one. Pixels are ARGB ints, as there. */
class Bitmap(val skia: org.jetbrains.skia.Bitmap) {
    val width: Int get() = skia.width
    val height: Int get() = skia.height
    val config: Config get() = Config.ARGB_8888
    var isRecycled = false
        private set

    enum class Config { ARGB_8888, RGB_565, HARDWARE }
    enum class CompressFormat { JPEG, PNG, WEBP, WEBP_LOSSY }

    fun recycle() {
        isRecycled = true
        skia.close()
    }

    fun getPixels(pixels: IntArray, offset: Int, stride: Int, x: Int, y: Int, width: Int, height: Int) {
        // Little-endian BGRA bytes read as an int are ARGB.
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
        val bytes = skia.readPixels(info, width * 4, x, y) ?: return
        val ints = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer()
        for (row in 0 until height) ints.get(pixels, offset + row * stride, width)
    }

    fun getPixel(x: Int, y: Int): Int = skia.getColor(x, y)

    fun setPixels(pixels: IntArray, offset: Int, stride: Int, x: Int, y: Int, width: Int, height: Int) {
        val bytes = java.nio.ByteBuffer.allocate(this.width * this.height * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val all = IntArray(this.width * this.height)
        getPixels(all, 0, this.width, 0, 0, this.width, this.height)
        for (row in 0 until height) pixels.copyInto(all, (y + row) * this.width + x, offset + row * stride, offset + row * stride + width)
        bytes.asIntBuffer().put(all)
        skia.installPixels(
            ImageInfo(this.width, this.height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL), bytes.array(), this.width * 4,
        )
    }

    fun setPixel(x: Int, y: Int, color: Int) = setPixels(intArrayOf(color), 0, 1, x, y, 1, 1)

    fun compress(format: CompressFormat, quality: Int, stream: OutputStream): Boolean {
        val encoded = when (format) {
            CompressFormat.JPEG -> EncodedImageFormat.JPEG
            CompressFormat.PNG -> EncodedImageFormat.PNG
            else -> EncodedImageFormat.WEBP
        }
        val data = Image.makeFromBitmap(skia).encodeToData(encoded, quality) ?: return false
        stream.write(data.bytes)
        return true
    }

    companion object {
        @JvmStatic
        fun createBitmap(width: Int, height: Int, config: Config): Bitmap =
            Bitmap(org.jetbrains.skia.Bitmap().apply { allocN32Pixels(width, height); erase(0) })

        @JvmStatic
        fun createBitmap(source: Bitmap, x: Int, y: Int, width: Int, height: Int): Bitmap {
            val pixels = IntArray(width * height)
            source.getPixels(pixels, 0, width, x, y, width, height)
            return createBitmap(pixels, width, height, Config.ARGB_8888)
        }

        @JvmStatic
        fun createBitmap(pixels: IntArray, width: Int, height: Int, config: Config): Bitmap =
            createBitmap(width, height, config).apply { setPixels(pixels, 0, width, 0, 0, width, height) }

        @JvmStatic
        fun createScaledBitmap(source: Bitmap, width: Int, height: Int, filter: Boolean): Bitmap =
            of(Image.makeFromBitmap(source.skia), width, height, filter)

        internal fun of(image: Image, width: Int = image.width, height: Int = image.height, smooth: Boolean = true): Bitmap {
            val target = createBitmap(width, height, Config.ARGB_8888)
            org.jetbrains.skia.Canvas(target.skia).drawImageRect(
                image,
                Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
                Rect.makeWH(width.toFloat(), height.toFloat()),
                if (smooth) SamplingMode.LINEAR else SamplingMode.DEFAULT,
                null,
                true,
            )
            return target
        }
    }
}

object BitmapFactory {
    class Options {
        var inJustDecodeBounds = false
    }

    @JvmStatic
    fun decodeByteArray(data: ByteArray, offset: Int, length: Int, options: Options): Bitmap? =
        decodeByteArray(data, offset, length)

    @JvmStatic
    fun decodeByteArray(data: ByteArray, offset: Int, length: Int): Bitmap? =
        runCatching { Bitmap.of(Image.makeFromEncoded(data.copyOfRange(offset, offset + length))) }.getOrNull()

    @JvmStatic
    fun decodeStream(stream: InputStream): Bitmap? = stream.readBytes().let { decodeByteArray(it, 0, it.size) }
}

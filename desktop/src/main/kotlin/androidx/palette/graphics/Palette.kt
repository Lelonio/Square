package androidx.palette.graphics

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * The colours of a picture, in the six kinds androidx.palette names. A count of
 * colours in coarse steps, then the best of them for each kind.
 */
class Palette private constructor(private val swatches: List<Swatch>) {
    class Swatch(val rgb: Int, val population: Int) {
        val hsl: FloatArray = hslOf(rgb)
    }

    val dominantSwatch: Swatch? get() = swatches.maxByOrNull { it.population }
    val vibrantSwatch: Swatch? get() = best(0.5f, 0.3f, 0.7f, vivid = true)
    val lightVibrantSwatch: Swatch? get() = best(0.74f, 0.55f, 1f, vivid = true)
    val darkVibrantSwatch: Swatch? get() = best(0.26f, 0f, 0.45f, vivid = true)
    val mutedSwatch: Swatch? get() = best(0.5f, 0.3f, 0.7f, vivid = false)
    val lightMutedSwatch: Swatch? get() = best(0.74f, 0.55f, 1f, vivid = false)
    val darkMutedSwatch: Swatch? get() = best(0.26f, 0f, 0.45f, vivid = false)

    private fun best(light: Float, from: Float, to: Float, vivid: Boolean): Swatch? {
        val most = dominantSwatch?.population?.toFloat() ?: return null
        return swatches
            .filter { it.hsl[2] in from..to && (if (vivid) it.hsl[1] >= 0.35f else it.hsl[1] <= 0.4f) }
            .maxByOrNull {
                3f * (1f - abs(it.hsl[1] - if (vivid) 1f else 0.3f)) +
                    6f * (1f - abs(it.hsl[2] - light)) + it.population / most
            }
    }

    class Builder(private val bitmap: Bitmap) {
        fun clearFilters() = this
        fun maximumColorCount(@Suppress("UNUSED_PARAMETER") count: Int) = this

        fun generate(): Palette {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val swatches = pixels.asSequence()
                .filter { it ushr 24 >= 128 }
                .groupBy { it and 0xF0F0F0 }
                .values
                .map { group ->
                    val r = group.sumOf { it shr 16 and 255 } / group.size
                    val g = group.sumOf { it shr 8 and 255 } / group.size
                    val b = group.sumOf { it and 255 } / group.size
                    Swatch((0xFF shl 24) or (r shl 16) or (g shl 8) or b, group.size)
                }
            return Palette(swatches)
        }
    }

    companion object {
        fun from(bitmap: Bitmap) = Builder(bitmap)

        private fun hslOf(rgb: Int): FloatArray {
            val r = (rgb shr 16 and 255) / 255f
            val g = (rgb shr 8 and 255) / 255f
            val b = (rgb and 255) / 255f
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val light = (max + min) / 2f
            val spread = max - min
            if (spread == 0f) return floatArrayOf(0f, 0f, light)
            val hue = 60f * when (max) {
                r -> ((g - b) / spread).mod(6f)
                g -> (b - r) / spread + 2f
                else -> (r - g) / spread + 4f
            }
            return floatArrayOf(hue, spread / (1f - abs(2f * light - 1f)), light)
        }
    }
}

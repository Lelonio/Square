package android.graphics

/** Just enough of android.graphics for the files shared with the phone app. */
object Color {
    const val BLACK = -0x1000000
    const val WHITE = -1

    @JvmStatic
    fun argb(alpha: Int, red: Int, green: Int, blue: Int) = (alpha shl 24) or (red shl 16) or (green shl 8) or blue

    @JvmStatic
    fun rgb(red: Int, green: Int, blue: Int) = argb(255, red, green, blue)
    @JvmStatic
    fun red(color: Int) = color shr 16 and 0xFF
    @JvmStatic
    fun green(color: Int) = color shr 8 and 0xFF
    @JvmStatic
    fun blue(color: Int) = color and 0xFF

    @JvmStatic
    fun colorToHSV(color: Int, hsv: FloatArray) {
        java.awt.Color.RGBtoHSB(color shr 16 and 0xFF, color shr 8 and 0xFF, color and 0xFF, hsv)
        hsv[0] *= 360f
    }

    @JvmStatic
    fun parseColor(text: String): Int {
        require(text.startsWith("#")) { "Unknown color" }
        val value = text.drop(1).toLong(16)
        return (if (text.length == 7) value or 0xFF000000 else value).toInt()
    }

    @JvmStatic
    fun RGBToHSV(red: Int, green: Int, blue: Int, hsv: FloatArray) =
        colorToHSV((red shl 16) or (green shl 8) or blue, hsv)

    @JvmStatic
    fun HSVToColor(hsv: FloatArray): Int = java.awt.Color.HSBtoRGB(hsv[0] / 360f, hsv[1], hsv[2])
}

/** Where a shader's picture is placed; Android's matrix, as much of it as the app uses. */
class Matrix {
    enum class ScaleToFit { FILL }

    private var sx = 1f
    private var sy = 1f
    private var tx = 0f
    private var ty = 0f
    private var degrees = 0f
    private var px = 0f
    private var py = 0f

    fun setScale(x: Float, y: Float) {
        sx = x; sy = y; tx = 0f; ty = 0f; degrees = 0f
    }

    fun postTranslate(dx: Float, dy: Float) {
        tx += dx; ty += dy
    }

    fun setRotate(degrees: Float, px: Float, py: Float) {
        setScale(1f, 1f)
        this.degrees = degrees; this.px = px; this.py = py
    }

    fun setRectToRect(from: RectF, to: RectF, @Suppress("UNUSED_PARAMETER") fit: ScaleToFit) {
        setScale((to.right - to.left) / (from.right - from.left), (to.bottom - to.top) / (from.bottom - from.top))
        postTranslate(to.left - from.left * sx, to.top - from.top * sy)
    }

    internal val skia: org.jetbrains.skia.Matrix33
        get() = if (degrees == 0f) {
            org.jetbrains.skia.Matrix33(sx, 0f, tx, 0f, sy, ty, 0f, 0f, 1f)
        } else {
            org.jetbrains.skia.Matrix33.makeRotate(degrees, px, py)
        }
}

/** A Skia shader cannot be moved once made, so it is made again when its matrix changes. */
open class Shader(private val make: (org.jetbrains.skia.Matrix33?) -> org.jetbrains.skia.Shader) {
    enum class TileMode { CLAMP, MIRROR, DECAL }

    var skia: org.jetbrains.skia.Shader = make(null)
        private set

    fun setLocalMatrix(matrix: Matrix) {
        skia = make(matrix.skia)
    }
}

internal val Shader.TileMode.skiaTile
    get() = when (this) {
        Shader.TileMode.CLAMP -> org.jetbrains.skia.FilterTileMode.CLAMP
        Shader.TileMode.MIRROR -> org.jetbrains.skia.FilterTileMode.MIRROR
        Shader.TileMode.DECAL -> org.jetbrains.skia.FilterTileMode.DECAL
    }

private fun gradient(tile: Shader.TileMode, matrix: org.jetbrains.skia.Matrix33?) =
    org.jetbrains.skia.GradientStyle(tile.skiaTile, true, matrix)

class RadialGradient(x: Float, y: Float, radius: Float, colors: IntArray, stops: FloatArray, tile: Shader.TileMode) :
    Shader({ org.jetbrains.skia.Shader.makeRadialGradient(x, y, radius, colors, stops, gradient(tile, it)) })

class LinearGradient(x0: Float, y0: Float, x1: Float, y1: Float, colors: IntArray, stops: FloatArray?, tile: Shader.TileMode) :
    Shader({ org.jetbrains.skia.Shader.makeLinearGradient(x0, y0, x1, y1, colors, stops, gradient(tile, it)) })

class SweepGradient(x: Float, y: Float, colors: IntArray, stops: FloatArray?) :
    Shader({ org.jetbrains.skia.Shader.makeSweepGradient(x, y, 0f, 360f, colors, stops, gradient(Shader.TileMode.CLAMP, it)) })

class BitmapShader(bitmap: Bitmap, x: Shader.TileMode, y: Shader.TileMode) :
    Shader({ bitmap.skia.makeShader(x.skiaTile, y.skiaTile, it) })

/** Returns Skia's own shader, which is what Compose's ShaderBrush takes on a desktop. */
fun ComposeShader(under: Shader, over: Shader, mode: PorterDuff.Mode): org.jetbrains.skia.Shader =
    org.jetbrains.skia.Shader.makeBlend(mode.skia, under.skia, over.skia)

class PorterDuff {
    enum class Mode(val skia: org.jetbrains.skia.BlendMode) {
        ADD(org.jetbrains.skia.BlendMode.PLUS),
        DST_IN(org.jetbrains.skia.BlendMode.DST_IN),
        DST_OVER(org.jetbrains.skia.BlendMode.DST_OVER),
    }
}

class PorterDuffXfermode(val mode: PorterDuff.Mode)

class BlurMaskFilter(radius: Float, blur: Blur) {
    enum class Blur { NORMAL }

    val skia = org.jetbrains.skia.MaskFilter.makeBlur(org.jetbrains.skia.FilterBlurMode.NORMAL, radius * 0.57735f + 0.5f)
}

class Paint(@Suppress("UNUSED_PARAMETER") flags: Int = 0) {
    var shader: Shader? = null
    var xfermode: PorterDuffXfermode? = null
    var maskFilter: BlurMaskFilter? = null
    var alpha = 255

    companion object {
        const val ANTI_ALIAS_FLAG = 1
        const val FILTER_BITMAP_FLAG = 2
    }
}

/** Android's blur radius as Skia's sigma. */
internal fun sigma(radius: Float) = radius * 0.57735f + 0.5f

enum class BlendMode { PLUS }

class ColorMatrix(val values: FloatArray)

class ColorMatrixColorFilter(values: FloatArray) {
    constructor(matrix: ColorMatrix) : this(matrix.values)

    // Android counts the offset column in 0..255, Skia in 0..1.
    val skia = org.jetbrains.skia.ColorFilter.makeMatrix(
        org.jetbrains.skia.ColorMatrix(*FloatArray(20) { if (it % 5 == 4) values[it] / 255f else values[it] }),
    )
}

class RuntimeShader(val builder: org.jetbrains.skia.RuntimeShaderBuilder) {
    constructor(source: String) :
        this(org.jetbrains.skia.RuntimeShaderBuilder(org.jetbrains.skia.RuntimeEffect.makeForShader(source)))

    fun setFloatUniform(name: String, a: Float) = builder.uniform(name, a)
    fun setFloatUniform(name: String, a: Float, b: Float) = builder.uniform(name, a, b)
    fun setFloatUniform(name: String, a: Float, b: Float, c: Float) = builder.uniform(name, a, b, c)
    fun setFloatUniform(name: String, a: Float, b: Float, c: Float, d: Float) = builder.uniform(name, a, b, c, d)
    fun setFloatUniform(name: String, values: FloatArray) = builder.uniform(name, values)
}

class RenderEffect(val skia: org.jetbrains.skia.ImageFilter) {
    companion object {
        private fun mode(tile: Shader.TileMode) = when (tile) {
            Shader.TileMode.CLAMP -> org.jetbrains.skia.FilterTileMode.CLAMP
            Shader.TileMode.MIRROR -> org.jetbrains.skia.FilterTileMode.MIRROR
            Shader.TileMode.DECAL -> org.jetbrains.skia.FilterTileMode.DECAL
        }

        @JvmStatic
        fun createBlurEffect(x: Float, y: Float, tile: Shader.TileMode) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeBlur(sigma(x), sigma(y), mode(tile)))

        @JvmStatic
        fun createBlurEffect(x: Float, y: Float, input: RenderEffect, tile: Shader.TileMode) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeBlur(sigma(x), sigma(y), mode(tile), input.skia))

        @JvmStatic
        fun createColorFilterEffect(filter: ColorMatrixColorFilter) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeColorFilter(filter.skia, null, null))

        @JvmStatic
        fun createColorFilterEffect(filter: ColorMatrixColorFilter, input: RenderEffect) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeColorFilter(filter.skia, input.skia, null))

        @JvmStatic
        fun createChainEffect(outer: RenderEffect, inner: RenderEffect) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeCompose(outer.skia, inner.skia))

        @JvmStatic
        fun createRuntimeShaderEffect(shader: RuntimeShader, uniform: String) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeRuntimeShader(shader.builder, uniform, null))

        @Suppress("UNUSED_PARAMETER")
        @JvmStatic
        fun createBlendModeEffect(background: RenderEffect, foreground: RenderEffect, mode: BlendMode) =
            RenderEffect(
                org.jetbrains.skia.ImageFilter.makeBlend(
                    org.jetbrains.skia.BlendMode.PLUS, background.skia, foreground.skia, null,
                ),
            )
    }
}

class RectF(val left: Float, val top: Float, val right: Float, val bottom: Float)

class Path {
    enum class Direction { CW }
}

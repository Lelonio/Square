package android.graphics

/** Just enough of android.graphics for the files shared with the phone app. */
object Color {
    fun colorToHSV(color: Int, hsv: FloatArray) {
        java.awt.Color.RGBtoHSB(color shr 16 and 0xFF, color shr 8 and 0xFF, color and 0xFF, hsv)
        hsv[0] *= 360f
    }

    fun parseColor(text: String): Int {
        require(text.startsWith("#")) { "Unknown color" }
        val value = text.drop(1).toLong(16)
        return (if (text.length == 7) value or 0xFF000000 else value).toInt()
    }

    fun RGBToHSV(red: Int, green: Int, blue: Int, hsv: FloatArray) =
        colorToHSV((red shl 16) or (green shl 8) or blue, hsv)

    fun HSVToColor(hsv: FloatArray): Int = java.awt.Color.HSBtoRGB(hsv[0] / 360f, hsv[1], hsv[2])
}

open class Shader(val skia: org.jetbrains.skia.Shader) {
    enum class TileMode { CLAMP, MIRROR, DECAL }
}

class RadialGradient(x: Float, y: Float, radius: Float, colors: IntArray, stops: FloatArray, tile: Shader.TileMode) :
    Shader(org.jetbrains.skia.Shader.makeRadialGradient(x, y, radius, colors, stops))

class PorterDuff {
    enum class Mode { ADD }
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

    companion object {
        const val ANTI_ALIAS_FLAG = 1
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

        fun createBlurEffect(x: Float, y: Float, tile: Shader.TileMode) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeBlur(sigma(x), sigma(y), mode(tile)))

        fun createBlurEffect(x: Float, y: Float, input: RenderEffect, tile: Shader.TileMode) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeBlur(sigma(x), sigma(y), mode(tile), input.skia))

        fun createColorFilterEffect(filter: ColorMatrixColorFilter) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeColorFilter(filter.skia, null, null))

        fun createColorFilterEffect(filter: ColorMatrixColorFilter, input: RenderEffect) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeColorFilter(filter.skia, input.skia, null))

        fun createChainEffect(outer: RenderEffect, inner: RenderEffect) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeCompose(outer.skia, inner.skia))

        fun createRuntimeShaderEffect(shader: RuntimeShader, uniform: String) =
            RenderEffect(org.jetbrains.skia.ImageFilter.makeRuntimeShader(shader.builder, uniform, null))

        @Suppress("UNUSED_PARAMETER")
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

package coil.size

enum class Scale { FILL, FIT }

sealed interface Dimension {
    data class Pixels(val px: Int) : Dimension
    data object Undefined : Dimension
}

fun Dimension.pxOrElse(fallback: () -> Int): Int = if (this is Dimension.Pixels) px else fallback()

data class Size(val width: Dimension, val height: Dimension) {
    constructor(width: Int, height: Int) : this(Dimension.Pixels(width), Dimension.Pixels(height))

    companion object {
        val ORIGINAL = Size(Dimension.Undefined, Dimension.Undefined)
    }
}

package dev.lelonio.square.ui.player

/** A PC has no camera to scan a Jam's code with. */
internal object NoScanner {
    class Code(val rawValue: String)

    fun startScan() = this
    fun addOnSuccessListener(found: (Code) -> Unit) = this
}

internal fun org.jetbrains.skia.Canvas.drawRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    paint: android.graphics.Paint,
) {
    val skia = org.jetbrains.skia.Paint()
    skia.shader = paint.shader?.skia
    skia.alpha = paint.alpha
    paint.xfermode?.let { skia.blendMode = it.mode.skia }
    drawRect(org.jetbrains.skia.Rect.makeLTRB(left, top, right, bottom), skia)
}

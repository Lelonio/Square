package dev.lelonio.square.ui.glass

/** The one Android drawing call the glass makes: a soft additive glow. */
fun org.jetbrains.skia.Canvas.drawCircle(x: Float, y: Float, radius: Float, paint: android.graphics.Paint) {
    val skia = org.jetbrains.skia.Paint()
    skia.isAntiAlias = true
    skia.shader = paint.shader?.skia
    skia.blendMode = if (paint.xfermode != null) org.jetbrains.skia.BlendMode.PLUS else org.jetbrains.skia.BlendMode.SRC_OVER
    paint.maskFilter?.let { skia.maskFilter = it.skia }
    drawCircle(x, y, radius, skia)
}

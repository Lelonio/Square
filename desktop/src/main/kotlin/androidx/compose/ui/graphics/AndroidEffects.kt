package androidx.compose.ui.graphics

/** The Android conversions the shared glass code calls, onto Skia. */
fun android.graphics.RenderEffect.asComposeRenderEffect(): RenderEffect = skia.asComposeRenderEffect()

fun ImageBitmap.asAndroidBitmap(): android.graphics.Bitmap = android.graphics.Bitmap(asSkiaBitmap())

fun android.graphics.Bitmap.asImageBitmap(): ImageBitmap = skia.asComposeImageBitmap()

class AndroidPathView(private val path: Path) {
    fun arcTo(oval: android.graphics.RectF, startAngle: Float, sweepAngle: Float) {
        path.arcTo(
            androidx.compose.ui.geometry.Rect(oval.left, oval.top, oval.right, oval.bottom),
            startAngle, sweepAngle, false,
        )
    }

    @Suppress("UNUSED_PARAMETER")
    fun addCircle(x: Float, y: Float, radius: Float, direction: android.graphics.Path.Direction) {
        path.addOval(androidx.compose.ui.geometry.Rect(x - radius, y - radius, x + radius, y + radius))
    }
}

fun Path.asAndroidPath() = AndroidPathView(this)

package dev.lelonio.square.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope

/** Animated covers are video; the still cover stays on Windows. */
@Composable
fun MotionCover(
    url: String,
    modifier: Modifier = Modifier,
    onFrame: ((android.graphics.Bitmap) -> Unit)? = null,
    playing: Boolean = true,
) = Unit

internal suspend fun android.view.TextureView.copyFrame(width: Int, height: Int): android.graphics.Bitmap? = null

internal object DrawnCover {
    class Factory

    fun draw(url: String, canvas: Any, side: Float): Boolean = false
}

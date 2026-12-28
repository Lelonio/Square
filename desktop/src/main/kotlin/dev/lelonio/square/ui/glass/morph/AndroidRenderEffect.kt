package dev.lelonio.square.ui.glass.morph


/** A member of Compose's RenderEffect on Android; here, the same Skia filter under that name. */
fun androidx.compose.ui.graphics.RenderEffect.asAndroidRenderEffect(): android.graphics.RenderEffect =
    android.graphics.RenderEffect(asSkiaImageFilter())

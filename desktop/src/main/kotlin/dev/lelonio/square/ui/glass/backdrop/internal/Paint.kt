package dev.lelonio.square.ui.glass.backdrop.internal

import androidx.compose.ui.graphics.Paint
import dev.lelonio.square.ui.glass.backdrop.RuntimeShader
import dev.lelonio.square.ui.glass.backdrop.asComposeShader
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.MaskFilter

internal fun Paint.blur(radius: Float) {
    // Android's own conversion from a blur radius to a sigma.
    asFrameworkPaint().maskFilter =
        if (radius > 0f) MaskFilter.makeBlur(FilterBlurMode.NORMAL, radius * 0.57735f + 0.5f) else null
}

internal fun Paint.setRuntimeShader(runtimeShader: RuntimeShader?) {
    asFrameworkPaint().shader = runtimeShader?.asComposeShader()
}

package androidx.compose.ui.platform

import androidx.compose.runtime.staticCompositionLocalOf

private val application = dev.lelonio.square.SquareApplication()

val LocalContext = staticCompositionLocalOf<android.content.Context> { application }

class View {
    val isInEditMode = true
    val context: android.content.Context get() = application
}

val LocalView = staticCompositionLocalOf { View() }

val LocalConfiguration = staticCompositionLocalOf { android.content.res.Configuration() }

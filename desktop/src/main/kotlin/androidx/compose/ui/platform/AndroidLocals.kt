package androidx.compose.ui.platform

import androidx.compose.runtime.staticCompositionLocalOf

private val application by lazy { dev.lelonio.square.SquareApplication() }

val LocalContext = staticCompositionLocalOf<android.content.Context> { application }

val LocalView = staticCompositionLocalOf { android.view.View(application) }

val LocalConfiguration = staticCompositionLocalOf { android.content.res.Configuration() }

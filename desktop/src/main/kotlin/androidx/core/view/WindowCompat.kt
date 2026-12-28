package androidx.core.view

/** There are no system bars to recolour on a PC. */
class Insets {
    var isAppearanceLightStatusBars = false
    var isAppearanceLightNavigationBars = false
}

object WindowCompat {
    @Suppress("UNUSED_PARAMETER")
    fun getInsetsController(window: Any, view: Any) = Insets()
}

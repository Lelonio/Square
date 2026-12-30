package dev.lelonio.square.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import dev.lelonio.square.R

/**
 * The app's own face: Spotify Mix UI, the interface face Mystify sets its
 * whole window in (`themes::FONT` in the Mystify sources). Two static cuts —
 * regular and bold — rather than a variable file; Compose resolves every
 * weight the typography asks for to the nearer of the two.
 */
val MixUi = FontFamily(
    Font(R.font.spotify_mix_ui_regular, weight = FontWeight.Normal),
    Font(R.font.spotify_mix_ui_bold, weight = FontWeight.Bold),
)

/**
 * The display cut of the same family, `themes::TITLE_FONT` in Mystify: what
 * a page's headline is set in. Bold and extrabold, matching the two title
 * weights the interface uses.
 */
val MixUiTitle = FontFamily(
    Font(R.font.spotify_mix_ui_title_bold, weight = FontWeight.Bold),
    Font(R.font.spotify_mix_ui_title_extrabold, weight = FontWeight.ExtraBold),
)

/**
 * [content] with the system font scale held at [max] at most.
 *
 * For chrome of a fixed height: the tab bar and the mini player keep their size
 * whatever the font setting, so text there that grew with it was cut off. Like
 * iOS's tab bar, it follows the setting a little way and then stops.
 */
@androidx.compose.runtime.Composable
fun CappedFontScale(max: Float = 1.15f, content: @androidx.compose.runtime.Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    if (density.fontScale <= max) {
        content()
    } else {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density.density, max),
            content = content,
        )
    }
}

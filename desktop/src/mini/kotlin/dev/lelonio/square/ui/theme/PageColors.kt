// The part of the phone app's ArtworkColor.kt that reads no Android bitmap.
package dev.lelonio.square.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext

/**
 * The ink a surface needs, given the colour it is actually sitting on.
 *
 * Two different things decide ink in this app, and conflating them is what put
 * white letters on a pale pink page. The app's own chrome — bars, sheets, the
 * pages made of shelves — follows the system's setting. A record's page and the
 * player do not: those are the colour of the artwork, chosen by the catalogue
 * or read off the picture, and that colour is as dark as it is whichever way
 * the phone is set. What can be read on it is decided by it, not by the phone.
 */
fun inkOn(ground: Color): Color =
    if (ground.luminance() > 0.42f) Color(0xFF15161A) else Color(0xFFF7F8FA)

/**
 * An ink that overrides the theme's, for the surfaces that own their colour.
 *
 * Provided by a record's page and by the player, read by [Ink] — so every
 * caller that already asks for the app's ink gets the right one on those
 * screens without knowing anything about them.
 */
val LocalInkOverride = androidx.compose.runtime.compositionLocalOf<Color?> { null }

/** Which way this app's colours are being taken; see SquareTheme. */
@Composable
fun lightPage(): Boolean = LocalLightTheme.current

/**
 * What a scrim is made of on this side of the app.
 *
 * A scrim exists to put distance between a picture and the text over it, and
 * which way that distance goes depends on the ink: black under light ink, white
 * under dark. The same gradient with this colour in it works both ways round.
 */
@Composable
fun scrimColor(): Color {
    // The ink a page has set for itself before the theme's. The player's is
    // light whatever the phone's theme, and read from the theme its scrim was
    // white on a light phone: a black cover ended in a grey wash under the
    // controls, a third of the way to white.
    val ink = LocalInkOverride.current
    val lightPaper = if (ink != null) ink.luminance() < 0.5f else lightPage()
    return if (lightPaper) Color.White else Color.Black
}

/** The colour every page's own colour is mixed towards. */
@Composable
fun pageGround(): Color = when {
    lightPage() -> PageCeiling
    LocalPureBlack.current -> Color.Black
    else -> PageFloor
}

/** The listener's pure black for the dark pages; see PreferencesStore.pureBlack. */
val LocalPureBlack = androidx.compose.runtime.staticCompositionLocalOf { false }

val PageFloor = Color(0xFF0A0A0C)
val PageCeiling = Color(0xFFF1F1F5)

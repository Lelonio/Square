package dev.lelonio.square.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import dev.lelonio.square.data.SpotifyWrapped

/** The year's Wrapped is drawn by an Android animation library, so it is not on Windows yet. */
@Composable
fun WrappedStories(stories: List<SpotifyWrapped.Story>, onPlay: (SpotifyWrapped.Song) -> Unit, onDismiss: () -> Unit) = Unit

@Composable
internal fun WrappedBackground(animation: SpotifyWrapped.Animation, modifier: Modifier = Modifier, squeeze: Boolean = false) = Unit

internal fun wrappedFont(weight: Int, width: Int): FontFamily = FontFamily.Default

internal suspend fun wrappedLoaded(animation: SpotifyWrapped.Animation): Boolean = false

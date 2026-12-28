package dev.lelonio.square.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** Spotify's looping video behind the player; not drawn on Windows, so the cover stays. */
@Composable
fun CanvasSurface(
    url: String,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    onFirstFrame: () -> Unit = {},
    onTone: (List<Color>) -> Unit = {},
) = Unit

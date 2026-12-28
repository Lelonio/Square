package dev.lelonio.square.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.media3.common.Player

/** Video is not shown on Windows, so this never has anything to fill the screen with. */
@Composable
fun FullScreenVideo(
    player: Player,
    attachKey: Any?,
    state: PlaybackState,
    positionMs: State<Long>,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSwitchToSong: (() -> Unit)? = null,
) = Unit

fun lockVideoOrientation(context: android.content.Context, landscape: Boolean?) = Unit

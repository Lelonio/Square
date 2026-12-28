package dev.lelonio.square.playback

/** Windows mixes every program's sound, so nothing has to give way to anything. */
class AudioFocusController(
    context: android.content.Context,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDuck: (ducked: Boolean) -> Unit,
    pauseOnLoss: () -> Boolean = { true },
) {
    fun requestFocus(): Boolean = true
    fun abandonFocus() = Unit
    fun release() = Unit
}

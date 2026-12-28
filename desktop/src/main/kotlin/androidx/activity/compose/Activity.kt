package androidx.activity.compose

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * The phone's Back, which Escape and the mouse's back button stand for here.
 * As on Android, the screen that registered last and is enabled gets it.
 */
object Back {
    internal class Handler(val enabled: () -> Boolean, val run: () -> Unit)

    internal val handlers = mutableListOf<Handler>()

    fun press(): Boolean {
        val handler = handlers.lastOrNull { it.enabled() } ?: return false
        handler.run()
        return true
    }
}

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val on by rememberUpdatedState(enabled)
    val action by rememberUpdatedState(onBack)
    val handler = remember { Back.Handler({ on }, { action() }) }
    DisposableEffect(handler) {
        Back.handlers.add(handler)
        onDispose { Back.handlers.remove(handler) }
    }
}

/** Android's pickers and permission questions, asked with the computer's own dialogs. */
@Composable
fun <I, O> rememberLauncherForActivityResult(
    contract: ActivityResultContract<I, O>,
    onResult: (O) -> Unit,
): ActivityResultLauncher<I> {
    val result by rememberUpdatedState(onResult)
    return remember(contract) { ActivityResultLauncher { input -> contract.ask(input)?.let { result(it.value) } } }
}

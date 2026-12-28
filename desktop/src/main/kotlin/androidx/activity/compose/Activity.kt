package androidx.activity.compose

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable

/** Windows has no back button; screens close by their own buttons. */
@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) = Unit

/** Android's pickers and permission questions. None is wired up on Windows yet: launching does nothing. */
@Composable
fun <I, O> rememberLauncherForActivityResult(
    contract: ActivityResultContract<I, O>,
    onResult: (O) -> Unit,
): ActivityResultLauncher<I> = ActivityResultLauncher()

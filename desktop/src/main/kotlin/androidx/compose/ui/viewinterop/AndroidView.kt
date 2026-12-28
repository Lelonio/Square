package androidx.compose.ui.viewinterop

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The only Android views the app embeds show video, which the desktop does not draw. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun <T : android.view.View> AndroidView(factory: (android.content.Context) -> T, modifier: Modifier = Modifier) = Unit

package androidx.activity.compose

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.Flow

/** No back gesture on a PC. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun PredictiveBackHandler(enabled: Boolean = true, onBack: suspend (Flow<Any>) -> Unit) = Unit

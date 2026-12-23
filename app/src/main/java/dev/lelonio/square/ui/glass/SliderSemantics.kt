package dev.lelonio.square.ui.glass

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription

/**
 * What a slider drawn by hand is to a screen reader, which sees no thumb and
 * whose gestures reach no pointerInput: a slider, with its [label], what it
 * stands at, and a way to move it. Without this it was passed over.
 *
 * [set] is given the value asked for, as if a finger had been lifted there.
 */
fun Modifier.sliderSemantics(
    value: () -> Float,
    valueRange: ClosedFloatingPointRange<Float>,
    label: String? = null,
    /** The value in its own words; a percentage where there are none. */
    reading: (() -> String)? = null,
    set: (Float) -> Unit,
): Modifier = semantics {
    label?.let { contentDescription = it }
    reading?.let { stateDescription = it() }
    progressBarRangeInfo = ProgressBarRangeInfo(value().coerceIn(valueRange), valueRange)
    setProgress { wanted ->
        set(wanted.coerceIn(valueRange))
        true
    }
}

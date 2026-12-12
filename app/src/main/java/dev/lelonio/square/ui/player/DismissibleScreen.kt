package dev.lelonio.square.ui.player

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp

/**
 * Drag down on the cover to close the screen.
 *
 * Only on the cover. It used to be anywhere — the whole screen through the
 * pointer input, and the lyrics and the queue once scrolled to their top — and
 * a finger moving down over the controls, aiming for a button or the progress
 * bar, closed the player instead. The screen provides the gesture as
 * [LocalDismissDrag]; the cover (see [CoverGestures]) is what applies it.
 *
 * The screen follows the finger, by way of [LocalSheetDrag]: not by moving
 * anything here, which used to mean a second displacement on top of the sheet's
 * own, but by handing the drag to the one value the sheet is drawn from. Where
 * there is no such sheet, passing a threshold calls [onDismiss].
 */
@Composable
fun DismissibleScreen(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current

    val threshold = with(density) { DISMISS_THRESHOLD.toPx() }
    val dismiss by androidx.compose.runtime.rememberUpdatedState(onDismiss)
    val sheet by androidx.compose.runtime.rememberUpdatedState(LocalSheetDrag.current)

    // Plain vars in a remembered holder rather than state: nothing recomposes on
    // them, they only have to survive between drag events.
    val travel = remember { Travel() }
    val lock = remember { mutableStateOf(false) }

    fun reset() {
        travel.distance = 0f
        travel.fired = false
    }

    fun drag(amount: Float) {
        if (travel.fired || lock.value) return
        // Upward movement gives the accumulated distance back instead of going
        // negative, so a drag that wanders up and down does not close the player
        // on its total rather than its extent.
        travel.distance = (travel.distance + amount).coerceAtLeast(0f)
        if (travel.distance >= threshold) {
            travel.fired = true
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            dismiss()
        }
    }

    val dragToDismiss = remember {
        Modifier.pointerInput(Unit) {
            // Fed the distance added up rather than where the finger is: the
            // pane this sits on moves with the drag, so positions measured on
            // it would not say how fast the finger went.
            val velocity = VelocityTracker()
            var travelled = 0f
            var held: SheetDrag? = null

            fun letGo(speed: Float) {
                held?.release?.invoke(speed)
                held = null
                reset()
            }

            detectVerticalDragGestures(
                onDragStart = {
                    reset()
                    velocity.resetTracking()
                    travelled = 0f
                },
                onDragEnd = { letGo(velocity.calculateVelocity().y) },
                onDragCancel = { letGo(0f) },
            ) { change, amount ->
                change.consume()
                val target = sheet
                if (target == null) {
                    drag(amount)
                } else if (!lock.value) {
                    held = target
                    travelled += amount
                    velocity.addPosition(change.uptimeMillis, Offset(0f, travelled))
                    target.by(amount)
                }
            }
        }
    }

    Box(modifier) {
        CompositionLocalProvider(
            LocalDismissLock provides lock,
            LocalDismissDrag provides dragToDismiss,
        ) { content() }
    }
}

/** A sheet that can be pulled by hand. */
class SheetDrag(
    /** Moved by this many pixels, downwards positive. */
    val by: (Float) -> Unit,
    /** Let go at this speed, in pixels a second, downwards positive. */
    val release: (Float) -> Unit,
)

/** The sheet this screen is on, where it is on one that follows the finger. */
val LocalSheetDrag = staticCompositionLocalOf<SheetDrag?> { null }

/**
 * The drag that closes the screen, for the one place it belongs: the cover.
 * Nothing outside a [DismissibleScreen].
 */
val LocalDismissDrag = staticCompositionLocalOf<Modifier> { Modifier }

/**
 * Set by whatever inside takes a downward drag for its own, such as a queue row
 * being moved by its handle: while it holds, dragging down does not close.
 */
val LocalDismissLock = staticCompositionLocalOf<MutableState<Boolean>> { mutableStateOf(false) }

private class Travel {
    var distance = 0f
    var fired = false
}

private val DISMISS_THRESHOLD = 110.dp

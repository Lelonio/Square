/*
 * The touch of a popup menu: one capsule of light under the finger that slides
 * from row to row, a soft light that follows the finger itself, and a pane that
 * gives to a drag like a rubber band. Lifting on a row chooses it, lifting
 * anywhere else chooses nothing.
 */

package dev.lelonio.square.ui.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What one open menu knows of the finger on it. */
@Stable
internal class MenuTouch(private val scope: CoroutineScope) {
    private class Row(var at: LayoutCoordinates? = null, var choose: () -> Unit = {})

    private val rows = LinkedHashMap<Any, Row>()

    /** Whether the menu is open: closing, it takes no touch and chooses nothing. */
    var accepting = true

    /** The column the rows are in, which the highlight is drawn and the finger read on. */
    private var pane: LayoutCoordinates? = null

    private val light = Animatable(Rect.Zero, Rect.VectorConverter)
    private val lit = Animatable(0f)
    /** The light round the finger itself, and where the finger is. */
    private val glow = Animatable(0f)
    private var finger by mutableStateOf(Offset.Zero)
    private val dragX = Animatable(0f, visibilityThreshold = 0.5f)
    private val dragY = Animatable(0f, visibilityThreshold = 0.5f)
    private val stretchX = Animatable(1f, visibilityThreshold = 0.0005f)
    private val stretchY = Animatable(1f, visibilityThreshold = 0.0005f)

    /** How far the pane is pulled from its place, in pixels, and how much it is stretched. */
    val drag: Offset get() = Offset(dragX.value, dragY.value)
    val scaleX: Float get() = stretchX.value
    val scaleY: Float get() = stretchY.value

    fun place(key: Any, at: LayoutCoordinates, choose: () -> Unit) {
        rows.getOrPut(key) { Row() }.apply {
            this.at = at
            this.choose = choose
        }
    }

    fun remove(key: Any) {
        rows.remove(key)
    }

    private fun boundsOf(row: Row): Rect? {
        val pane = pane?.takeIf { it.isAttached } ?: return null
        val at = row.at?.takeIf { it.isAttached } ?: return null
        return pane.localBoundingBoxOf(at, clipBounds = false)
    }

    /** The row at [position] in the pane; [slack] closes the hairline gaps between rows. */
    private fun rowAt(position: Offset, slack: Float): Row? = rows.values.firstOrNull { row ->
        val bounds = boundsOf(row) ?: return@firstOrNull false
        position.x >= bounds.left - slack && position.x <= bounds.right + slack &&
            position.y >= bounds.top - slack && position.y < bounds.bottom + slack
    }

    private fun point(row: Row?) {
        val bounds = row?.let(::boundsOf)
        if (bounds == null) {
            scope.launch { lit.animateTo(0f, LightOut) }
            return
        }
        scope.launch {
            // It appears where the finger is, and glides only once it is there.
            if (lit.value < 0.02f) light.snapTo(bounds) else light.animateTo(bounds, LightMove)
        }
        scope.launch { lit.animateTo(1f, LightIn) }
    }

    private fun pull(offset: Offset, width: Float, height: Float, density: Float) {
        val reach = MAX_PULL_DP * density
        val headroom = maxStretch(width, height) - 1f
        val far = MAX_DEFORM_DP * density
        fun growth(by: Float) = 1f + headroom * (rubber(by, DEFORM_RATIO, far) / far)
        val across = abs(offset.x)
        val along = abs(offset.y)
        // Longer along the pull and narrower across it, keeping its area.
        val stretch = if (across + along <= 0f) {
            0f
        } else {
            val share = across / (across + along)
            share * ln(growth(across)) - (1f - share) * ln(growth(along))
        }
        scope.launch { dragX.animateTo(rubber(offset.x, PULL_RATIO, reach), Follow) }
        scope.launch { dragY.animateTo(rubber(offset.y, PULL_RATIO, reach), Follow) }
        scope.launch { stretchX.animateTo(exp(stretch), Follow) }
        scope.launch { stretchY.animateTo(exp(-stretch), Follow) }
    }

    private fun letGo() {
        point(null)
        scope.launch { glow.animateTo(0f, GlowOut) }
        scope.launch { dragX.animateTo(0f, HandUp) }
        scope.launch { dragY.animateTo(0f, HandUp) }
        scope.launch { stretchX.animateTo(1f, HandUp) }
        scope.launch { stretchY.animateTo(1f, HandUp) }
    }

    /**
     * Takes every touch on the pane and draws the lights in it. Put on the
     * column the rows are in, which may itself be moved by [drag], and which
     * has to be clipped to the pane.
     */
    fun Modifier.menuPane(highlight: Color): Modifier = this
        .onGloballyPositioned { pane = it }
        .pointerInput(this@MenuTouch) {
            val slack = 1.dp.toPx()
            awaitEachGesture {
                // Ahead of the rows, which keep their click for those who do
                // not use a finger.
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!accepting) return@awaitEachGesture
                down.consume()
                // The pane moves under the finger as it is pulled, so the pull is
                // measured where it would be had it stayed.
                val from = down.position + drag
                var under = rowAt(down.position, slack)
                var moved = false
                var lifted = false
                point(under)
                finger = down.position
                scope.launch { glow.animateTo(1f, GlowIn) }
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        val at = change.position
                        finger = at
                        val inside = at.x >= 0f && at.x <= size.width && at.y >= 0f && at.y <= size.height
                        val row = if (inside) rowAt(at, slack) else null
                        if (!change.pressed) {
                            under = row
                            lifted = true
                            break
                        }
                        if (row !== under) {
                            under = row
                            point(row)
                        }
                        val offset = at + drag - from
                        moved = moved || abs(offset.x) >= DEAD_ZONE_PX || abs(offset.y) >= DEAD_ZONE_PX
                        if (moved) pull(offset, size.width.toFloat(), size.height.toFloat(), density)
                    }
                } finally {
                    letGo()
                }
                if (lifted && accepting) under?.choose?.invoke()
            }
        }
        .drawWithContent {
            if (lit.value > 0.001f) {
                val rect = light.value
                drawRoundRect(
                    color = highlight.copy(alpha = highlight.alpha * lit.value.coerceIn(0f, 1f)),
                    topLeft = rect.topLeft,
                    size = rect.size,
                    cornerRadius = CornerRadius(rect.height / 2f),
                )
            }
            drawContent()
            drawGlow(finger, glow.value)
        }
}

/**
 * A wide soft light round [at], [strength] from 0 to 1. Always white: an overlay
 * raises the contrast of what is under the finger, from Android 10 on, and a
 * little plain white on top shows it on black too.
 */
private fun DrawScope.drawGlow(at: Offset, strength: Float) {
    if (strength <= 0f) return
    val radius = GLOW_RADIUS_DP.dp.toPx()
    fun light(peak: Float, mode: BlendMode) = drawCircle(
        brush = Brush.radialGradient(
            0f to Color.White.copy(alpha = peak),
            0.25f to Color.White.copy(alpha = peak * 0.815f),
            0.5f to Color.White.copy(alpha = peak * 0.45f),
            0.7f to Color.White.copy(alpha = peak * 0.21f),
            1f to Color.Transparent,
            center = at,
            radius = radius,
        ),
        radius = radius,
        center = at,
        blendMode = mode,
    )
    if (Build.VERSION.SDK_INT >= 29) {
        light((GLOW * 2.4f * strength).coerceIn(0f, 1f), BlendMode.Overlay)
        light((GLOW * 0.5f * strength).coerceIn(0f, 1f), BlendMode.SrcOver)
    } else {
        light((GLOW * strength).coerceIn(0f, 1f), BlendMode.SrcOver)
    }
}

internal val LocalMenuTouch = compositionLocalOf<MenuTouch?> { null }

@Composable
internal fun rememberMenuTouch(): MenuTouch {
    val scope = rememberCoroutineScope()
    return remember { MenuTouch(scope) }
}

/** Makes this a row the finger can slide onto, where it is in a menu. */
@Composable
internal fun Modifier.menuRow(enabled: Boolean, choose: () -> Unit): Modifier {
    val touch = LocalMenuTouch.current ?: return this
    val key = remember { Any() }
    val current = rememberUpdatedState(choose)
    DisposableEffect(touch, enabled) {
        onDispose { touch.remove(key) }
    }
    return if (enabled) {
        onGloballyPositioned { at -> touch.place(key, at) { current.value() } }
    } else {
        this
    }
}

/** `max * (1 - 1 / (ratio * |x| / max + 1))`, signed like [x]. */
private fun rubber(x: Float, ratio: Float, max: Float): Float =
    if (max <= 0f) 0f else sign(x) * max * (1f - 1f / (abs(x) * ratio / max + 1f))

/** The most a pane of this size may be stretched: less the bigger and the longer it is. */
private fun maxStretch(width: Float, height: Float): Float {
    val area = width * height
    if (area <= SMALL_AREA) return MAX_STRETCH
    val long = max(width, height)
    val short = max(1f, min(width, height))
    val less = min(1f, 0.35f * ln(area / SMALL_AREA) + 0.015f * (long / short - 1f))
    return max(MIN_STRETCH, MAX_STRETCH + (MIN_STRETCH - MAX_STRETCH) * less)
}

// A spring of a given bounce and period: damping 1 - bounce, stiffness (2π / period)².
private val LightIn = spring<Float>(dampingRatio = 1f, stiffness = 439f)
private val LightOut = spring<Float>(dampingRatio = 1f, stiffness = 1366f)
private val LightMove = spring<Rect>(dampingRatio = 1f, stiffness = 1755f)
private val GlowIn = tween<Float>(110)
private val GlowOut = tween<Float>(480)
private val Follow = spring<Float>(dampingRatio = 0.85f, stiffness = 1755f)
private val HandUp = spring<Float>(dampingRatio = 0.35f, stiffness = 195f)

private const val GLOW = 0.11f
private const val GLOW_RADIUS_DP = 180
private const val DEAD_ZONE_PX = 5f
private const val PULL_RATIO = 0.05f
private const val MAX_PULL_DP = 28f
private const val DEFORM_RATIO = 0.55f
private const val MAX_DEFORM_DP = 150f
private const val MAX_STRETCH = 1.2f
private const val MIN_STRETCH = 1.03f
private const val SMALL_AREA = 38416f

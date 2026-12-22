package dev.lelonio.square.ui.settings

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

/*
 * A page of the settings as a window that opens out of its tile.
 *
 * Where the window stands is one number, moved on frame by frame. So it can be
 * turned round at any moment: it takes up the other movement at the place where
 * that movement passes through where it is now, and goes on at that movement's
 * own speed.
 *
 * The curves are from frames of such a window, taken at 90 a second. Opening,
 * the sides and the top run ahead and the bottom follows. Closing, the bottom
 * runs far ahead and goes a little past the tile's, and once the window is there
 * its top and left side do the same, slowly and by less.
 */
private const val OPEN_MS = 400f
private const val HEIGHT_MS = 380f
private const val CLOSE_MS = 380f
private val OpenEasing = CubicBezierEasing(0.2f, 0.3f, 0.15f, 1f)
private val OpenHeightEasing = CubicBezierEasing(0.2f, 0f, 0.1f, 0.9f)
private val CloseEasing = CubicBezierEasing(0.3f, 0.4f, 0.3f, 1f)

/** How long after its way is done the window still settles, closing. */
private const val SETTLE_MS = 230f

/** How far past the tile the bottom, the top and the left side go, as shares of the screen. */
private const val BOTTOM_PAST = 0.0052f
private const val TOP_PAST = 0.0028f
private const val LEFT_PAST = 0.0023f

/** Where the bottom edge is on its way closing: milliseconds, then 0 to 1. */
private val CloseBottom = floatArrayOf(
    0f, 0f, 16f, 0.06f, 27f, 0.12f, 49f, 0.44f, 60f, 0.52f, 72f, 0.66f, 83f, 0.73f,
    94f, 0.78f, 105f, 0.88f, 116f, 0.91f, 127f, 0.94f, 138f, 0.96f, 150f, 0.985f, 161f, 1f,
)

private fun along(table: FloatArray, at: Float): Float {
    var i = 2
    while (i < table.size) {
        if (at <= table[i]) {
            return lerp(table[i - 1], table[i + 1], (at - table[i - 2]) / (table[i] - table[i - 2]))
        }
        i += 2
    }
    return table.last()
}

/** A soft swell from nothing at [from] to 1 at [top] and back to nothing at [to]. */
private fun swell(at: Float, from: Float, top: Float, to: Float): Float {
    if (at <= from || at >= to) return 0f
    val part = if (at < top) (at - from) / (top - from) else (to - at) / (to - top)
    return part * part * (3f - 2f * part)
}

/** How long the shape takes to go over from one movement's to the other's once it is turned round. */
private const val TURN_MS = 90f

/** The most one frame may count for, so a slow one does not make the window jump ahead. */
private const val LONGEST_FRAME_MS = 24f

/** When along [curve] it has come [value] of its way, both 0 to 1. */
private fun whenAt(curve: Easing, value: Float): Float {
    if (value <= 0f) return 0f
    if (value >= 1f) return 1f
    var low = 0f
    var high = 1f
    repeat(24) {
        val middle = (low + high) / 2f
        if (curve.transform(middle) < value) low = middle else high = middle
    }
    return (low + high) / 2f
}

@Stable
internal class WindowMotion(open: Boolean) {
    /** How far from the tile to the whole screen, 0 to 1. */
    var across by mutableFloatStateOf(if (open) 1f else 0f)
        private set

    /** 0 while the shape is that of opening, 1 that of closing. */
    private var closing by mutableFloatStateOf(0f)

    /** Milliseconds of settling gone by since a closing window got to its tile. */
    private var settled by mutableFloatStateOf(0f)

    val whole: Boolean get() = across >= 1f && closing <= 0f

    /** Moves on from wherever it stands to one end, and returns there. */
    suspend fun run(opening: Boolean) {
        if (across <= 0f) {
            closing = 0f
            settled = 0f
        }
        val length = if (opening) OPEN_MS else CLOSE_MS + SETTLE_MS
        var time = if (opening) OPEN_MS * whenAt(OpenEasing, across) else closeTime
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val passed = ((now - last) / 1_000_000f).coerceIn(0f, LONGEST_FRAME_MS)
            last = now
            time = (time + passed).coerceAtMost(length)
            across = if (opening) {
                if (time >= OPEN_MS) 1f else OpenEasing.transform(time / OPEN_MS)
            } else {
                if (time >= CLOSE_MS) 0f else 1f - CloseEasing.transform(time / CLOSE_MS)
            }
            settled = if (opening) (settled - passed * 4f).coerceAtLeast(0f) else (time - CLOSE_MS).coerceAtLeast(0f)
            closing = (closing + if (opening) -passed / TURN_MS else passed / TURN_MS).coerceIn(0f, 1f)
            if (time >= length && (!opening || closing <= 0f)) return
        }
    }

    private val openTime get() = OPEN_MS * whenAt(OpenEasing, across)
    private val closeTime get() = if (across <= 0f) CLOSE_MS + settled else CLOSE_MS * whenAt(CloseEasing, 1f - across)

    /** [toward] is which way the tile's window goes past it: -1 to 1 across and down. */
    fun rect(tile: Rect, size: Size, toward: Offset): Rect {
        val time = closeTime
        val late = closing * swell(time, 370f, 435f, 610f)
        val across0 = size.width * LEFT_PAST * late
        val down0 = size.height * TOP_PAST * late
        // The edge behind, seen the way it goes, is the one that moves.
        val top = lerp(tile.top, 0f, across) + down0 * toward.y.coerceAtLeast(0f)
        val left = lerp(tile.left, 0f, across) + across0 * toward.x.coerceAtLeast(0f)
        val opening = tile.top * (1f - across) +
            lerp(tile.height, size.height, OpenHeightEasing.transform((openTime / HEIGHT_MS).coerceIn(0f, 1f)))
        val shutting = lerp(size.height, tile.bottom, along(CloseBottom, time)) -
            size.height * BOTTOM_PAST * swell(time, 161f, 202f, 265f)
        val right = lerp(tile.right, size.width, across) + across0 * toward.x.coerceAtMost(0f)
        val bottom = lerp(opening, shutting, closing) + down0 * toward.y.coerceAtMost(0f)
        return Rect(left, top, right, bottom)
    }

    /** How much of the page is there: it comes up at once, and goes once the tile covers it. */
    fun pageAlpha(): Float = lerp(
        ((openTime - 15f) / 75f).coerceIn(0f, 1f),
        if (closeTime < 190f) 1f else 0f,
        closing,
    )

    /** How much of the tile lies over the page. */
    fun tileAlpha(): Float = lerp(
        1f - ((openTime - 25f) / 150f).coerceIn(0f, 1f),
        ((closeTime - 100f) / 90f).coerceIn(0f, 1f),
        closing,
    )
}

/** The tiles of the index as they are drawn, and where they stand. */
@Stable
internal class TileSpots {
    /** Where the screen's own box stands in the window. */
    var origin by mutableStateOf(Offset.Zero)
    val bounds = mutableStateMapOf<String, Rect>()
    val layers = HashMap<String, GraphicsLayer>()

    /** Where a tile stands within the screen's box. */
    fun spot(key: String): Rect? = bounds[key]?.translate(-origin)
}

/** A tile a window can open out of: its picture is kept, and it is left out while [hidden]. */
@Composable
internal fun Modifier.tileSpot(spots: TileSpots, key: String, hidden: () -> Boolean): Modifier {
    val layer = rememberGraphicsLayer()
    DisposableEffect(layer, key) {
        spots.layers[key] = layer
        onDispose { if (spots.layers[key] === layer) spots.layers.remove(key) }
    }
    return onGloballyPositioned {
        spots.bounds[key] = it.boundsInWindow()
    }.drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        if (!hidden()) drawLayer(layer)
    }
}

private class WindowShape(private val height: Float, private val corner: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(0f, 0f, size.width, height, CornerRadius(corner)))
}

/** The page inside its window, with the tile it came from over its top. */
@Composable
internal fun PageWindow(
    motion: WindowMotion,
    spots: TileSpots,
    key: String,
    toward: Offset,
    ground: androidx.compose.ui.graphics.Color,
    film: androidx.compose.ui.graphics.Color,
    content: @Composable () -> Unit,
) {
    val corners = remember { Path() }
    val paint = remember { Paint() }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (motion.whole) return@graphicsLayer
                    val tile = spots.spot(key) ?: size.toRect()
                    val window = motion.rect(tile, size, toward)
                    val shrunk = (window.width / size.width).coerceAtLeast(0.01f)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = shrunk
                    scaleY = shrunk
                    translationX = window.left
                    translationY = window.top
                    clip = true
                    shape = WindowShape(window.height / shrunk, lerp(24f, 32f, motion.across).dp.toPx() / shrunk)
                    alpha = motion.pageAlpha()
                }
                .background(ground),
        ) { content() }

        Spacer(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    if (motion.whole) return@drawBehind
                    val there = motion.tileAlpha()
                    val tile = spots.spot(key) ?: return@drawBehind
                    val layer = spots.layers[key]?.takeUnless { it.isReleased } ?: return@drawBehind
                    if (there <= 0f || tile.width <= 0f) return@drawBehind
                    val window = motion.rect(tile, size, toward)
                    corners.reset()
                    corners.addRoundRect(RoundRect(window, CornerRadius(lerp(24f, 32f, motion.across).dp.toPx())))
                    clipPath(corners) {
                        drawIntoCanvas { canvas ->
                            paint.alpha = there
                            canvas.saveLayer(window, paint)
                            drawRect(ground, window.topLeft, window.size)
                            drawRect(film, window.topLeft, window.size)
                            translate(window.left, window.top) {
                                scale(window.width / tile.width, pivot = Offset.Zero) { drawLayer(layer) }
                            }
                            canvas.restore()
                        }
                    }
                },
        )
    }
}

/**
 * Nothing under a moving window is pressed. The one exception is the tile it is
 * going back into: a tap there opens it again.
 */
@Composable
internal fun WindowGuard(modifier: Modifier, onTap: (Offset) -> Unit) {
    val tap = androidx.compose.runtime.rememberUpdatedState(onTap)
    Spacer(modifier.pointerInput(Unit) { detectTapGestures { tap.value(it) } })
}

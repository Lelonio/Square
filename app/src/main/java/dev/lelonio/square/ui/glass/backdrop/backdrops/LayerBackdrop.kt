/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 */
package dev.lelonio.square.ui.glass.backdrop.backdrops

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Density
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.ui.glass.backdrop.internal.InverseLayerScope

private val DefaultOnDraw: ContentDrawScope.() -> Unit = { drawContent() }

@Composable
fun rememberLayerBackdrop(
    graphicsLayer: GraphicsLayer = rememberGraphicsLayer(),
    onDraw: ContentDrawScope.() -> Unit = DefaultOnDraw
): LayerBackdrop {
    return remember(graphicsLayer, onDraw) {
        LayerBackdrop(graphicsLayer, onDraw)
    }
}

/**
 * True once none of [changes] has changed for [millis], the time what follows from
 * them takes to come and to settle. Asked while a frame is made; it composes nothing.
 */
@Composable
fun rememberCalm(millis: Long, vararg changes: Any?): () -> Boolean {
    val since = remember(*changes) { android.os.SystemClock.uptimeMillis() }
    val latest = androidx.compose.runtime.rememberUpdatedState(since)
    return remember(millis) { { android.os.SystemClock.uptimeMillis() - latest.value > millis } }
}

@Stable
class LayerBackdrop internal constructor(
    val graphicsLayer: GraphicsLayer,
    internal val onDraw: ContentDrawScope.() -> Unit
) : Backdrop {

    override val isCoordinatesDependent: Boolean = true

    internal var layerCoordinates: LayoutCoordinates? by mutableStateOf(null)

    override val captureSources: List<LayerBackdrop> = listOf(this)

    /**
     * Whether what is recorded stands still for now, whatever moves over it.
     * Read as a frame is made: one picture of it then does for all of them.
     */
    var standsStill: () -> Boolean = { false }

    /**
     * Whether nothing on it is moving, for as long as that may last. Read as a
     * frame is made: the panes over it keep the picture they have while other
     * things on the screen go on. As a cover that was slow to load may still
     * turn up on it unannounced, that picture is renewed once a second.
     * See [rememberCalm].
     */
    var rests: () -> Boolean = { false }

    /**
     * Whether a clip is all that moves on it, which the panes over it need not
     * follow frame by frame: behind that much blur their picture is renewed a
     * few times a second. Read as a frame is made.
     */
    var plays: () -> Boolean = { false }

    /**
     * True while something lies over all of it: no pane that reads it is to be
     * seen, and no picture of it is made. The first one after is a new one, as
     * what is on it may have changed meanwhile.
     */
    var unseen: () -> Boolean = { false }

    /**
     * Whether this is one colour from edge to edge and nothing else. A pane over
     * it looks the same wherever it goes, for as long as [contentVersion] stays.
     */
    var flat: Boolean = false

    /** Drawn over the page on the screen; see [dev.lelonio.square.ui.glass.backdrop.touch]. */
    internal var damage: android.graphics.RenderNode? = null

    internal fun touch() {
        if (dev.lelonio.square.ui.glass.backdrop.SharedCaptures.possible) damage?.let { dev.lelonio.square.ui.glass.backdrop.touch(it) }
    }

    /**
     * Monotonic counter bumped by [LayerBackdropModifier]'s node each time this
     * backdrop's content is re-recorded. Glass surfaces read it during their draw
     * pass to skip re-recording their own layers when the source is static (e.g.
     * a surface-local animation such as the rim highlight drift), which used to
     * re-capture the whole screen on every frame.
     *
     * Deliberately a plain field, NOT snapshot state. It is written during the
     * draw phase and read during the draw phase by every sampling glass surface;
     * as snapshot state that read registered a draw dependency, so the write at
     * the end of each frame invalidated every surface, which dirtied the root
     * layer, which re-ran this node's draw and bumped the counter again. That
     * loop redrew the whole app at the GPU's maximum rate forever, on every
     * screen, with nothing on screen moving — measured 394 draws in 5s on a
     * static settings list, with no recomposition, measure or layout in the
     * trace. Freshness does not depend on the invalidation: a surface's recorded
     * layer replays this backdrop's RenderNode by reference, so re-recording the
     * source is picked up without the surface re-recording anything.
     */
    internal var contentVersion: Int = 0
        private set

    /** Called by the recording node after a successful record. */
    internal fun contentRecorded() {
        contentVersion++
    }

    /**
     * Regions declared static THIS generation by [backdropStaticRegion] children,
     * in this backdrop's own coordinate space. Plain list, not snapshot state, for
     * the same draw-phase-write reason as [contentVersion]. Cleared and rebuilt by
     * [LayerBackdropNode.draw] every time the source re-records, so a stale
     * declaration from a since-removed or since-changed composable never lingers
     * past the generation it was made in.
     */
    internal val staticRegions = ArrayList<Rect>()

    /**
     * True if [rect] (in this backdrop's coordinate space) falls entirely inside a
     * single region declared static this generation. Deliberately checks a single
     * covering rect rather than the union of several: a target only partly covered
     * by static declarations is treated as unstable rather than pulled into
     * region-union math, so a miss only costs a skipped optimization, never a
     * stale pixel on a sampling glass surface.
     */
    internal fun isFullyStatic(rect: Rect): Boolean =
        staticRegions.any { region ->
            region.left <= rect.left && region.top <= rect.top &&
                region.right >= rect.right && region.bottom >= rect.bottom
        }

    /**
     * True once the source has been recorded at least once. Freezing before that would
     * leave sampling surfaces replaying an empty layer.
     */
    internal val hasRecording: Boolean get() = contentVersion > 0

    private var inverseLayerScope: InverseLayerScope? = null

    /**
     * LOCAL CHANGE: a still picture of this backdrop, drawn in its place while
     * set; see dev.lelonio.square.ui.perf.FreezeBackdrop.
     *
     * A surface that holds its capture still replays this backdrop's layer by
     * reference, so anything that changes in it has the renderer make that
     * surface's whole effect chain again, held or not. A picture is the only
     * thing a held surface can look at that does not change under it.
     */
    var snapshot: androidx.compose.ui.graphics.ImageBitmap? = null

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?
    ) {
        val coordinates = coordinates ?: return
        val layerCoordinates = layerCoordinates ?: return
        withTransform({
            if (layerBlock != null) {
                with(obtainInverseLayerScope()) { inverseTransform(density, layerBlock) }
            }
            val offset =
                try {
                    layerCoordinates.localPositionOf(coordinates)
                } catch (_: Exception) {
                    // TODO: outer transformations lead to wrong position calculation
                    coordinates.positionInWindow() - layerCoordinates.positionInWindow()
                }
            translate(-offset.x, -offset.y)
        }) {
            val still = snapshot
            if (still != null) drawImage(still) else drawLayer(graphicsLayer)
        }
    }

    private fun obtainInverseLayerScope(): InverseLayerScope {
        return inverseLayerScope?.apply { reset() }
            ?: InverseLayerScope().also { inverseLayerScope = it }
    }
}

/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 */
package dev.lelonio.square.ui.glass.backdrop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.launch
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.node.requireView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.unit.toSize
import dev.lelonio.square.ui.glass.backdrop.backdrops.LayerBackdrop
import dev.lelonio.square.ui.glass.backdrop.highlight.Highlight
import dev.lelonio.square.ui.glass.backdrop.highlight.HighlightElement
import dev.lelonio.square.ui.glass.backdrop.internal.ShapeProvider
import dev.lelonio.square.ui.glass.backdrop.internal.recordLayer
import dev.lelonio.square.ui.glass.backdrop.shadow.InnerShadow
import dev.lelonio.square.ui.glass.backdrop.shadow.InnerShadowElement
import dev.lelonio.square.ui.glass.backdrop.shadow.Shadow
import dev.lelonio.square.ui.glass.backdrop.shadow.ShadowElement

private val DefaultHighlight = { Highlight.Default }
private val DefaultShadow = { Shadow.Default }
private val DefaultOnDrawBackdrop: DrawScope.(DrawScope.() -> Unit) -> Unit = { it() }
/**
 * How long the fresh capture takes to replace the held one.
 *
 * Long enough to read as the reflection settling rather than as a cut, short
 * enough that it is over before anyone looks for it. Two layers are alive for
 * this window and one of them is released at the end of it.
 */
private const val HandoverMillis = 180f

/** The fade out of a picture of the backdrop; see FreezeBackdrop. */
private const val StillHandoverMillis = 320f

/**
 * How stale a held capture is allowed to get before it is taken again.
 *
 * Three or four recordings across a fold rather than one per frame, and a
 * reflection that is never more than this far behind — which is close enough
 * that the moment it catches up is not an event.
 */
private const val HoldRefreshMillis = 110f

private val NeverFrozen: () -> Boolean = { false }

/** What there is to do for a surface whose glass is not doing anything for now. */
enum class RestingGlass {
    /** Its glass is at work. */
    None,

    /**
     * Nothing behind it has to be drawn: its own surface hides it, or lets the
     * same thing show from under it.
     */
    Covered,

    /** What is behind it is drawn as it is, without a layer to bend it in. */
    Straight,
}

private val NeverResting: () -> RestingGlass = { RestingGlass.None }

/** Defensive cap on a loop-bucket pool's size — see [DrawBackdropNode.drawBucketedLayer]. */
private const val LoopPoolMaxSize = 64

/** How many frames a pane over a page that stands still has to stay as it is to be kept. */
private const val KEEP_AFTER_FRAMES = 6

fun Modifier.drawPlainBackdrop(
    backdrop: Backdrop,
    shape: () -> Shape,
    effects: BackdropEffectScope.() -> Unit,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    exportedBackdrop: LayerBackdrop? = null,
    onDrawBehind: (DrawScope.() -> Unit)? = null,
    onDrawBackdrop: DrawScope.(drawBackdrop: DrawScope.() -> Unit) -> Unit = DefaultOnDrawBackdrop,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    onDrawFront: (DrawScope.() -> Unit)? = null,
    // Vendored addition: same meaning as [drawBackdrop]'s parameter of the same
    // name — record the backdrop at this fraction of the surface resolution so
    // the RenderEffect chain processes far fewer pixels. Callers must
    // pre-multiply pixel-sized effect parameters (blur radius) by the same
    // factor; the blur hides the upscaling. 1f keeps full resolution.
    backdropScale: Float = 1f,
    // While this returns true the surface reuses its last recorded backdrop
    // instead of re-capturing the source. Meant for the frames of a transition
    // that animates the surface's size or position: those change every frame, so
    // the size/offset checks below force a fresh full-screen capture (plus the
    // whole effect chain) on every one of them. Measured on the search
    // transition: 9 frames at a 250-450ms median with the nav bar's glass on,
    // versus 77 frames at 42ms with it off. The bar is moving and heavily
    // blurred for those ~300ms, so reusing the previous capture is not visible.
    frozen: () -> Boolean = NeverFrozen,
    heldWhileMoving: () -> Boolean = NeverFrozen
): Modifier {
    val shapeProvider = ShapeProvider(shape)
    return this
        .then(
            if (layerBlock != null) {
                Modifier.graphicsLayer(layerBlock)
            } else {
                Modifier
            }
        )
        .then(
            DrawBackdropElement(
                backdrop = backdrop,
                shapeProvider = shapeProvider,
                effects = effects,
                layerBlock = layerBlock,
                exportedBackdrop = exportedBackdrop,
                onDrawBehind = onDrawBehind,
                onDrawBackdrop = onDrawBackdrop,
                onDrawSurface = onDrawSurface,
                onDrawFront = onDrawFront,
                backdropScale = backdropScale.coerceIn(0.05f, 1f),
                frozen = frozen,
                heldWhileMoving = heldWhileMoving,
                loopBucket = null
            )
        )
}

fun Modifier.drawBackdrop(
    backdrop: Backdrop,
    shape: () -> Shape,
    effects: BackdropEffectScope.() -> Unit,
    highlight: (() -> Highlight?)? = DefaultHighlight,
    shadow: (() -> Shadow?)? = DefaultShadow,
    innerShadow: (() -> InnerShadow?)? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    exportedBackdrop: LayerBackdrop? = null,
    onDrawBehind: (DrawScope.() -> Unit)? = null,
    onDrawBackdrop: DrawScope.(drawBackdrop: DrawScope.() -> Unit) -> Unit = DefaultOnDrawBackdrop,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    onDrawFront: (DrawScope.() -> Unit)? = null,
    // Vendored addition: records the backdrop into a layer at this fraction of the
    // surface resolution and draws it scaled back up, so the RenderEffect chain
    // processes far fewer pixels. Pixel-sized effect parameters (blur radius, lens
    // refraction) must be pre-multiplied by the same factor by the caller; the blur
    // hides the upscaling. 1f keeps the original full resolution behavior.
    backdropScale: Float = 1f,
    // While this returns true the surface reuses its last recorded backdrop
    // instead of re-capturing the source. Meant for the frames of a transition
    // that animates the surface's size or position: those change every frame, so
    // the size/offset checks below force a fresh full-screen capture (plus the
    // whole effect chain) on every one of them. Measured on the search
    // transition: 9 frames at a 250-450ms median with the nav bar's glass on,
    // versus 77 frames at 42ms with it off. The bar is moving and heavily
    // blurred for those ~300ms, so reusing the previous capture is not visible.
    frozen: () -> Boolean = NeverFrozen,
    /** See the use site: hold the capture even while this surface moves. */
    heldWhileMoving: () -> Boolean = NeverFrozen,
    // When set, this surface caches one recorded+effect-processed layer PER
    // bucket returned here instead of a single reused layer, and replays a
    // bucket's cached layer on repeat instead of re-recording. Meant for a
    // backdrop whose source loops (e.g. a looping canvas video): the visual
    // output at a given position in the loop is identical every repeat, so the
    // whole capture + blur/lens chain only needs to run once per bucket, ever,
    // instead of on every frame of every loop. Null (default) keeps the single-
    // layer behavior unchanged.
    loopBucket: (() -> Int)? = null,
    /** Vendored addition: read as the surface is drawn; see [RestingGlass]. */
    resting: () -> RestingGlass = NeverResting
): Modifier {
    val shapeProvider = ShapeProvider(shape)
    return this
        .then(
            if (layerBlock != null) {
                Modifier.graphicsLayer(layerBlock)
            } else {
                Modifier
            }
        )
        .then(
            if (innerShadow != null) {
                InnerShadowElement(
                    shapeProvider = shapeProvider,
                    shadow = innerShadow
                )
            } else {
                Modifier
            }
        )
        .then(
            if (shadow != null) {
                ShadowElement(
                    shapeProvider = shapeProvider,
                    shadow = shadow
                )
            } else {
                Modifier
            }
        )
        .then(
            if (highlight != null) {
                HighlightElement(
                    shapeProvider = shapeProvider,
                    highlight = highlight
                )
            } else {
                Modifier
            }
        )
        .then(
            DrawBackdropElement(
                backdrop = backdrop,
                shapeProvider = shapeProvider,
                effects = effects,
                layerBlock = layerBlock,
                exportedBackdrop = exportedBackdrop,
                onDrawBehind = onDrawBehind,
                onDrawBackdrop = onDrawBackdrop,
                onDrawSurface = onDrawSurface,
                onDrawFront = onDrawFront,
                backdropScale = backdropScale.coerceIn(0.05f, 1f),
                frozen = frozen,
                heldWhileMoving = heldWhileMoving,
                loopBucket = loopBucket,
                resting = resting
            )
        )
}

private class DrawBackdropElement(
    val backdrop: Backdrop,
    val shapeProvider: ShapeProvider,
    val effects: BackdropEffectScope.() -> Unit,
    val layerBlock: (GraphicsLayerScope.() -> Unit)?,
    val exportedBackdrop: LayerBackdrop?,
    val onDrawBehind: (DrawScope.() -> Unit)?,
    val onDrawBackdrop: DrawScope.(drawBackdrop: DrawScope.() -> Unit) -> Unit,
    val onDrawSurface: (DrawScope.() -> Unit)?,
    val onDrawFront: (DrawScope.() -> Unit)?,
    val backdropScale: Float,
    val frozen: () -> Boolean,
    val heldWhileMoving: () -> Boolean,
    val loopBucket: (() -> Int)?,
    val resting: () -> RestingGlass = NeverResting
) : ModifierNodeElement<DrawBackdropNode>() {

    override fun create(): DrawBackdropNode {
        return DrawBackdropNode(
            backdrop = backdrop,
            shapeProvider = shapeProvider,
            effects = effects,
            layerBlock = layerBlock,
            exportedBackdrop = exportedBackdrop,
            onDrawBehind = onDrawBehind,
            onDrawBackdrop = onDrawBackdrop,
            onDrawSurface = onDrawSurface,
            onDrawFront = onDrawFront,
            backdropScale = backdropScale,
            frozen = frozen,
            heldWhileMoving = heldWhileMoving,
            loopBucket = loopBucket,
            resting = resting
        )
    }

    override fun update(node: DrawBackdropNode) {
        // Only the parameters that feed the CAPTURE invalidate it. onDrawBehind/
        // Surface/Front (and with them the highlight rim, shadow and tint) are
        // painted over an already-captured layer, so a change there needs a
        // repaint, not a re-record. Conflating the two meant any recomposition
        // reaching a glass call site — every one of which allocates fresh
        // lambdas — re-sampled the screen and re-ran saturation/blur/lens.
        val shapeChanged = node.shapeProvider != shapeProvider
        val captureChanged =
            node.backdrop !== backdrop ||
                shapeChanged ||
                node.effects !== effects ||
                node.layerBlock !== layerBlock ||
                node.onDrawBackdrop !== onDrawBackdrop ||
                node.backdropScale != backdropScale

        node.backdrop = backdrop
        if (shapeChanged) {
            node.shapeProvider = shapeProvider
        }
        node.effects = effects
        node.layerBlock = layerBlock
        if (node.exportedBackdrop != exportedBackdrop) {
            node.exportedBackdrop?.layerCoordinates = null
            node.exportedBackdrop = exportedBackdrop
        }
        node.onDrawBehind = onDrawBehind
        node.onDrawBackdrop = onDrawBackdrop
        node.onDrawSurface = onDrawSurface
        node.onDrawFront = onDrawFront
        node.backdropScale = backdropScale
        node.frozen = frozen
        node.heldWhileMoving = heldWhileMoving
        node.resting = resting
        if (node.loopBucket !== loopBucket) {
            // A different bucket function (or losing/gaining one) invalidates
            // whatever's pooled — the old buckets no longer mean anything under
            // the new function's numbering, or looping stopped/started. Force
            // surfaceDirty too: switching TO null must not let the single-layer
            // path's stale recordedBackdropVersion/size fields (last touched
            // before bucketing started, or never) accidentally read as "still
            // valid" and skip drawing into the never-yet-recorded graphicsLayer.
            node.loopBucket = loopBucket
            node.surfaceDirty = true
        }
        if (captureChanged) {
            node.surfaceDirty = true
            node.clearLoopPool()
        }
        // Always: the overlay repaints even when the capture is reused.
        node.invalidateDrawCache()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "drawBackdrop"
        properties["backdrop"] = backdrop
        properties["shapeProvider"] = shapeProvider
        properties["effects"] = effects
        properties["layerBlock"] = layerBlock
        properties["exportedBackdrop"] = exportedBackdrop
        properties["onDrawBehind"] = onDrawBehind
        properties["onDrawBackdrop"] = onDrawBackdrop
        properties["onDrawSurface"] = onDrawSurface
        properties["onDrawFront"] = onDrawFront
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DrawBackdropElement) return false

        if (backdrop != other.backdrop) return false
        if (shapeProvider != other.shapeProvider) return false
        if (effects != other.effects) return false
        if (layerBlock != other.layerBlock) return false
        if (exportedBackdrop != other.exportedBackdrop) return false
        if (onDrawBehind != other.onDrawBehind) return false
        if (onDrawBackdrop != other.onDrawBackdrop) return false
        if (onDrawSurface != other.onDrawSurface) return false
        if (onDrawFront != other.onDrawFront) return false
        if (backdropScale != other.backdropScale) return false
        if (frozen != other.frozen) return false
        if (heldWhileMoving != other.heldWhileMoving) return false
        if (loopBucket != other.loopBucket) return false
        if (resting != other.resting) return false

        return true
    }

    override fun hashCode(): Int {
        var result = backdrop.hashCode()
        result = 31 * result + shapeProvider.hashCode()
        result = 31 * result + effects.hashCode()
        result = 31 * result + (layerBlock?.hashCode() ?: 0)
        result = 31 * result + (exportedBackdrop?.hashCode() ?: 0)
        result = 31 * result + (onDrawBehind?.hashCode() ?: 0)
        result = 31 * result + onDrawBackdrop.hashCode()
        result = 31 * result + (onDrawSurface?.hashCode() ?: 0)
        result = 31 * result + (onDrawFront?.hashCode() ?: 0)
        result = 31 * result + backdropScale.hashCode()
        result = 31 * result + frozen.hashCode()
        result = 31 * result + heldWhileMoving.hashCode()
        result = 31 * result + (loopBucket?.hashCode() ?: 0)
        result = 31 * result + resting.hashCode()
        return result
    }
}

private class DrawBackdropNode(
    var backdrop: Backdrop,
    var shapeProvider: ShapeProvider,
    var effects: BackdropEffectScope.() -> Unit,
    var layerBlock: (GraphicsLayerScope.() -> Unit)?,
    var exportedBackdrop: LayerBackdrop?,
    var onDrawBehind: (DrawScope.() -> Unit)?,
    var onDrawBackdrop: DrawScope.(drawBackdrop: DrawScope.() -> Unit) -> Unit,
    var onDrawSurface: (DrawScope.() -> Unit)?,
    var onDrawFront: (DrawScope.() -> Unit)?,
    var backdropScale: Float,
    var frozen: () -> Boolean,
    var heldWhileMoving: () -> Boolean,
    var loopBucket: (() -> Int)?,
    var resting: () -> RestingGlass
) : LayoutModifierNode, DrawModifierNode, GlobalPositionAwareModifierNode, ObserverModifierNode, Modifier.Node() {

    private val effectScope =
        object : BackdropEffectScopeImpl() {

            override val shape: Shape get() = shapeProvider.innerShape
        }

    private var graphicsLayer: GraphicsLayer? = null

    // Only allocated when loopBucket is non-null. One recorded+effect-processed
    // layer per bucket, reused forever once present — see drawBucketedLayer.
    // Capped defensively; an evicted bucket simply re-records next visit.
    private var loopPool: HashMap<Int, GraphicsLayer>? = null

    internal fun clearLoopPool() {
        val pool = loopPool ?: return
        val graphicsContext = requireGraphicsContext()
        pool.values.forEach { graphicsContext.releaseGraphicsLayer(it) }
        pool.clear()
    }

    private val layoutLayerBlock: GraphicsLayerScope.() -> Unit = {
        clip = true
        if (sharing || (resting() != RestingGlass.None)) {
            // The shader has cut the glass out already, along the plain rounded
            // rectangle this cuts what is drawn on it by. That one the renderer
            // does as it draws, where the other outlines need a mask, and the
            // pane a buffer to put it on.
            shape = plainShape
            compositingStrategy = if (kept) {
                androidx.compose.ui.graphics.CompositingStrategy.Offscreen
            } else {
                androidx.compose.ui.graphics.CompositingStrategy.Auto
            }
        } else {
            shape = shapeProvider.shape
            compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
        }
    }

    /** Whether the glass is drawn from a [SharedCapture]. */
    private var sharing by mutableStateOf(false)

    /**
     * Whether the renderer keeps this pane as the picture it came out as. For
     * one of clear glass, or over a page that is flat or at rest, that nothing
     * has touched for a while: the shader would work out the same pixels again
     * on every frame anything else moves.
     */
    private var kept by mutableStateOf(false)
    private var drawnOn = 0L

    private fun unchanged() {
        if (!kept && SharedCaptures.frame - drawnOn > KEEP_AFTER_FRAMES) kept = true
    }

    private fun changing() {
        if (kept) kept = false
    }

    private val plainShape = object : Shape {
        override fun createOutline(
            size: androidx.compose.ui.geometry.Size,
            layoutDirection: androidx.compose.ui.unit.LayoutDirection,
            density: androidx.compose.ui.unit.Density,
        ): androidx.compose.ui.graphics.Outline {
            val corners = shapeProvider.innerShape as? androidx.compose.foundation.shape.CornerBasedShape
            val half = size.minDimension / 2f
            fun corner(of: androidx.compose.foundation.shape.CornerSize?) = androidx.compose.ui.geometry.CornerRadius(
                of?.toPx(size, density)?.coerceIn(0f, half) ?: half,
            )
            val ltr = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr
            return androidx.compose.ui.graphics.Outline.Rounded(
                androidx.compose.ui.geometry.RoundRect(
                    Rect(Offset.Zero, size),
                    topLeft = corner(if (ltr) corners?.topStart else corners?.topEnd),
                    topRight = corner(if (ltr) corners?.topEnd else corners?.topStart),
                    bottomRight = corner(if (ltr) corners?.bottomEnd else corners?.bottomStart),
                    bottomLeft = corner(if (ltr) corners?.bottomStart else corners?.bottomEnd),
                ),
            )
        }
    }

    private var layoutCoordinates: LayoutCoordinates? by mutableStateOf(null, neverEqualPolicy())

    private var padding by mutableFloatStateOf(0f)

    // True whenever the surface's own state changed in a way that invalidates the
    // previously recorded backdrop layer (element update, effect retune, first
    // attach). When false, draw() reuses the last record unless the source content
    // version, size or offset moved — so surface-local redraws (e.g. a glass rim
    // highlight animation) no longer re-record the whole backdrop source per frame.
    internal var surfaceDirty = true

    private var recordedBackdropVersion: Int? = null
    private var recordedBackdropOffset: Offset? = null
    private var recordedBackdropSize: IntSize = IntSize.Zero

    private fun currentBackdropVersion(): Int? = (backdrop as? LayerBackdrop)?.contentVersion

    /** True if [rect] falls entirely inside a region [backdrop] declared static
     *  this generation — see [LayerBackdrop.isFullyStatic]. */
    private fun isFullyStatic(rect: Rect): Boolean =
        (backdrop as? LayerBackdrop)?.isFullyStatic(rect) == true

    /** Position of this surface within the backdrop source's coordinate space. */
    private fun currentBackdropOffset(): Offset? {
        val source = backdrop as? LayerBackdrop ?: return null
        val sourceCoordinates = source.layerCoordinates ?: return null
        val selfCoordinates = layoutCoordinates ?: return null
        return try {
            sourceCoordinates.localPositionOf(selfCoordinates)
        } catch (_: Exception) {
            null
        }
    }

    private val recordBackdropBlock: (DrawScope.() -> Unit) = {
        val canvas = drawContext.canvas
        val padding = padding
        val scale = backdropScale

        if (padding != 0f) {
            canvas.translate(padding, padding)
        }
        // Vendored addition: draw the backdrop content downscaled so the recorded
        // layer (and therefore the RenderEffect chain) covers fewer pixels.
        if (scale != 1f) {
            canvas.scale(scale, scale)
        }
        onDrawBackdrop {
            with(backdrop) {
                drawBackdrop(
                    density = effectScope,
                    coordinates = layoutCoordinates,
                    layerBlock = layerBlock
                )
            }
        }
        if (scale != 1f) {
            canvas.scale(1f / scale, 1f / scale)
        }
        if (padding != 0f) {
            canvas.translate(-padding, -padding)
        }
    }

    /**
     * Loop-bucket path: one recorded+effect-processed layer per bucket, computed
     * once and reused forever after (unlike the single-layer path below, this
     * never re-records an existing bucket just because the source's contentVersion
     * bumped — a looping backdrop's pixels at a given bucket are the same every
     * repeat by definition). Geometry changes (this surface itself moving or
     * resizing) invalidate every pooled bucket, since they were all captured at
     * the old size/offset.
     */
    /** True on the previous frame; see the hand-over in [drawBackdropLayer]. */
    private var wasHolding = false

    /** Whether the capture in hand was taken while a backdrop showed a picture. */
    private var recordedFromStill = false

    /** FrameRate.stillsGeneration when this last recorded; see needsRecord. */
    private var recordedStillsGeneration = 0

    /** Whether the capture in hand was taken while frozen; see needsRecord. */
    private var recordedWhileFrozen = false

    /** The frame asked for when a hold runs out; see [scheduleHoldEnd]. */
    private var holdEnd: kotlinx.coroutines.Job? = null

    private fun scheduleHoldEnd(millis: Float) {
        if (holdEnd?.isActive == true || !isAttached) return
        holdEnd = coroutineScope.launch {
            kotlinx.coroutines.delay(millis.toLong() + 1)
            invalidateDraw()
        }
    }

    /** The next frame of a handover's fade; see [scheduleFadeStep]. */
    private var fadeStep: kotlinx.coroutines.Job? = null

    /**
     * Runs a handover's fade to its end on the frame clock.
     *
     * The old capture's opacity is a property of its own layer, which the
     * screen reads at every frame whether or not this surface draws again.
     * Fading it from here rather than from [draw] means the fade ends even
     * where the surface is drawn as part of another layer's recording and an
     * invalidation does not reach it: there it used to stop a step in, and the
     * old capture stayed over the new one at nearly full strength, a copy of
     * each group of controls standing where it was halfway through the
     * player's opening.
     */
    private fun scheduleFadeStep() {
        if (fadeStep?.isActive == true || !isAttached) return
        val handover = handoverLayer ?: return
        val startedAt = handoverStartedAt
        fadeStep = coroutineScope.launch {
            while (true) {
                androidx.compose.runtime.withFrameNanos { }
                if (handoverLayer !== handover || handoverStartedAt != startedAt) return@launch
                val elapsed = (System.nanoTime() - startedAt) / 1_000_000f
                val fade = (elapsed / handoverMillis).fastCoerceIn(0f, 1f)
                handover.alpha = 1f - fade
                invalidateDraw()
                if (fade >= 1f) return@launch
            }
        }
    }

    /** When this surface last recorded, for the refresh while held. */
    private var lastRecordedAt = 0L

    /** How long the fade under way lasts. */
    private var handoverMillis = HandoverMillis

    /** The capture being faded out of, and when that fade began. */
    private var handoverLayer: GraphicsLayer? = null

    /**
     * This surface as it looked when a page began to travel, effect and all;
     * see FrameRate.pagePictures. Drawn in place of the live capture while it
     * is held: the live one is the screen behind it, which changes on every
     * frame of the travel, and had the renderer make its blur again each time.
     */
    private var picture: androidx.compose.ui.graphics.ImageBitmap? = null
    private var pictureAsked = false
    private var pictureLeftAt = 0L
    private var handoverStartedAt = 0L

    private fun DrawScope.drawBucketedLayer(bucket: Int): Boolean {
        val padding = padding
        val scale = backdropScale
        val recordSize = IntSize(
            ((size.width * scale).toInt() + padding.toInt() * 2).coerceAtLeast(1),
            ((size.height * scale).toInt() + padding.toInt() * 2).coerceAtLeast(1)
        )
        val offset = currentBackdropOffset()
        val geometryChanged = surfaceDirty ||
            offset != recordedBackdropOffset ||
            recordSize != recordedBackdropSize
        if (geometryChanged) {
            clearLoopPool()
        }
        recordedBackdropOffset = offset
        recordedBackdropSize = recordSize

        val pool = loopPool ?: HashMap<Int, GraphicsLayer>().also { loopPool = it }
        var recorded = false
        val layer = pool.getOrPut(bucket) {
            recorded = true
            val newLayer = requireGraphicsContext().createGraphicsLayer()
            recordLayer(this@DrawBackdropNode, newLayer, size = recordSize, block = recordBackdropBlock)
            newLayer.renderEffect = effectScope.renderEffect
            newLayer
        }
        if (pool.size > LoopPoolMaxSize) {
            val staleKey = pool.keys.first { it != bucket }
            pool.remove(staleKey)?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        }

        layer.topLeft =
            if (padding != 0f) IntOffset(-padding.toInt(), -padding.toInt())
            else IntOffset.Zero
        if (scale != 1f) {
            scale(1f / scale, pivot = Offset.Zero) {
                drawLayer(layer)
            }
        } else {
            drawLayer(layer)
        }
        return recorded
    }

    private val drawBackdropLayer: DrawScope.() -> Boolean = drawBackdropLayer@{
        val bucket = loopBucket?.invoke()
        if (bucket != null) {
            return@drawBackdropLayer drawBucketedLayer(bucket)
        }
        var layer = graphicsLayer
        if (layer != null) {
            val padding = padding
            val scale = backdropScale
            val recordSize = IntSize(
                ((size.width * scale).toInt() + padding.toInt() * 2).coerceAtLeast(1),
                ((size.height * scale).toInt() + padding.toInt() * 2).coerceAtLeast(1)
            )
            val version = currentBackdropVersion()
            val offset = currentBackdropOffset()

            // Re-record only when the source pixels changed (version bump from the
            // source's own node) or this surface's size/position moved. Non-layer
            // backdrops have no version, so `version == null` keeps them recording
            // every draw, matching the original behavior.
            // Once frozen, hold the last capture. Only skip when there IS one —
            // a surface frozen before it ever recorded would otherwise draw an
            // empty layer.
            val hasRecording = recordedBackdropSize != IntSize.Zero
            val geometryChanged = surfaceDirty ||
                offset != recordedBackdropOffset ||
                recordSize != recordedBackdropSize
            val versionChanged = version == null || version != recordedBackdropVersion
            // A version bump with nothing of ours moved only needs a re-record if
            // the changed pixels could be ours. If our whole capture rect falls
            // inside a region declared static THIS generation (backdropStaticRegion),
            // the bump is provably from elsewhere — reuse the capture. Undeclared or
            // partially-covered rects fail safe to the original always-record path.
            val versionChangeIsElsewhere = versionChanged && !geometryChanged &&
                offset != null && isFullyStatic(Rect(offset, recordSize.toSize()))
            // Frozen holds the last capture — but only while this surface is
            // where it was when it took it. A pane that has moved and kept its
            // old recording is reflecting somewhere else on the screen: the mini
            // player sliding as the bar folds showed the page from the position
            // it used to be in, not the one under it.
            //
            // Unless the caller says it is worth it anyway, which is what
            // [heldWhileMoving] is for: a surface in the middle of changing
            // shape re-records on every frame of the animation, which is the
            // most expensive thing this app does at the busiest moment it does
            // it. A reflection that lags for the length of a morph is not
            // something anyone can see; the alternative, taking the glass away
            // and putting it back, is.
            // Held, but not indefinitely.
            //
            // A capture frozen for the whole of an animation is a reflection
            // that has to be corrected at the end of it, and that correction is
            // a visible jump however it is dressed up: the fade meant to cover
            // it belongs to a node the animation is about to throw away, since
            // the bar's two states are two different pieces of composition. The
            // answer is not to let it drift that far. While held, the capture is
            // still refreshed a few times a second, which costs three or four
            // recordings across a fold instead of one per frame, and leaves
            // nothing at the end big enough to see.
            val now = System.nanoTime()
            val stills = dev.lelonio.square.ui.perf.FrameRate.stills > 0
            val pictures = dev.lelonio.square.ui.perf.FrameRate.pagePictures
            val heldLongEnough = !dev.lelonio.square.ui.perf.FrameRate.freezeAll && !stills && !pictures &&
                (now - lastRecordedAt) / 1_000_000f >= (effectScope.holdRefreshMillis ?: HoldRefreshMillis)
            val frozenNow = frozen()
            val holding = frozenNow &&
                hasRecording &&
                !heldLongEnough &&
                (!geometryChanged || heldWhileMoving())

            // Coming out of a hold always takes a fresh capture, whether or not
            // anything else says to.
            //
            // Without this the held reflection could last for good: the page
            // only bumps its version when it redraws, and a page that has
            // stopped scrolling does not redraw. So the surface sat on the
            // capture it took before the scroll — the bar showing a piece of
            // artwork that had long since moved on, in a screen where nothing
            // was moving to correct it.
            val refreshAfterHold = wasHolding && !holding

            // Likewise a capture taken while held, which may be the surface's
            // first: a pane drawn once on the first frame of the player's
            // travel and never again is not holding anything, and kept that
            // frame's reflection for good.
            // A backdrop came to show a picture, or stopped: take it once.
            val stillsChanged = recordedStillsGeneration != dev.lelonio.square.ui.perf.FrameRate.stillsGeneration
            val needsRecord = when {
                holding && stillsChanged -> true
                !holding && recordedFromStill && dev.lelonio.square.ui.perf.FrameRate.stills == 0 -> true
                holding -> false
                refreshAfterHold -> true
                recordedWhileFrozen && !frozenNow -> true
                else -> (geometryChanged || versionChanged) && !versionChangeIsElsewhere
            }

            // A hold that kept back a capture has to be drawn again once it
            // runs out, or the refresh above never comes. Nothing the surface
            // reads says so: the player settling did not draw its panes again,
            // and the glass of each group of controls kept the outlines it had
            // halfway up, copies of the buttons standing over them in a still
            // player. One more frame is asked for when the hold is due to end.
            if (frozenNow && (holding || needsRecord)) {
                scheduleHoldEnd(effectScope.holdRefreshMillis ?: HoldRefreshMillis)
            }

            // The first capture after a hold is a jump: the reflection has been
            // still through a whole animation and then, in one frame, it is
            // right again. That cut is more noticeable than the staleness it
            // corrects, so the old capture is kept and the new one is brought up
            // over it. Only after a hold — an ordinary re-record during a scroll
            // is a small change from the frame before it, and crossing them
            // would only cost an extra layer for nothing.
            // Leaving a picture of the backdrop (see FreezeBackdrop) is always
            // faded, group or not, and more slowly: the picture is the
            // backdrop as it was a moment ago and the live one can differ
            // enough to be seen changing. The old capture is kept whole, its
            // effect with it, and a new layer takes the live one.
            val leavingStill = !holding && recordedFromStill &&
                dev.lelonio.square.ui.perf.FrameRate.stills == 0
            if (leavingStill) {
                val old = layer
                val fresh = requireGraphicsContext().createGraphicsLayer()
                fresh.renderEffect = old.renderEffect
                graphicsLayer = fresh
                handoverLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
                handoverLayer = old
                handoverStartedAt = System.nanoTime()
                handoverMillis = StillHandoverMillis
                layer = fresh
            }
            // Not where the capture is only now coming up from nothing: there is no
            // old one on the screen to cross from.
            val shown = effectScope.backdropShown?.invoke() ?: 1f
            val endingHold = !leavingStill && refreshAfterHold && effectScope.handsOver && shown >= 1f
            if (endingHold) {
                handoverMillis = HandoverMillis
                val keeper = handoverLayer
                    ?: requireGraphicsContext().createGraphicsLayer().also { handoverLayer = it }
                // A copy of what is on screen right now, to fade out from.
                recordLayer(this@DrawBackdropNode, keeper, size = recordedBackdropSize) {
                    drawLayer(layer)
                }
                keeper.renderEffect = null
                handoverStartedAt = System.nanoTime()
            }
            wasHolding = holding

            if (needsRecord) {
                recordLayer(
                    this@DrawBackdropNode,
                    layer,
                    size = recordSize,
                    block = recordBackdropBlock
                )
                recordedBackdropVersion = version
                recordedStillsGeneration = dev.lelonio.square.ui.perf.FrameRate.stillsGeneration
                recordedFromStill = dev.lelonio.square.ui.perf.FrameRate.stills > 0
                recordedWhileFrozen = frozenNow
                recordedBackdropOffset = offset
                recordedBackdropSize = recordSize
                lastRecordedAt = now
            }

            layer.topLeft =
                if (padding != 0f) IntOffset(-padding.toInt(), -padding.toInt())
                else IntOffset.Zero
            layer.alpha = shown

            val handover = handoverLayer
            val fade = if (handover != null && handoverStartedAt != 0L) {
                val elapsed = (System.nanoTime() - handoverStartedAt) / 1_000_000f
                (elapsed / handoverMillis).fastCoerceIn(0f, 1f)
            } else {
                1f
            }

            // A page travelling: the surface as it is now, taken once.
            if (holding && pictures && !needsRecord) {
                if (picture == null && !pictureAsked) {
                    pictureAsked = true
                    val source = layer
                    coroutineScope.launch {
                        val taken = runCatching { source.toImageBitmap() }.getOrNull()
                        if (dev.lelonio.square.ui.perf.FrameRate.pagePictures && taken != null) {
                            picture = taken
                            invalidateDraw()
                        }
                    }
                }
            } else if (picture != null && pictureLeftAt == 0L) {
                // Back to the live one, faded; see StillHandoverMillis.
                pictureLeftAt = System.nanoTime()
            } else if (picture == null) {
                pictureAsked = false
            }
            val still = picture
            val stillAlpha = when {
                still == null -> 0f
                pictureLeftAt == 0L -> 1f
                else -> 1f - ((System.nanoTime() - pictureLeftAt) / 1_000_000f / StillHandoverMillis).fastCoerceIn(0f, 1f)
            }
            if (still != null && stillAlpha <= 0f) {
                picture = null
                pictureAsked = false
                pictureLeftAt = 0L
            }

            fun DrawScope.paint(target: GraphicsLayer) {
                if (scale != 1f) {
                    // Vendored addition: stretch the low resolution layer back over
                    // the full surface; the blur in the chain masks the upscaling.
                    scale(1f / scale, pivot = Offset.Zero) {
                        drawLayer(target)
                    }
                } else {
                    drawLayer(target)
                }
            }

            // Solid under a capture that is not all there yet.
            if (shown < 1f) effectScope.backdropGround?.let { drawRect(it) }

            if (still != null && stillAlpha > 0f) {
                fun DrawScope.paintStill() {
                    translate(layer.topLeft.x.toFloat(), layer.topLeft.y.toFloat()) {
                        drawImage(still, alpha = stillAlpha)
                    }
                }
                if (stillAlpha < 1f) {
                    paint(layer)
                    scheduleFadeStep()
                }
                if (scale != 1f) {
                    scale(1f / scale, pivot = Offset.Zero) { paintStill() }
                } else {
                    paintStill()
                }
            } else if (fade < 1f && handover != null) {
                handover.topLeft = layer.topLeft
                handover.alpha = 1f - fade
                paint(handover)
                layer.alpha = fade
                paint(layer)
                layer.alpha = 1f
                // Nothing else is changing, so the rest of the fade is run
                // from the frame clock; see scheduleFadeStep.
                scheduleFadeStep()
            } else {
                if (handover != null) {
                    requireGraphicsContext().releaseGraphicsLayer(handover)
                    handoverLayer = null
                    handoverStartedAt = 0L
                }
                paint(layer)
            }

            needsRecord
        } else {
            false
        }
    }

    private var captureReader: SharedCaptureReader? = null

    private var layerReads: dev.lelonio.square.ui.glass.backdrop.internal.InverseLayerScope? = null

    /** The glass straight onto the screen, over the picture every pane shares. */
    @androidx.annotation.RequiresApi(33)
    private fun DrawScope.drawShared(glass: SharedGlass) {
        val shown = effectScope.backdropShown?.invoke() ?: 1f
        if (shown < 1f) effectScope.backdropGround?.let { drawRect(it) }
        val shader = glass.shader.asAndroidRuntimeShader()
        val reader = captureReader ?: SharedCaptureReader(::unchanged, ::changing).also { captureReader = it }
        // Drawn twice running, something on it moves: a picture kept of it
        // would be made again each time, and then drawn as well.
        val frame = SharedCaptures.frame
        if (kept && frame - drawnOn <= 1) kept = false
        drawnOn = frame
        if (!glass.clear) {
            // The scale a press puts on the surface is read here, so the page
            // stays where it is while the surface grows over it.
            layerBlock?.let { block ->
                val reads = layerReads ?: dev.lelonio.square.ui.glass.backdrop.internal.InverseLayerScope().also { layerReads = it }
                reads.reset()
                reads.size = size
                reads.density = density
                reads.fontScale = fontScale
                reads.block()
            }
            val sources = backdrop.captureSources ?: return
            if (!reader.read(shader, sources, layoutCoordinates, glass.radius, glass.cloudRadius, glass.weight)) return
            SharedCaptures.unwatch(reader)
        } else {
            reader.leave()
            SharedCaptures.watch(reader)
        }
        shader.setFloatUniform("uOpacity", shown)
        if (glass.clear) {
            drawRect(androidx.compose.ui.graphics.ShaderBrush(shader))
        } else {
            reader.draw(this, shader, Rect(Offset.Zero, size))
        }
    }

    private fun leaveCapture() {
        if (!SharedCaptures.possible) return
        val reader = captureReader ?: return
        reader.leave()
        SharedCaptures.unwatch(reader)
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(IntOffset.Zero, layerBlock = layoutLayerBlock)
        }
    }

    override fun ContentDrawScope.draw() {
        if (effectScope.update(this, backdropScale)) {
            updateEffects()
        }

        onDrawBehind?.invoke(this)
        sharedVersion
        val shared = effectScope.shared
        val rests = resting()
        val contentRecorded = if (rests != RestingGlass.None) {
            if (rests == RestingGlass.Straight) {
                with(backdrop) { drawBackdrop(effectScope, layoutCoordinates, layerBlock) }
            }
            // The layer is as it was left; taken again as the glass wakes up.
            surfaceDirty = true
            true
        } else if (shared != null && SharedCaptures.possible) {
            drawShared(shared)
            true
        } else {
            leaveCapture()
            drawBackdropLayer()
        }
        onDrawSurface?.invoke(this)
        drawContent()
        onDrawFront?.invoke(this)

        exportedBackdrop?.graphicsLayer?.let { layer ->
            if (surfaceDirty || contentRecorded) {
                recordLayer(this@DrawBackdropNode, layer) {
                    onDrawBehind?.invoke(this)
                    if (shared != null && SharedCaptures.possible) drawShared(shared) else drawBackdropLayer()
                    onDrawSurface?.invoke(this)
                    onDrawFront?.invoke(this)
                }
            }
        }
        surfaceDirty = rests != RestingGlass.None
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            if (backdrop.isCoordinatesDependent) {
                // Over one colour it makes no difference where it is.
                if (layoutCoordinates == null || !overFlat()) layoutCoordinates = coordinates
            } else {
                if (layoutCoordinates != null) {
                    layoutCoordinates = null
                }
            }
            exportedBackdrop?.layerCoordinates = coordinates
        }
    }

    private fun overFlat(): Boolean = sharing && backdrop.captureSources?.all { it.flat } == true

    override fun onObservedReadsChanged() {
        surfaceDirty = true
        invalidateDrawCache()
    }

    fun invalidateDrawCache() {
        observeEffects()
    }

    private fun observeEffects() {
        observeReads { updateEffects() }
        // A layer takes a new effect as it is. The shared glass is drawn with
        // its values as they were then, so new ones have to be drawn.
        if (sharing) sharedVersion++
    }

    /**
     * Counts the changes of the shared glass, read as it is drawn. Not
     * invalidateDraw: that is for the layer round this node, and the pane is
     * drawn in the one it puts its content on.
     */
    private var sharedVersion by androidx.compose.runtime.mutableIntStateOf(0)

    private fun updateEffects() {
        if (!isRenderEffectSupported()) return

        effectScope.sharesCapture = backdropScale == 1f && loopBucket == null &&
            backdrop.captureSources != null && SharedCaptures.availableTo(requireView())
        effectScope.apply(effects)
        sharing = effectScope.shared != null
        graphicsLayer?.renderEffect = effectScope.renderEffect
        val newPadding = effectScope.padding
        if (newPadding != padding) {
            padding = newPadding
            surfaceDirty = true
        }
    }

    override fun onAttach() {
        val graphicsContext = requireGraphicsContext()
        graphicsLayer = graphicsContext.createGraphicsLayer()

        surfaceDirty = true
        observeEffects()
    }

    override fun onDetach() {
        val graphicsContext = requireGraphicsContext()
        graphicsLayer?.let { layer ->
            graphicsContext.releaseGraphicsLayer(layer)
            graphicsLayer = null
        }
        handoverLayer?.let { layer ->
            graphicsContext.releaseGraphicsLayer(layer)
            handoverLayer = null
        }
        clearLoopPool()
        leaveCapture()

        effectScope.reset()
        layoutCoordinates = null
        exportedBackdrop?.layerCoordinates = null
        recordedBackdropVersion = null
        recordedBackdropOffset = null
        recordedBackdropSize = IntSize.Zero
    }
}

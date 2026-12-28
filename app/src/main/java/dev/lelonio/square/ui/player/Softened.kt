package dev.lelonio.square.ui.player

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil

/**
 * What it is put on, out of focus by [radius] pixels, asked as it is drawn.
 *
 * As `Modifier.blur`, but drawn small and enlarged. The blur that comes on
 * behind an open panel fills the screen and has another radius on every frame
 * of its way, so each of them drew the picture at full size, read all of it to
 * blur it and wrote all of it again. Past the first few pixels of radius there
 * is nothing left in it that a smaller copy does not hold as well.
 */
internal fun Modifier.softened(radius: () -> Float): Modifier = this then SoftenedElement(radius)

/** From this radius on, in pixels, half the size is enough. */
private const val HALF_FROM = 5f

/** And from this one a quarter. */
private const val QUARTER_FROM = 14f

/** The half pixel the platform adds to a blur's spread, as a radius. */
private const val SPREAD_ON_TOP = 0.87f

private class SoftenedElement(val radius: () -> Float) : ModifierNodeElement<SoftenedNode>() {
    override fun create() = SoftenedNode(radius)

    override fun update(node: SoftenedNode) {
        node.radius = radius
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "softened"
    }

    override fun equals(other: Any?) = other is SoftenedElement && other.radius === radius

    override fun hashCode() = radius.hashCode()
}

private class SoftenedNode(var radius: () -> Float) : DrawModifierNode, Modifier.Node() {
    private var layer: GraphicsLayer? = null

    /**
     * The blurred picture, kept. A blur is worked out for the part of the screen
     * that is being drawn and again when that is another one, so words running
     * over it had it made anew on every frame, though nothing in it had changed.
     */
    private var kept: GraphicsLayer? = null

    override fun ContentDrawScope.draw() {
        val soft = radius()
        if (soft <= 0f || size.minDimension < 1f) {
            release()
            drawContent()
            return
        }
        val parts = when {
            soft < HALF_FROM -> 1f
            soft < QUARTER_FROM -> 2f
            else -> 4f
        }
        val small = IntSize(ceil(size.width / parts).toInt(), ceil(size.height / parts).toInt())
        // Down to whole pixels and back by the same: the last row and column are
        // filled, and the blur does not read past them into nothing.
        val across = small.width / size.width
        val down = small.height / size.height
        val into = layer ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
        into.record(size = small) {
            scale(across, down, Offset.Zero) { this@draw.drawContent() }
        }
        into.clip = true
        // The platform reads a radius as a little more than it says, half a
        // pixel of spread on top; at a quarter of the size that would be two.
        val extra = SPREAD_ON_TOP * (1f - across)
        into.renderEffect = BlurEffect(soft * across - extra, soft * down - extra, TileMode.Clamp)
        val picture = kept ?: requireGraphicsContext().createGraphicsLayer().also {
            it.compositingStrategy = CompositingStrategy.Offscreen
            kept = it
        }
        picture.record(size = small) { drawLayer(into) }
        scale(1f / across, 1f / down, Offset.Zero) { drawLayer(picture) }
    }

    private fun release() {
        layer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        layer = null
        kept?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        kept = null
    }

    override fun onDetach() = release()
}

package dev.lelonio.square.ui.components

import android.graphics.RenderNode
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.draw
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import kotlin.math.ceil

/**
 * Has what moves inside count as a change of this much of the screen only.
 *
 * A layer that is moved, scaled or faded makes the renderer draw again what lies
 * under it, and it goes by the bounds of the views and nodes round it for how much
 * that is. The layers of Compose have none it can go by, clipped or not: they are
 * clipped along an outline, which it does not look at. So a word lifted by a pixel
 * had the whole window drawn again. A node of the platform's own is clipped to its
 * bounds, and what is in it stays within them.
 *
 * Cuts off what is drawn beyond the bounds. Of use only for what moves by a
 * layer's properties; anything drawn anew makes the window new as well.
 */
fun Modifier.changesWithin(): Modifier =
    if (Build.VERSION.SDK_INT >= 29) this then ChangesWithinElement else this

@RequiresApi(29)
private data object ChangesWithinElement : ModifierNodeElement<ChangesWithinNode>() {
    override fun create() = ChangesWithinNode()

    override fun update(node: ChangesWithinNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "changesWithin"
    }
}

@RequiresApi(29)
private class ChangesWithinNode : Modifier.Node(), DrawModifierNode {
    private val bounds = RenderNode("ChangesWithin")

    override fun ContentDrawScope.draw() {
        val content = this
        val onto = drawContext.canvas.nativeCanvas
        val width = ceil(size.width).toInt()
        val height = ceil(size.height).toInt()
        if (!onto.isHardwareAccelerated || width <= 0 || height <= 0) {
            drawContent()
            return
        }
        bounds.setPosition(0, 0, width, height)
        val into = bounds.beginRecording(width, height)
        try {
            draw(this, layoutDirection, Canvas(into), size) { content.drawContent() }
        } finally {
            bounds.endRecording()
        }
        onto.drawRenderNode(bounds)
    }

    override fun onDetach() = bounds.discardDisplayList()
}

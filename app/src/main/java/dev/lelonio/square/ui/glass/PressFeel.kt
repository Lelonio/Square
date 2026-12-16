package dev.lelonio.square.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import kotlinx.coroutines.launch

/**
 * The give of [pressable] for everything that is simply clickable: in place of
 * the ripple, what is held goes down a little, shaded, and springs back.
 *
 * Drawn only, so nothing is laid out again for it.
 */
object PressFeel : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        PressFeelNode(interactionSource)

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = -1
}

private class PressFeelNode(
    private val source: InteractionSource,
) : Modifier.Node(), DrawModifierNode {
    private val down = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            // One at a time, so a quick tap is still seen to go all the way
            // down before it comes back; see pressable.
            source.interactions.collect { event ->
                when (event) {
                    is PressInteraction.Press -> down.animateTo(
                        1f,
                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = IN),
                    )

                    is PressInteraction.Release, is PressInteraction.Cancel -> down.animateTo(
                        0f,
                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = OUT),
                    )
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val held = down.value.coerceIn(0f, 1f)
        if (held <= 0f) {
            drawContent()
            return
        }
        scale(1f - (1f - SCALE) * held) {
            this@draw.drawContent()
            // Grey, which shows on a light page and on a dark one.
            drawRect(Color.Gray.copy(alpha = SHADE * held))
        }
    }
}

private const val IN = 900f
private const val OUT = 320f
private const val SCALE = 0.97f
private const val SHADE = 0.14f

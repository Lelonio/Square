package dev.lelonio.square.ui.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import dev.lelonio.square.ui.glass.backdrop.Backdrop

/**
 * Clear glass: the player's controls without the blur and the bending, which
 * over a still, soft ground show next to nothing and cost the most. Their
 * edges, their light, the melting into one another and the press stay.
 */
object PlayerGlass {
    /** Whether the player is showing something still enough to go without. */
    var clear by mutableStateOf(false)

    /** [clear] as it is once the player has arrived; see SteadyGlass. */
    var steady by mutableStateOf(false)

    /** A panel in place of the cover: there nothing keeps its glass. */
    var panelOpen by mutableStateOf(false)
}

val LocalInPlayer = staticCompositionLocalOf { false }

private val LocalKeepGlass = compositionLocalOf { false }

private val LocalSteadyGlass = compositionLocalOf { false }
private val LocalOnPane = compositionLocalOf { false }

/**
 * For what would be seen changing: it keeps the glass it will have on arrival
 * for the whole of the way, rather than going clear for the travel.
 */
@Composable
fun SteadyGlass(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSteadyGlass provides true, content = content)
}

/**
 * For glass that sits on another pane. Full glass shows what is behind both,
 * so the two never add up; clear glass is laid over, and its film on top of
 * the other's stood out as a lighter disc.
 */
@Composable
fun OnPane(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalOnPane provides true, content = content)
}

/** Whether a clear pane here leaves the film to the pane under it. */
@Composable
fun filmless(): Boolean = LocalOnPane.current

/** For the few controls over the cover itself, which keep their glass there. */
@Composable
fun KeepGlass(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalKeepGlass provides true, content = content)
}

/**
 * For a control whose glass is all there is of it (the karaoke and a cappella
 * dials): clear, it was not there at all.
 */
@Composable
fun FullGlass(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalInPlayer provides false, content = content)
}

/** Whether a pane here is to be clear. */
@Composable
fun clearGlass(): Boolean =
    LocalInPlayer.current &&
        (if (LocalSteadyGlass.current) PlayerGlass.steady else PlayerGlass.clear) &&
        (!LocalKeepGlass.current || PlayerGlass.panelOpen)

/** A control keeping its glass among clear ones cannot share their group's. */
@Composable
fun keepsOwnGlass(): Boolean =
    LocalKeepGlass.current && PlayerGlass.clear && !PlayerGlass.panelOpen

/**
 * What clear glass looks at: nothing, so nothing of the screen is recorded for
 * it. The one all but invisible dot keeps the layer from being left out.
 */
internal object ClearBackdrop : Backdrop {
    override val captureSources = emptyList<dev.lelonio.square.ui.glass.backdrop.backdrops.LayerBackdrop>()
    override val isCoordinatesDependent: Boolean = false

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        drawRect(Color(0x01000000))
    }
}

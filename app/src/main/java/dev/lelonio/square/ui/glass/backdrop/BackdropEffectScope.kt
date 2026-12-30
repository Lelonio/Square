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

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

sealed interface BackdropEffectScope : Density, RuntimeShaderCache {

    val size: Size

    val layoutDirection: LayoutDirection

    val shape: Shape

    /**
     * Vendored addition: the fraction of the surface's real size the effects are
     * working on, when the backdrop was recorded at a reduced resolution.
     *
     * [size] is already reported in that reduced grid. Anything an effect
     * derives from [shape] is not — a corner radius in dp converts at the full
     * density — so a shape's geometry has to be brought into the same grid by
     * hand. See the lens.
     */
    val contentScale: Float

    var padding: Float

    var renderEffect: RenderEffect?

    /**
     * Vendored addition: how long a capture held while the page moves may go
     * before it is taken again, in milliseconds; null for the default. Set by
     * an effect whose result changes slowly with the page under it.
     */
    var holdRefreshMillis: Float?

    /** How much of what is sampled is shown, 0 to 1, read as the surface is drawn. Null is all of it. */
    var backdropShown: (() -> Float)?

    /** What the surface is made of, solid, while less than all of [backdropShown]. */
    var backdropGround: androidx.compose.ui.graphics.Color?

    /**
     * Vendored addition: whether this surface can read the page from a
     * [SharedCapture] rather than from a layer of its own. An effect that can
     * work from one puts itself in [shared] and leaves [renderEffect] alone.
     */
    val sharesCapture: Boolean

    /** The glass drawn from a shared picture, in place of the recorded layer. */
    var shared: SharedGlass?

    /**
     * Vendored addition: whether the end of a hold fades from the old capture
     * to the new one. Off for an effect that draws shapes of its own inside
     * the capture (a blend group): there the old capture is the old outlines,
     * and fading out of them showed a copy of the controls where they were
     * halfway through the player's opening.
     */
    var handsOver: Boolean
}

/** What a surface needs to be drawn from a [SharedCapture]; see [BackdropEffectScope.shared]. */
class SharedGlass(
    internal val shader: RuntimeShader,
    /** The page's blur in the surface's pixels, as the platform's radius. */
    internal val radius: Float,
    /** The frost's, or nothing where there is none. */
    internal val cloudRadius: Float = 0f,
    /** How much more, or less, the page's bright parts count in its blur. */
    internal val weight: Float = 1f,
    /** Whether the glass reads nothing from behind it at all. */
    internal val clear: Boolean = false,
)

internal abstract class BackdropEffectScopeImpl : BackdropEffectScope, RuntimeShaderCache {

    override var density: Float = 1f
    override var fontScale: Float = 1f
    override var size: Size = Size.Unspecified
    override var layoutDirection: LayoutDirection = LayoutDirection.Ltr
    override var padding: Float = 0f
    override var contentScale: Float = 1f
    override var renderEffect: RenderEffect? = null
    override var holdRefreshMillis: Float? = null
    override var backdropShown: (() -> Float)? = null
    override var backdropGround: androidx.compose.ui.graphics.Color? = null
    override var handsOver: Boolean = true
    override var sharesCapture: Boolean = false
    override var shared: SharedGlass? = null

    private val runtimeShaderCache = RuntimeShaderCacheImpl()

    override fun obtainRuntimeShader(key: String, string: String): RuntimeShader {
        return runtimeShaderCache.obtainRuntimeShader(key, string)
    }

    // Vendored change: [contentScale] reports the size the effects actually operate
    // on when the backdrop layer is recorded at a reduced resolution, so shader
    // geometry (e.g. the lens size uniform) matches the layer's pixel grid.
    fun update(scope: DrawScope, contentScale: Float = 1f): Boolean {
        val newDensity = scope.density
        val newFontScale = scope.fontScale
        val newSize = if (contentScale != 1f) scope.size * contentScale else scope.size
        val newLayoutDirection = scope.layoutDirection

        val changed = newDensity != density ||
                newFontScale != fontScale ||
                newSize != size ||
                newLayoutDirection != layoutDirection ||
                contentScale != this.contentScale

        if (changed) {
            density = newDensity
            fontScale = newFontScale
            size = newSize
            layoutDirection = newLayoutDirection
            this.contentScale = contentScale
        }

        return changed
    }

    fun apply(effects: BackdropEffectScope.() -> Unit) {
        padding = 0f
        renderEffect = null
        holdRefreshMillis = null
        backdropShown = null
        backdropGround = null
        handsOver = true
        shared = null
        effects()
    }

    fun reset() {
        density = 1f
        fontScale = 1f
        size = Size.Unspecified
        layoutDirection = LayoutDirection.Ltr
        padding = 0f
        renderEffect = null
        shared = null
        runtimeShaderCache.clear()
    }
}

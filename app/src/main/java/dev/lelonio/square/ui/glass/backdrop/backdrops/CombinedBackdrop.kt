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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import dev.lelonio.square.ui.glass.backdrop.Backdrop

@Composable
fun rememberCombinedBackdrop(
    backdrop1: Backdrop,
    backdrop2: Backdrop
): Backdrop {
    return remember(backdrop1, backdrop2) {
        Combined2Backdrops(backdrop1, backdrop2)
    }
}

@Composable
fun rememberCombinedBackdrop(
    backdrop1: Backdrop,
    backdrop2: Backdrop,
    backdrop3: Backdrop
): Backdrop {
    return remember(backdrop1, backdrop2, backdrop3) {
        Combined3Backdrops(backdrop1, backdrop2, backdrop3)
    }
}

@Composable
fun rememberCombinedBackdrop(vararg backdrops: Backdrop): Backdrop {
    return remember(*backdrops) {
        CombinedBackdrops(*backdrops)
    }
}

@Immutable
private class Combined2Backdrops(
    val backdrop1: Backdrop,
    val backdrop2: Backdrop
) : Backdrop, VersionedBackdrop {

    override val isCoordinatesDependent: Boolean =
        backdrop1.isCoordinatesDependent || backdrop2.isCoordinatesDependent

    override val combinedVersion: Int?
        get() {
            val v1 = backdropVersionOf(backdrop1) ?: return null
            val v2 = backdropVersionOf(backdrop2) ?: return null
            return 31 * v1 + v2
        }

    override fun primaryLayerBackdrop(): LayerBackdrop? =
        primaryLayerOf(backdrop1) ?: primaryLayerOf(backdrop2)

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?
    ) {
        with(backdrop1) { drawBackdrop(density, coordinates, layerBlock) }
        with(backdrop2) { drawBackdrop(density, coordinates, layerBlock) }
    }
}

@Immutable
private class Combined3Backdrops(
    val backdrop1: Backdrop,
    val backdrop2: Backdrop,
    val backdrop3: Backdrop
) : Backdrop, VersionedBackdrop {

    override val isCoordinatesDependent: Boolean =
        backdrop1.isCoordinatesDependent ||
                backdrop2.isCoordinatesDependent ||
                backdrop3.isCoordinatesDependent

    override val combinedVersion: Int?
        get() {
            val v1 = backdropVersionOf(backdrop1) ?: return null
            val v2 = backdropVersionOf(backdrop2) ?: return null
            val v3 = backdropVersionOf(backdrop3) ?: return null
            return 31 * (31 * v1 + v2) + v3
        }

    override fun primaryLayerBackdrop(): LayerBackdrop? =
        primaryLayerOf(backdrop1) ?: primaryLayerOf(backdrop2) ?: primaryLayerOf(backdrop3)

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?
    ) {
        with(backdrop1) { drawBackdrop(density, coordinates, layerBlock) }
        with(backdrop2) { drawBackdrop(density, coordinates, layerBlock) }
        with(backdrop3) { drawBackdrop(density, coordinates, layerBlock) }
    }
}

@Immutable
private class CombinedBackdrops(
    vararg val backdrops: Backdrop
) : Backdrop, VersionedBackdrop {

    override val isCoordinatesDependent: Boolean =
        backdrops.any { it.isCoordinatesDependent }

    override val combinedVersion: Int?
        get() {
            var hash = 1
            for (b in backdrops) {
                val v = backdropVersionOf(b) ?: return null
                hash = 31 * hash + v
            }
            return hash
        }

    override fun primaryLayerBackdrop(): LayerBackdrop? {
        for (b in backdrops) {
            primaryLayerOf(b)?.let { return it }
        }
        return null
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?
    ) {
        backdrops.forEach { backdrop ->
            with(backdrop) { drawBackdrop(density, coordinates, layerBlock) }
        }
    }
}

internal interface VersionedBackdrop {
    val combinedVersion: Int?
    fun primaryLayerBackdrop(): LayerBackdrop?
}

/**
 * A backdrop's content version, or null when it cannot be known.
 *
 * Only a single layer's. A combined backdrop's parts do not all count up when
 * what they show changes: given a version made of theirs, the player's buttons
 * kept the glass of the tab they were last drawn over when another opened, the
 * same buttons black over the queue and grey over the cover. Null keeps them
 * drawn afresh, as before.
 */
internal fun backdropVersionOf(backdrop: Backdrop): Int? = when (backdrop) {
    is LayerBackdrop -> backdrop.contentVersion
    else -> null
}

internal fun primaryLayerOf(backdrop: Backdrop): LayerBackdrop? = when (backdrop) {
    is LayerBackdrop -> backdrop
    is VersionedBackdrop -> backdrop.primaryLayerBackdrop()
    else -> null
}

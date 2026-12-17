package dev.lelonio.square.ui.glass.backdrop

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import dev.lelonio.square.ui.glass.backdrop.backdrops.emptyBackdrop
import dev.lelonio.square.ui.glass.backdrop.internal.ShapeProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Verifies value equality on [ShapeProvider] and the backdrop modifier elements
 * so unchanged recompositions skip [DrawBackdropNode.update] and avoid
 * invalidating captured glass layers, while changes to [frozen],
 * [heldWhileMoving], or [loopBucket] still propagate.
 */
class BackdropEqualityTest {

    @Test
    fun shapeProviderEqualsMatchesSameLambdaAndRejectsDistinctLambdas() {
        val shapeBlock: () -> Shape = { RectangleShape }
        val otherBlock: () -> Shape = { RectangleShape }

        val first = ShapeProvider(shapeBlock)
        val second = ShapeProvider(shapeBlock)
        val different = ShapeProvider(otherBlock)

        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        assertNotEquals(first, different)
    }

    @Test
    fun drawBackdropModifierEqualsForStableInputsAndDetectsFreezeOrBucketChanges() {
        val backdrop = emptyBackdrop()
        val shape: () -> Shape = { RectangleShape }
        val effects: BackdropEffectScope.() -> Unit = {}
        val frozenA: () -> Boolean = { false }
        val frozenB: () -> Boolean = { true }
        val heldA: () -> Boolean = { false }
        val heldB: () -> Boolean = { true }
        val bucketA: () -> Int = { 0 }
        val bucketB: () -> Int = { 1 }

        val base1 = Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = shape,
            effects = effects,
            frozen = frozenA,
            heldWhileMoving = heldA,
            loopBucket = bucketA,
        )
        val base2 = Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = shape,
            effects = effects,
            frozen = frozenA,
            heldWhileMoving = heldA,
            loopBucket = bucketA,
        )
        assertEquals(base1, base2)
        assertEquals(base1.hashCode(), base2.hashCode())

        val changedFrozen = Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = shape,
            effects = effects,
            frozen = frozenB,
            heldWhileMoving = heldA,
            loopBucket = bucketA,
        )
        val changedHeld = Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = shape,
            effects = effects,
            frozen = frozenA,
            heldWhileMoving = heldB,
            loopBucket = bucketA,
        )
        val changedBucket = Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = shape,
            effects = effects,
            frozen = frozenA,
            heldWhileMoving = heldA,
            loopBucket = bucketB,
        )

        assertNotEquals(base1, changedFrozen)
        assertNotEquals(base1, changedHeld)
        assertNotEquals(base1, changedBucket)
    }

    @Test
    fun drawPlainBackdropModifierEqualsForStableInputsAndDetectsFreezeChanges() {
        val backdrop = emptyBackdrop()
        val shape: () -> Shape = { RectangleShape }
        val effects: BackdropEffectScope.() -> Unit = {}
        val frozenA: () -> Boolean = { false }
        val frozenB: () -> Boolean = { true }

        val first = Modifier.drawPlainBackdrop(
            backdrop = backdrop,
            shape = shape,
            effects = effects,
            frozen = frozenA,
        )
        val second = Modifier.drawPlainBackdrop(
            backdrop = backdrop,
            shape = shape,
            effects = effects,
            frozen = frozenA,
        )
        val changed = Modifier.drawPlainBackdrop(
            backdrop = backdrop,
            shape = shape,
            effects = effects,
            frozen = frozenB,
        )

        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        assertNotEquals(first, changed)
    }
}

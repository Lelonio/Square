package dev.lelonio.square.playback.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ChangesTest {
    @Test fun aChangeSaidTwiceIsOne() {
        val changes = Changes()
        val first = changes.of("a", 1)
        assertEquals(first, changes.of("a", 1))
        // The state first, its count after.
        val second = changes.of("b", 1)
        assertNotEquals(first, second)
        assertEquals(second, changes.of("b", 2))
        // The count first.
        val third = changes.of("c", 3)
        assertEquals(third, changes.of("c", 3))
        assertNotEquals(second, third)
    }

    @Test fun theSameSongAgainIsAnother() {
        val changes = Changes()
        val first = changes.of("a", 1)
        assertNotEquals(first, changes.of("a", 2))
    }

    /** Loaded again from its start, when Soloist came back with the network. */
    @Test fun soloistCountingAnewOnTheSameSongIsNoChange() {
        val changes = Changes()
        val was = changes.of("a", 7)
        changes.again("a", 1)
        assertEquals(was, changes.of("a", 1))
        assertNotEquals(was, changes.of("b", 2))
    }
}

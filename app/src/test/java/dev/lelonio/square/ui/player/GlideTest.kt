package dev.lelonio.square.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GlideTest {
    private val glide = Glide()

    /** Read in steps of forty milliseconds, drawn in steps of a frame. */
    @Test fun stepsAreDrawnAsARun() {
        var last = glide.next(0, 0.0, 1f)
        for (frame in 1..300) {
            val at = frame * 8.0
            val shown = glide.next((at / 40).toLong() * 40, at, 1f)
            if (frame > 60) assertTrue("frame $frame: $last then $shown", shown - last in 2..14)
            if (frame > 60) assertTrue(abs(shown - (at - 20)) < 20)
            last = shown
        }
    }

    @Test fun aSeekIsFollowedAtOnce() {
        glide.next(1_000, 0.0, 1f)
        assertEquals(60_000, glide.next(60_000, 8.0, 1f))
        assertEquals(500, glide.next(500, 16.0, 1f))
    }

    @Test fun musicThatWaitsIsWaitedFor() {
        for (frame in 0..200) glide.next(5_000, frame * 8.0, 1f)
        assertEquals(5_000.0, glide.next(5_000, 201 * 8.0, 1f).toDouble(), 2.0)
    }
}

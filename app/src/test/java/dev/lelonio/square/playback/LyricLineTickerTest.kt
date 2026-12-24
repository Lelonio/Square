package dev.lelonio.square.playback

import dev.lelonio.square.data.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricLineTickerTest {
    private val lines = listOf(
        LyricLine(startTimeMs = 1_000, text = "one"),
        LyricLine(startTimeMs = 3_000, text = " "),
        LyricLine(startTimeMs = 5_000, text = "two"),
    )

    @Test fun aLineIsShownFromItsOwnTimeAndTheNextOneIsWaitedFor() {
        assertEquals(null to 1_000L, LyricLineTicker.lineAt(lines, 999))
        assertEquals("one" to 3_000L, LyricLineTicker.lineAt(lines, 1_000))
        assertEquals(null to 5_000L, LyricLineTicker.lineAt(lines, 3_100))
        assertEquals("two" to null, LyricLineTicker.lineAt(lines, 60_000))
    }
}

package dev.lelonio.square.backend.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcLibTest {

    @Test fun aSongWithNoTimesShowsItsPlainWords() {
        val found = LrcLib.parseJson("""{"duration":200,"syncedLyrics":null,"plainLyrics":"One\nTwo"}""")!!
        assertFalse(found.synced)
        assertEquals(listOf("One", "Two"), found.lines.map { it.text })
    }

    @Test fun aSongWithTimesShowsThose() {
        val found = LrcLib.parseJson("""{"syncedLyrics":"[00:01.00] One\n[00:02.00] Two","plainLyrics":"One\nTwo"}""")!!
        assertTrue(found.synced)
        assertEquals(listOf(1_000L, 2_000L), found.lines.map { it.startTimeMs })
    }

    @Test fun aSongWithNeitherHasNone() {
        assertNull(LrcLib.parseJson("""{"syncedLyrics":null,"plainLyrics":null}"""))
    }
}

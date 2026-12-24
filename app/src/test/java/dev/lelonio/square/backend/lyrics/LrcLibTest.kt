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

    private fun item(title: String, seconds: Int, words: String, timed: Boolean = true) = org.json.JSONObject()
        .put("trackName", title).put("duration", seconds)
        .put("syncedLyrics", if (timed) "[00:01.00] $words" else org.json.JSONObject.NULL)
        .put("plainLyrics", words)

    private fun pick(durationMs: Long, vararg items: org.json.JSONObject) =
        LrcLib.pick(org.json.JSONArray(items.toList()), "Home", durationMs)?.lines?.single()?.text

    @Test fun aSearchTakesTheVersionNearestInLength() {
        assertEquals("ours", pick(200_000, item("Home", 197, "near"), item("Home", 201, "ours"), item("Home", 320, "live")))
    }

    @Test fun aSearchDoesNotTakeAnotherSong() {
        assertNull(pick(200_000, item("Home", 320, "live"), item("Home Again", 260, "other")))
        assertEquals("plain", pick(200_000, item("Home", 320, "live"), item("Home", 200, "plain", timed = false)))
        // With no length to go by, the title has to be the song's.
        assertEquals("ours", pick(0, item("Home Again", 260, "other"), item("Home", 200, "ours")))
    }

    @Test fun aSongWithNeitherHasNone() {
        assertNull(LrcLib.parseJson("""{"syncedLyrics":null,"plainLyrics":null}"""))
    }
}

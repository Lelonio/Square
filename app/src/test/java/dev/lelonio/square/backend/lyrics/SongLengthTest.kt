package dev.lelonio.square.backend.lyrics

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Words of another version of the song are not the song's (#268). */
class SongLengthTest {
    private fun hit(isrc: String, title: String, artist: String, seconds: Double) = JSONObject()
        .put("isrc", isrc).put("title", title).put("artist", artist).put("duration", seconds)

    private val alors = JSONArray()
        .put(hit("RADIO", "Alors on danse (Radio Edit)", "Stromae", 206.253))
        .put(hit("EXTENDED", "Alors on danse (Extended Mix)", "Stromae", 221.267))
        .put(hit("OTHER", "Papaoutai", "Stromae", 234.0))
        .put(hit("COVER", "Alors on danse", "Somebody Else", 235.0))

    @Test fun leavesOutEveryVersionOfAnotherLength() {
        assertNull(LrcRed.pick(alors, "Alors on danse", "Stromae", 235_000))
    }

    @Test fun takesTheVersionThatIsAsLong() {
        assertEquals("RADIO", LrcRed.pick(alors, "Alors on danse", "Stromae", 207_000))
        assertEquals("EXTENDED", LrcRed.pick(alors, "Alors on danse", "Stromae", 222_000))
    }

    @Test fun goesByTheNamesWhereNoLengthIsKnown() {
        assertEquals("RADIO", LrcRed.pick(alors, "Alors on danse", "Stromae", 0))
    }

    @Test fun readsNamesPastTheirPunctuation() {
        val hits = JSONArray().put(hit("GNR", "Sweet Child O\u2019 Mine", "Guns N\u2019 Roses", 356.0))
        assertEquals("GNR", LrcRed.pick(hits, "Sweet Child O' Mine", "Guns N' Roses", 355_000))
    }

    @Test fun readsNamesPastAccentsAndAlphabets() {
        val halo = JSONArray().put(hit("HALO", "Halo", "Beyonce", 261.0))
        assertEquals("HALO", LrcRed.pick(halo, "Halo", "Beyonc\u00e9", 262_000))
        val love = JSONArray().put(hit("LOVE", "First Love", "\u5b87\u591a\u7530\u30d2\u30ab\u30eb", 258.0))
        assertEquals("LOVE", LrcRed.pick(love, "First Love", "Hikaru Utada", 257_000))
    }

    @Test fun appleMusicLeavesThemOutToo() {
        fun release(url: String, seconds: Int, timing: String) = JSONObject()
            .put("lyricsUrl", "https://x/$url").put("duration", seconds).put("timing_type", timing)
        val results = listOf(release("extended", 221, "word"), release("same", 236, "line"))
        assertEquals("https://x/same", Lossless.pick(results, 235_000))
        assertNull(Lossless.pick(results.take(1), 235_000))
        assertEquals("https://x/extended", Lossless.pick(results, 0))
    }
}

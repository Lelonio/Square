package dev.lelonio.square.backend.youtube

import dev.lelonio.square.backend.youtube.PlaylistEntries.Entry
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistEntriesTest {
    private fun ids(entries: List<Entry>) = entries.map { it.id }

    @Test fun aSongInTheListTwiceHasBothItsEntriesInOrder() {
        val entries = PlaylistEntries()
        entries.read("PL", listOf(Entry("a", "1") to "a", Entry("b", "2") to "b", Entry("a", "3") to "a"))
        assertEquals(listOf("1", "3"), ids(entries.of("PL", "a")))
        assertEquals(listOf("2"), ids(entries.of("PL", "b")))
        assertEquals(emptyList<String>(), ids(entries.of("other", "a")))
    }

    @Test fun aVideoShownAsASongIsFoundUnderBoth() {
        val entries = PlaylistEntries()
        entries.read("PL", listOf(Entry("video", "1") to "song", Entry("song", "2") to "song"))
        assertEquals(listOf("1", "2"), ids(entries.of("PL", "song")))
        assertEquals(listOf("1"), ids(entries.of("PL", "video")))
    }

    @Test fun anEntryTakenOutIsGoneUnderBothItsNames() {
        val entries = PlaylistEntries()
        entries.read("PL", listOf(Entry("video", "1") to "song", Entry("song", "2") to "song"))
        entries.remove("PL", listOf(Entry("video", "1")))
        assertEquals(listOf("2"), ids(entries.of("PL", "song")))
        assertEquals(emptyList<String>(), ids(entries.of("PL", "video")))
    }

    @Test fun readingAgainReplacesOnlyThatList() {
        val entries = PlaylistEntries()
        entries.read("PL", listOf(Entry("a", "1") to "a"))
        entries.read("PL2", listOf(Entry("a", "9") to "a"))
        entries.read("PL", listOf(Entry("b", "2") to "b"))
        assertEquals(emptyList<String>(), ids(entries.of("PL", "a")))
        assertEquals(listOf("9"), ids(entries.of("PL2", "a")))
    }
}

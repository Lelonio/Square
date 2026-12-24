package dev.lelonio.square.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SavedPlaybackTest {

    private fun queue(size: Int, index: Int, order: List<Int>? = null) = SavedPlayback(
        tracks = List(size) { CatalogTrack(uri = "spotify:track:$it", name = "$it", artist = "") },
        shuffleOrder = order,
        index = index,
        positionMs = 0,
    )

    @Test fun keepsTheTrackPlayingInALongQueue() {
        for (index in listOf(0, 49, 50, 199, 200, 237, 243)) {
            val kept = queue(244, index).trimmed()
            assertEquals(200, kept.tracks.size)
            assertEquals("spotify:track:$index", kept.tracks[kept.index].uri)
        }
    }

    @Test fun keepsMostOfWhatIsStillToCome() {
        val kept = queue(1000, 500).trimmed()
        assertEquals("spotify:track:450", kept.tracks.first().uri)
        assertEquals("spotify:track:649", kept.tracks.last().uri)
    }

    @Test fun leavesAShortOrShuffledQueueAsItIs() {
        val short = queue(200, 150)
        assertSame(short, short.trimmed())
        val shuffled = queue(300, 250, order = (0 until 300).reversed().toList())
        assertSame(shuffled, shuffled.trimmed())
    }
}

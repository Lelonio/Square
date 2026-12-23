package dev.lelonio.square.playback

import org.junit.Assert.*
import org.junit.Test

class PlayQueueTest {
    private fun track(id: String, queued: Boolean = false) =
        PlayQueue.Track("spotify:track:$id", id, "artist", durationMs = 1000, artworkUri = null, queued = queued)

    private fun queueOf(count: Int, current: Int = 0) =
        PlayQueue().apply { replace((0 until count).map { track("$it") }, current) }

    private val PlayQueue.titles get() = items.map { it.title }
    private val PlayQueue.playing get() = items[currentIndex].title

    @Test fun moveDownPlacesTrackWhereMedia3SaysAndKeepsPlaying() {
        val queue = queueOf(6, current = 1)
        queue.move(2, 3, 4)
        assertEquals(listOf("0", "1", "3", "4", "2", "5"), queue.titles)
        assertEquals("1", queue.playing)
    }

    @Test fun moveUpAndMovingThePlayingTrack() {
        val queue = queueOf(6, current = 2)
        queue.move(5, 6, 3)
        assertEquals(listOf("0", "1", "2", "5", "3", "4"), queue.titles)
        assertEquals("2", queue.playing)
        queue.move(2, 3, 4)
        assertEquals("2", queue.playing)
        assertEquals(4, queue.currentIndex)
    }

    @Test fun moveWhileShuffledKeepsTheShuffleAndTheRestOfTheOrder() {
        val queue = queueOf(20, current = 0)
        queue.setShuffled(true)
        val before = queue.titles
        queue.move(7, 8, 2)
        val expected = before.toMutableList().apply { add(2, removeAt(7)) }
        assertEquals(expected, queue.titles)
        assertTrue(queue.isShuffled)
    }

    @Test fun ids_followEntriesThroughMovesAndDuplicates() {
        val queue = PlayQueue()
        queue.replace(listOf(track("a"), track("b"), track("a")), 0)
        val ids = queue.entries.map { it.id }
        assertEquals(3, ids.toSet().size)
        queue.move(0, 1, 2)
        assertEquals(listOf(ids[1], ids[2], ids[0]), queue.entries.map { it.id })
        assertEquals(ids[0], queue.idAt(queue.currentIndex))
    }

    /** A shuffled queue handed over from Soloist, already in the order it plays. */
    @Test fun aQueueHandedOverShuffledKeepsItsOrderAndGoesBackToTheListsOwn() {
        val queue = PlayQueue()
        queue.replace(listOf("3", "0", "4", "a", "2", "a", "1").map { track(it) }, 2)
        val uris = listOf("0", "1", "a", "2", "3", "4", "a").map { "spotify:track:$it" }
        queue.markShuffled(uris)
        assertTrue(queue.isShuffled)
        assertEquals(listOf("3", "0", "4", "a", "2", "a", "1"), queue.titles)
        assertEquals("4", queue.playing)
        assertEquals(uris, queue.originalTracks.map { it.uri })
        queue.setShuffled(false)
        assertEquals(listOf("0", "1", "a", "2", "3", "4", "a"), queue.titles)
        assertEquals("4", queue.playing)
    }

    @Test fun removingAroundThePlayingTrackKeepsIt() {
        val queue = queueOf(6, current = 3)
        queue.remove(0, 2)
        assertEquals("3", queue.playing)
        queue.remove(2, 4)
        assertEquals(listOf("2", "3"), queue.titles)
        assertEquals("3", queue.playing)
    }

    @Test fun removingThePlayingTrackStaysAtItsPlace() {
        val queue = queueOf(5, current = 2)
        queue.remove(2, 3)
        assertEquals("3", queue.playing)
    }

    @Test fun addingBeforeThePlayingTrackPushesItDown() {
        val queue = queueOf(3, current = 1)
        queue.add(0, listOf(track("x"), track("y")))
        assertEquals("1", queue.playing)
        queue.add(queue.currentIndex, listOf(track("z")))
        assertEquals("1", queue.playing)
    }

    @Test fun insertNextQueuesInOrderAfterThePlayingTrack() {
        val queue = queueOf(4, current = 1)
        queue.insertNext(listOf(track("x")))
        queue.insertNext(listOf(track("y")))
        assertEquals(listOf("0", "1", "x", "y", "2", "3"), queue.titles)
        assertTrue(queue.items[2].queued && queue.items[3].queued)
    }

    @Test fun shuffleKeepsPlayingTrackFirstAndQueuedRightAfter() {
        val queue = queueOf(10, current = 4)
        queue.insertNext(listOf(track("x")))
        queue.setShuffled(true)
        assertEquals(0, queue.currentIndex)
        assertEquals("4", queue.playing)
        assertEquals("x", queue.items[1].title)
        assertEquals(11, queue.items.size)
    }

    @Test fun unshuffleRestoresOrderAfterEditsMadeWhileShuffled() {
        val queue = queueOf(10, current = 0)
        queue.setShuffled(true)
        val removed = queue.items[3].title
        queue.remove(3, 4)
        queue.move(5, 6, 1)
        queue.insertNext(listOf(track("x")))
        queue.setShuffled(false)
        assertFalse(queue.isShuffled)
        val expected = (0 until 10).map { "$it" }.filter { it != removed }.toMutableList()
            .apply { add(indexOf(queue.playing) + 1, "x") }
        assertEquals(expected, queue.titles)
    }

    @Test fun savedShuffleComesBackAsItWas() {
        val queue = queueOf(12, current = 5)
        queue.setShuffled(true)
        queue.insertNext(listOf(track("x")))
        queue.remove(6, 7)
        val order = queue.shuffleOrder!!
        val tracks = queue.originalTracks
        val shuffled = queue.titles

        val restored = PlayQueue()
        restored.replace(tracks, 0)
        restored.applyShuffleOrder(order)
        assertEquals(shuffled, restored.titles)
        assertTrue(restored.isShuffled)
    }

    @Test fun notShuffledHasNoShuffleOrder() {
        val queue = queueOf(4)
        assertNull(queue.shuffleOrder)
        assertEquals(queue.items, queue.originalTracks)
    }

    /** Given only the downloads for want of a network, and then the rest again. */
    @Test fun whatWasLeftOutOfTheQueueGoesBackToItsPlace() {
        val whole = (0 until 6).map { track("$it") }
        val given = setOf("1", "4").map { "spotify:track:$it" }.toSet()
        val queue = PlayQueue()
        queue.replace(listOf(whole[1], whole[4]), 1)
        assertTrue(queue.fill(whole, given, emptyList()))
        assertEquals(listOf("0", "1", "2", "3", "4", "5"), queue.titles)
        assertEquals("4", queue.playing)
        assertFalse(queue.fill(whole, whole.map { it.uri }.toSet(), emptyList()))
    }

    @Test fun whatChangedInTheQueueMeanwhileStaysChanged() {
        val whole = (0 until 6).map { track("$it") }
        val given = setOf("1", "3", "4").map { "spotify:track:$it" }.toSet()
        val queue = PlayQueue()
        queue.replace(listOf(whole[1], whole[3], whole[4]), 0)
        queue.remove(1, 2)
        queue.insertNext(listOf(track("x")))
        queue.fill(whole, given, emptyList())
        assertEquals(listOf("0", "1", "x", "2", "4", "5"), queue.titles)
        assertEquals("1", queue.playing)
    }

    @Test fun aShuffledQueueFilledUpStillGoesBackToTheListsOwnOrder() {
        val order = (0 until 5).map { track("$it") }
        val whole = listOf("3", "0", "4", "2", "1").map { track(it) }
        val queue = PlayQueue()
        queue.replace(listOf(whole[1], whole[3]), 0)
        queue.markShuffled(order.map { it.uri })
        queue.fill(whole, setOf(whole[1].uri, whole[3].uri), order.map { it.uri })
        assertEquals(whole.map { it.title }, queue.titles)
        queue.setShuffled(false)
        assertEquals(order.map { it.title }, queue.titles)
        assertEquals("0", queue.playing)
    }

    @Test fun aLengthFoundOutLaterIsOnlyForSongsWithoutOne() {
        val queue = PlayQueue()
        queue.replace(listOf(track("a").copy(durationMs = 0), track("b"), track("a").copy(durationMs = 0)), 1)
        val ids = queue.entries.map { it.id }
        assertTrue(queue.learnDuration("spotify:track:a", 5000))
        assertFalse(queue.learnDuration("spotify:track:b", 5000))
        assertEquals(listOf(5000L, 1000L, 5000L), queue.items.map { it.durationMs })
        assertEquals(ids, queue.entries.map { it.id })
        assertEquals("b", queue.playing)
    }
}

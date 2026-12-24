package dev.lelonio.square.playback.core

import dev.lelonio.square.playback.core.Turns.Command
import dev.lelonio.square.playback.core.Turns.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnsTest {

    /**
     * Soloist as it was seen to behave on a phone (2.1.1, December 2026): a
     * skip starts the song it goes to, paused before or not; songs queued by
     * hand come first and are gone once reached; its order is its own.
     */
    private class Phone(private val order: List<String>, private val files: Set<String>) {
        var state = Turns.State()
        val heard = mutableListOf<String>()
        private val hand = ArrayDeque<String>()
        private var at = 0
        private var now = order[0]
        private var serial = 0
        var playing = false
        var audible = true
        var fileUri: String? = null
        var filePlaying = false
        var fileAgain = false

        fun queue(uri: String) { hand.addLast(uri) }

        fun send(event: Event) {
            val step = Turns.step(state, event) { it in files }
            state = step.state
            step.commands.forEach(::run)
            assertFalse("both heard at once", playing && audible && filePlaying)
        }

        private fun say() = send(Event.Soloist(now, serial, playing))

        fun start() { playing = true; say(); note() }

        private fun note() {
            val sounding = if (filePlaying) fileUri else now.takeIf { playing && audible }
            sounding?.let { heard += it }
        }

        fun songEnds() {
            if (filePlaying) send(Event.FileEnded(fileUri!!)) else { move(1); say() }
            note()
        }

        fun press(event: Event) { send(event); note() }

        fun pressedElsewhere(play: Boolean) { playing = play; say() }

        private fun move(by: Int) {
            serial++
            playing = true
            if (by > 0 && hand.isNotEmpty()) { now = hand.removeFirst(); return }
            at = (at + by).coerceIn(order.indices)
            now = order[at]
        }

        private fun run(command: Command) {
            when (command) {
                Command.SoloistPlay -> if (!playing) { playing = true; say() }
                Command.SoloistPause -> if (playing) { playing = false; say() }
                Command.SoloistNext -> { move(1); say() }
                Command.SoloistPrevious -> { move(-1); say() }
                is Command.SoloistHeard -> audible = command.heard
                is Command.FileLoad -> { fileUri = command.uri; filePlaying = command.play; fileAgain = command.again }
                Command.FilePlay -> filePlaying = true
                Command.FilePause -> filePlaying = false
                Command.FileStop -> { fileUri = null; filePlaying = false }
                is Command.SoloistSeek, is Command.FileSeek -> Unit
            }
        }
    }

    private val songs = (1..30).map { "spotify:track:$it" }
    private fun song(n: Int) = "spotify:track:$n"

    /** "One" and "Goodbyes" without end: every song of the order once, files among them. */
    @Test fun aShuffledListIsHeardWholeWhateverIsDownloaded() {
        val order = songs.shuffled(java.util.Random(7))
        val phone = Phone(order, setOf(order[1], order[2], order[9], order[20], order[29]))
        phone.start()
        repeat(order.size - 1) { phone.songEnds() }
        assertEquals(order, phone.heard)
    }

    @Test fun skippingThroughFilesKeepsTheOrder() {
        val phone = Phone(songs, setOf(song(2), song(3), song(5)))
        phone.start()
        repeat(9) { phone.press(Event.Next) }
        assertEquals(songs.take(10), phone.heard)
    }

    @Test fun aDownloadQueuedByHandIsHeardAndTheListGoesOn() {
        val phone = Phone(songs, setOf("spotify:track:x"))
        phone.start()
        phone.queue("spotify:track:x")
        phone.queue("spotify:track:y")
        repeat(4) { phone.songEnds() }
        assertEquals(listOf(song(1), "spotify:track:x", "spotify:track:y", song(2), song(3)), phone.heard)
    }

    /** Stuck on loading, the second time the same download was queued. */
    @Test fun theSameDownloadTwiceInARowIsHeardTwice() {
        val phone = Phone(songs, setOf("spotify:track:x"))
        phone.start()
        repeat(2) { phone.queue("spotify:track:x") }
        repeat(3) { phone.songEnds() }
        assertEquals(listOf(song(1), "spotify:track:x", "spotify:track:x", song(2)), phone.heard)
    }

    @Test fun pauseAndPlayAreTheFiles() {
        val phone = Phone(songs, setOf(song(1)))
        phone.start()
        assertTrue(phone.filePlaying)
        assertFalse(phone.playing)
        phone.send(Event.Pause)
        assertFalse(phone.filePlaying)
        phone.send(Event.Play)
        assertTrue(phone.filePlaying)
        assertFalse(phone.playing)
    }

    @Test fun aPlayOnAnotherDevicePlaysTheFile() {
        val phone = Phone(songs, setOf(song(1)))
        phone.start()
        phone.send(Event.Pause)
        phone.pressedElsewhere(play = true)
        assertTrue(phone.filePlaying)
        assertFalse(phone.playing)
    }

    @Test fun aPauseOnAnotherDeviceIsKept() {
        val phone = Phone(songs, emptySet())
        phone.start()
        phone.pressedElsewhere(play = false)
        assertFalse(phone.state.want)
    }

    @Test fun aFileThatWillNotPlayIsStreamed() {
        val phone = Phone(songs, setOf(song(1)))
        phone.start()
        phone.send(Event.FileFailed(song(1)))
        assertTrue(phone.playing && phone.audible)
        assertFalse(phone.filePlaying)
    }

    @Test fun aFileOfThePhonesOwnThatWillNotPlayIsPassed() {
        val local = "spotify:local:a:b:c:10"
        val phone = Phone(listOf(local) + songs, setOf(local))
        phone.start()
        phone.send(Event.FileFailed(local))
        assertEquals(song(1), phone.state.uri)
        assertTrue(phone.playing && phone.audible)
    }

    @Test fun repeatOneRepeatsAFile() {
        val phone = Phone(songs, setOf(song(1)))
        phone.start()
        phone.send(Event.RepeatOne(true))
        assertFalse(phone.fileAgain)
        phone.songEnds()
        assertEquals(listOf(song(1), song(1)), phone.heard)
        // From its beginning, wherever it was taken up.
        assertTrue(phone.fileAgain)
    }

    @Test fun previousWellIntoAFileIsItsStart() {
        val phone = Phone(songs, setOf(song(2)))
        phone.start()
        phone.press(Event.Next)
        val step = Turns.step(phone.state, Event.Previous(20_000)) { it == song(2) }
        assertEquals(listOf<Command>(Command.FileSeek(0)), step.commands)
        phone.press(Event.Previous(500))
        assertEquals(song(1), phone.heard.last())
    }

    /** The end of a song already left says nothing about the one playing. */
    @Test fun aLateEndIsNotTheNextSongs() {
        val phone = Phone(songs, setOf(song(1), song(2)))
        phone.start()
        phone.press(Event.Next)
        phone.send(Event.FileEnded(song(1)))
        assertEquals(song(2), phone.state.uri)
    }

    /** Soloist says it plays before it says what: not a play to be undone. */
    @Test fun soloistStartingItsNextSongIsNotPaused() {
        val phone = Phone(songs, setOf(song(1)))
        phone.start()
        val moving = Turns.step(phone.state, Event.FileEnded(song(1))) { it == song(1) }.state
        val step = Turns.step(moving, Event.Soloist(song(1), moving.serial, playing = true)) { it == song(1) }
        assertEquals(emptyList<Command>(), step.commands)
    }

    @Test fun aPauseBetweenTwoSongsHoldsTheNext() {
        val phone = Phone(songs, setOf(song(1)))
        phone.start()
        val moving = Turns.step(phone.state, Event.FileEnded(song(1))) { it == song(1) }.state
        val paused = Turns.step(moving, Event.Pause) { it == song(1) }
        assertEquals(emptyList<Command>(), paused.commands)
        val next = Turns.step(paused.state, Event.Soloist(song(2), moving.serial + 1, playing = false)) { it == song(1) }
        assertTrue(Command.SoloistPause in next.commands)
    }
}

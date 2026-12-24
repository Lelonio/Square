package dev.lelonio.square.playback.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileVoiceTest {
    private val sent = mutableListOf<String>()
    private val said = mutableListOf<Turns.Event>()
    private var clock = 1_000L

    private val voice = FileVoice(
        post = { it() },
        heard = { said += it },
        changed = {},
        engine = object : FileVoice.Engine {
            override fun load(uri: String, play: Boolean, positionMs: Long, contextUri: String) {
                sent += "load $uri $play $positionMs $contextUri"
            }
            override fun play() { sent += "play" }
            override fun pause() { sent += "pause" }
            override fun stop() { sent += "stop" }
            override fun seek(positionMs: Long) { sent += "seek $positionMs" }
        },
        now = { clock },
        line = { it.run() },
    )

    @Test fun itsPlaceRunsOnlyWhileItPlays() {
        voice.load("a", true, 0, "list")
        clock += 500
        assertEquals(0, voice.position())
        voice.onEngine("playing", "a", 0)
        clock += 2_000
        assertEquals(2_000, voice.position())
        voice.onEngine("paused", "a", 2_100)
        clock += 9_000
        assertEquals(2_100, voice.position())
    }

    @Test fun aWordAboutAnotherSongIsNotHeard() {
        voice.load("a", true, 0, null)
        voice.load("b", true, 0, null)
        voice.onEngine("end_of_track", "a", 0)
        assertTrue(said.isEmpty())
        voice.onEngine("end_of_track", "b", 0)
        assertEquals(listOf<Turns.Event>(Turns.Event.FileEnded("b")), said)
    }

    /** Its end is said a crossfade early: its output shut then, there was no crossfade. */
    @Test fun itIsHeardToItsEndAfterSayingItIsOver() {
        voice.load("a", true, 0, null)
        voice.onEngine("playing", "a", 0)
        voice.onEngine("end_of_track", "a", 0)
        assertFalse(voice.playing)
        assertTrue(voice.sounding)
        voice.leave()
        assertTrue(voice.sounding)
        voice.stop()
        assertFalse(voice.sounding)
    }

    @Test fun pausedItIsNotHeard() {
        voice.load("a", true, 0, null)
        voice.onEngine("playing", "a", 0)
        voice.onEngine("paused", "a", 10)
        assertFalse(voice.sounding)
    }

    /** The network gone and back in the middle of a song: another was loaded in its place. */
    @Test fun aRebuiltEngineGoesOnWithTheSongFromWhereItWas() {
        voice.load("a", true, 0, "list")
        voice.onEngine("playing", "a", 0)
        clock += 30_000
        voice.onEngine("stopped", "a", 0)
        assertFalse(voice.playing)
        clock += 4_000
        voice.rebuilt()
        assertEquals("load a true 30000 list", sent.last())
    }

    @Test fun aRebuiltEngineLeavesAPausedSongPaused() {
        voice.load("a", true, 0, null)
        voice.onEngine("playing", "a", 0)
        voice.pause()
        voice.onEngine("paused", "a", 5_000)
        voice.rebuilt()
        assertEquals("load a false 5000 ", sent.last())
    }

    @Test fun withNoSongARebuiltEngineIsOwedNothing() {
        voice.load("a", true, 0, null)
        voice.stop()
        sent.clear()
        voice.rebuilt()
        assertNull(voice.uri)
        assertTrue(sent.isEmpty())
    }

    /** librespot's song made this voice's as it plays: no load, and its words heard. */
    @Test fun anAdoptedSongIsNotLoaded() {
        voice.adopt("a", 40_000, "list")
        assertTrue(sent.isEmpty())
        clock += 1_000
        assertEquals(41_000, voice.position())
        voice.onEngine("end_of_track", "a", 0)
        assertEquals(listOf<Turns.Event>(Turns.Event.FileEnded("a")), said)
    }

    /** With an output to ask, its place is what is heard, and a seek is held until its music is. */
    @Test fun itsPlaceIsWhatIsHeard() {
        var last = 3L
        var heard: Pair<Long, Long>? = null
        val voice = FileVoice(
            post = { it() }, heard = {}, changed = {},
            engine = object : FileVoice.Engine {
                override fun load(uri: String, play: Boolean, positionMs: Long, contextUri: String) = Unit
                override fun play() = Unit
                override fun pause() = Unit
                override fun stop() = Unit
                override fun seek(positionMs: Long) = Unit
            },
            ear = object : FileVoice.Ear {
                override fun place(uri: String, since: Long) = heard?.takeIf { it.first > since }?.second
                override fun last() = last
            },
            now = { clock },
            line = { it.run() },
        )
        voice.load("a", true, 0, null)
        voice.onEngine("playing", "a", 0)
        clock += 400
        assertEquals(0, voice.position())
        last = 4
        heard = 4L to 120L
        assertEquals(120, voice.position())
        voice.onEngine("position", "a", 900)
        assertEquals(120, voice.position())
        voice.seek(60_000)
        assertEquals(60_000, voice.position())
        heard = 5L to 60_010L
        assertEquals(60_010, voice.position())
    }
}

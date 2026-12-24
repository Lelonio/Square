package dev.lelonio.square.playback.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeardClockTest {
    private val clock = HeardClock()
    private var written = 0L

    /** [ms] of music in, out at once at [tempo], but for [behind] ms the effects have. */
    private fun play(ms: Double, tempo: Double = 1.0, behind: Double = 0.0) {
        clock.took(ms)
        written += (ms / tempo * RATE).toLong()
        clock.wrote(written, clock.taken() - behind)
    }

    private fun heardAfter(ms: Int) = clock.heard(ms * RATE)

    @Test fun whatIsHeardIsBehindWhatIsWrittenByTheBuffer() {
        repeat(100) { play(10.0) }
        assertEquals(1_000.0, clock.taken(), 0.01)
        assertEquals(500.0, heardAfter(500), 0.01)
        assertEquals(505.0, heardAfter(505), 0.01)
        assertEquals(1_000.0, heardAfter(4_000), 0.01)
    }

    /** At half again the tempo, a second of sound is a second and a half of the song. */
    @Test fun aTempoIsTheMusicsOwn() {
        repeat(100) { play(15.0, tempo = 1.5) }
        assertEquals(750.0, heardAfter(500), 0.5)
    }

    /** What the stretcher and the separator hold is taken and not yet written. */
    @Test fun theEffectsHoldIsNotHeard() {
        repeat(50) { play(10.0, behind = 40.0) }
        assertEquals(460.0, heardAfter(500), 0.01)
    }

    /** Dropped at a seek: never heard, and no time of the next music. */
    @Test fun emptiedItGoesOnFromTheNextMusic() {
        repeat(100) { play(10.0) }
        clock.emptied()
        written = 0
        assertEquals(1_000.0, heardAfter(0), 0.01)
        repeat(10) { play(10.0) }
        assertEquals(1_050.0, heardAfter(50), 0.01)
    }

    @Test fun aSongsTimeIsFromWhereItsMusicBegan() {
        clock.at("a", 30_000.0)
        repeat(100) { play(10.0) }
        clock.at("b", 0.0)
        repeat(100) { play(10.0) }
        assertEquals(30_400L, clock.placeIn("a", 400 * RATE))
        // Coming, and not heard yet: at its start.
        assertEquals(0L, clock.placeIn("b", 400 * RATE))
        assertEquals(250L, clock.placeIn("b", 1_250 * RATE))
        assertNull(clock.placeIn("c", 0))
    }

    /** A seek: the place said before it is not where the song is any more. */
    @Test fun aPlaceSaidBeforeASeekIsNotTheSongs() {
        clock.at("a", 0.0)
        repeat(100) { play(10.0) }
        val before = clock.lastPlace()
        assertNull(clock.placeIn("a", 500 * RATE, before))
        clock.emptied()
        written = 0
        clock.at("a", 90_000.0)
        repeat(20) { play(10.0) }
        assertEquals(90_100L, clock.placeIn("a", 100 * RATE, before))
    }

    /** The first of a song dropped at a gate still shut from the one before, and some of its middle. */
    @Test fun musicDroppedOnTheWayInMovesTheSongOn() {
        clock.at("a", 0.0)
        clock.missed(80.0)
        repeat(20) { play(10.0) }
        assertEquals(180L, clock.placeIn("a", 100 * RATE))
        clock.missed(40.0)
        repeat(20) { play(10.0) }
        assertEquals(180L, clock.placeIn("a", 100 * RATE))
        assertEquals(420L, clock.placeIn("a", 300 * RATE))
    }

    /** More pieces than are remembered: the oldest are long heard. */
    @Test fun anHourIsNoFurtherOffThanAMinute() {
        clock.at("a", 0.0)
        repeat(360_000) { play(10.0) }
        assertEquals(3_599_500L, clock.placeIn("a", 3_599_500 * RATE))
    }

    @Test fun aPauseIsWhereTheTrackStoppedAndWaitsThereForTheSound() {
        val speaker = Speaker(48_000)
        // A second in, on headphones a quarter of a second away.
        assertEquals(36_000L, speaker.heard(48_000, 250, true))
        assertEquals(48_000L, speaker.heard(48_000, 250, false))
        // Played again: silence until the way is full, then on from there.
        assertEquals(48_000L, speaker.heard(52_800, 250, true))
        assertEquals(52_800L, speaker.heard(64_800, 250, true))
    }

    private companion object {
        const val RATE = 48L
    }
}

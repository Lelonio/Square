package dev.lelonio.square.playback.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StampsTest {
    private val stamps = Stamps()
    private var wall = 10_000.0
    private var music = 0.0

    /** [ms] of music, played by the engine in tens as it goes. */
    private fun play(ms: Int, stamped: Boolean = true) = repeat(ms / 10) {
        if (stamped) stamps.stamp(wall, music)
        wall += 10
        music += 10
    }

    private fun at(atWall: Double, now: Double = music) = stamps.musicAt(atWall, now, 1.0)

    @Test fun aMomentIsThePieceOfMusicItWasPlayedAt() {
        play(1_000)
        assertEquals(505.0 to true, at(10_505.0))
    }

    /** Its music still in the FIFO: reckoned, and then known. */
    @Test fun aMomentAheadOfTheMusicIsSettledWhenItComes() {
        play(1_000)
        val (reckoned, known) = at(11_200.0)
        assertEquals(1_200.0, reckoned, 20.0)
        assertFalse(known)
        play(300)
        assertEquals(1_200.0 to true, at(11_200.0))
    }

    /** However long it waited, it played nothing meanwhile. */
    @Test fun aWaitIsNotMusic() {
        play(1_000)
        wall += 5_000
        play(1_000)
        assertEquals(990.0, at(14_000.0).first, 10.0)
        assertEquals(1_500.0, at(16_500.0).first, 10.0)
    }

    @Test fun pausedItIsWhereItStopped() {
        play(1_000)
        stamps.still(wall + 1, music)
        assertEquals(1_000.0 to true, at(60_000.0))
        // Its last piece told of only now, with the first of the play.
        stamps.stamp(wall, music)
        assertEquals(1_000.0 to true, at(60_000.0))
        wall = 60_100.0
        play(300)
        assertEquals(1_000.0, at(60_000.0).first, 10.0)
        assertEquals(1_200.0, at(60_300.0).first, 10.0)
    }

    /** The old song goes on alone for three seconds: the next one is at its start all along. */
    @Test fun theOldSongsEndIsNoneOfTheNewOnes() {
        play(1_000)
        stamps.gap(wall, music)
        val skipped = wall
        assertEquals(music to false, at(skipped))
        play(3_000, stamped = false)
        stamps.sound(music)
        assertEquals(4_000.0 to true, at(skipped + 20).let { it.first to true })
        play(1_000)
        assertEquals(4_000.0, at(skipped + 1_000).first, 0.0)
        assertEquals(4_500.0, at(skipped + 3_500).first, 10.0)
        assertEquals(4_000.0, stamps.partStart(4_500.0), 0.0)
        assertTrue(stamps.partStart(500.0) == 0.0)
    }

    /**
     * A skip: the next song said to be at its start as the old one is dropped,
     * and again, a third of a second out, once its music is coming.
     */
    @Test fun aSongIsPlacedByItsFirstSampleNotByTheWordThatComesWithIt() {
        play(1_000)
        stamps.gap(wall, music)
        stamps.word(0, wall + 6)
        play(600, stamped = false)
        stamps.sound(music)
        play(330)
        stamps.word(4, wall)
        val said = wall
        play(100)
        // Position nothing at 1600: position four is four on.
        assertEquals(1_604.0 to true, stamps.place(4, said, music, 1.0))
    }

    /**
     * A seek into music the engine already has: it says where it is only once
     * that is going, half a second of it gone out at once.
     */
    @Test fun aSeekSaidOnlyWithItsMusicIsPlacedByTheEnginesClock() {
        play(1_000)
        stamps.gap(wall, music)
        wall += 110
        stamps.sound(music)
        repeat(50) {
            wall += 0.1
            stamps.stamp(wall, music)
            music += 10
        }
        val said = wall
        stamps.word(147_528, said)
        play(300)
        // It had been playing for five milliseconds, not for five hundred.
        assertEquals(1_000.0 + 5, stamps.place(147_528, said, music, 1.0).first, 12.0)
    }

    /** The first sound after a pause: the song goes on, it does not begin. */
    @Test fun aPlayAfterAPauseIsNoBeginning() {
        play(1_000)
        stamps.gap(wall, music)
        stamps.word(0, wall)
        stamps.sound(music)
        play(5_000)
        stamps.sound(music)
        assertEquals(1_000.0, stamps.partStart(music), 0.0)
        assertEquals(0, stamps.moves)
    }

    /** The first sound was still the old song's; the engine's own comes later. */
    @Test fun aBeginningFoundLaterMovesTheSong() {
        play(1_000)
        stamps.gap(wall, music)
        stamps.word(0, wall)
        stamps.sound(music)
        val moves = stamps.moves
        play(700, stamped = false)
        stamps.sound(music, surely = true)
        assertEquals(moves + 1, stamps.moves)
        play(200)
        assertEquals(1_700.0, stamps.place(100, wall - 100, music, 1.0).first - 100, 0.0)
    }
}

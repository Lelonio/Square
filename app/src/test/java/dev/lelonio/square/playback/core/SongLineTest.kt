package dev.lelonio.square.playback.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SongLineTest {
    private val line = SongLine()

    @Test fun theRunsBeginningIsTheMeasureOfTheRest() {
        assertEquals(40_000.0, line.said(0, 40_000.0, 40_000.0), 0.0)
        // A hundred and fifty milliseconds off, as at a pause.
        assertEquals(55_000.0, line.said(15_000, 55_150.0, 40_000.0), 0.0)
        assertEquals(55_000.0, line.reckoned(15_000, 54_880.0, 40_000.0), 0.0)
    }

    /** Empty buffers filled at once: the word that comes with the music is of long after it. */
    @Test fun theFirstWordsOfARunAreFurtherOff() {
        line.said(0, 40_000.0, 40_000.0)
        assertEquals(40_005.0, line.said(5, 40_690.0, 40_000.0), 0.0)
        // With the voice being separated, which takes two seconds in at once.
        assertEquals(40_007.0, line.said(7, 42_159.0, 40_000.0), 0.0)
    }

    @Test fun aSeekStartsAnotherRun() {
        line.said(0, 40_000.0, 40_000.0)
        assertEquals(50_000.0, line.said(90_000, 50_000.0, 50_000.0), 0.0)
        assertEquals(51_000.0, line.said(91_000, 51_120.0, 50_000.0), 0.0)
    }

    /** One song running into the next: no break in the music, and another place. */
    @Test fun aSongRunIntoIsPlacedByItsOwnWords() {
        line.said(0, 40_000.0, 40_000.0)
        assertEquals(240_100.0, line.said(100, 240_100.0, 40_000.0), 0.0)
        // Told twice, a hundred apart: between the two.
        assertEquals(250_050.0, line.said(10_000, 250_100.0, 40_000.0), 0.0)
    }

    /** Said while the music stood still: no clock has a part in it. */
    @Test fun aWordOfAPauseIsExact() {
        line.said(100, 240_207.0, 40_000.0)
        assertEquals(266_010.0, line.said(26_020, 266_010.0, 40_000.0, sure = true), 0.0)
        assertEquals(270_000.0 - 10, line.said(30_000, 270_080.0, 40_000.0), 0.0)
    }

    @Test fun afterMusicLostTheNextWordIsTaken() {
        line.said(0, 40_000.0, 40_000.0)
        line.broken()
        assertEquals(50_300.0, line.said(10_000, 50_300.0, 40_000.0), 0.0)
    }
}

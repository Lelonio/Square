package dev.lelonio.square.playback.core

/**
 * Which piece of music a moment of the wall clock was, for an engine that says
 * where its song is as a position and the time it was there. See
 * docs/playback-clock.md.
 *
 * The music says it itself: every piece comes with the moment the engine took
 * the one before it to be played. Music is counted as the output counts it, in
 * milliseconds since it was made (see [HeardClock]).
 */
class Stamps(private val line: SongLine = SongLine()) {
    private val wall = DoubleArray(SIZE)
    private val music = DoubleArray(SIZE)
    private var next = 0
    private var count = 0

    /** The engine has been paused since this moment, and any later one is where it stopped. */
    private var stillSince = Double.NaN
    private val still: Boolean get() = !stillSince.isNaN()

    /** The last pause, over at [restedTo]: a word of any moment in it is exact. */
    private var restedFrom = Double.NaN
    private var restedTo = Double.NaN

    /**
     * Music that is not the engine's song, from [from] to [to]: the end of the
     * song before, still dissolving after a skip or a seek while the next one
     * loads. The engine is at the start of the next all along.
     */
    private class Gap(val wall: Double, val from: Double, var to: Double?) {
        /** When the engine played the first of what comes after it. */
        var overAt = Double.NaN
    }
    private val gaps = ArrayDeque<Gap>()

    /** The engine's last words on its song: a position, and the moment it was there. */
    private val words = ArrayDeque<Pair<Long, Double>>()

    /** Counts the times a song's beginning turned out to be later than thought: what was placed by it is to be placed again. */
    var moves = 0
        private set

    /** All the music before [atMusic] had been played, for the engine, at [atWall]. */
    fun stamp(atWall: Double, atMusic: Double) = synchronized(this) {
        if (count > 0) {
            val last = (next - 1 + SIZE) % SIZE
            // The same moment said again, or a clock set back.
            if (atWall <= wall[last]) {
                if (atWall < wall[last] - CLOCK_SET_MS) count = 0 else return@synchronized
            } else if (atWall - wall[last] > PIECE_MS * 4 && atMusic > music[last]) {
                // It waited, and then played this piece: not slowly all along.
                add(atWall - PIECE_MS, music[last])
            }
        }
        // The last piece before a pause is only told of with the first after it.
        gaps.lastOrNull()?.let { gap ->
            val to = gap.to
            if (to != null && gap.overAt.isNaN() && atMusic > to) gap.overAt = atWall - PIECE_MS
        }
        if (atWall > stillSince) {
            restedFrom = stillSince
            restedTo = atWall - PIECE_MS
            stillSince = Double.NaN
        }
        add(atWall, atMusic)
    }

    private fun add(atWall: Double, atMusic: Double) {
        wall[next] = atWall
        music[next] = atMusic
        next = (next + 1) % SIZE
        if (count < SIZE) count++
    }

    /** The engine paused before [atWall], all its music up to [atMusic] here. */
    fun still(atWall: Double, atMusic: Double) = synchronized(this) {
        if (count > 0) music[(next - 1 + SIZE) % SIZE] = atMusic
        stillSince = atWall
    }

    /** What the engine was playing was dropped at [atWall], at [atMusic]: its next song or place is still to come. */
    fun gap(atWall: Double, atMusic: Double) = synchronized(this) {
        gaps.addLast(Gap(atWall, atMusic, null))
        if (gaps.size > GAPS) gaps.removeFirst()
    }

    /**
     * The first of the engine's next music is at [atMusic]: where the song was
     * said to be meanwhile is there, to the sample. The word that comes with
     * the music is a third of a second out, the engine's clock starting with
     * it and the first of it going out as fast as it can.
     *
     * [surely], when the engine's side marked that sound: one heard before it
     * was still the old music. Otherwise the first counts, and one after a mere
     * pause is no beginning.
     */
    fun sound(atMusic: Double, surely: Boolean = false) = synchronized(this) {
        val gap = gaps.lastOrNull() ?: return@synchronized
        val to = maxOf(gap.from, atMusic)
        if (gap.to == to || (gap.to != null && !surely)) return@synchronized
        if (gap.to != null) moves++
        gap.to = to
        gap.overAt = Double.NaN
        words.firstOrNull { it.second >= gap.wall - SAID_WITH_MS }?.let { line.said(it.first, to, to) }
    }

    /** The engine says its song was at [positionMs] at [atWall]. */
    fun word(positionMs: Long, atWall: Double) = synchronized(this) {
        words.addLast(positionMs to atWall)
        if (words.size > WORDS) words.removeFirst()
    }

    /**
     * The piece of music that a word, [positionMs] at [atWall], is of, and
     * whether that is known for good; [now] is how far the music has come,
     * passing at [speed].
     */
    fun place(positionMs: Long, atWall: Double, now: Double, speed: Double): Pair<Double, Boolean> = synchronized(this) {
        val (at, known) = musicAt(atWall, now, speed)
        val start = partStart(at)
        // The run's beginning never said: a seek into music it already had
        // starts again at once, and only says so with the music going. Its
        // clock tells how long that had been, where the music, gone out as fast
        // as the buffers took it, is well ahead.
        val gap = gaps.lastOrNull()
        if (known && gap?.to == start && at > start && at - start < SongLine.EARLY_MS && !gap.overAt.isNaN() && !line.placedIn(start)) {
            val since = (atWall - gap.overAt).coerceIn(0.0, at - start)
            return@synchronized line.said(positionMs, start + since, start, sure = true) to true
        }
        val rested = if (still) atWall >= stillSince else atWall >= restedFrom && atWall <= restedTo
        if (known) line.said(positionMs, at, start, sure = rested || at == start) to true else line.reckoned(positionMs, at, start) to false
    }

    /** Music was lost on the way: the engine's next word is taken as it is. */
    fun broken() = line.broken()

    /** Where on the music the engine was at [atWall], and whether it is known for good; see [place]. */
    fun musicAt(atWall: Double, now: Double, speed: Double): Pair<Double, Boolean> = synchronized(this) {
        val gap = gaps.lastOrNull { atWall >= it.wall - SAID_WITH_MS }
            ?: return@synchronized reckon(atWall, now, speed)
        val to = gap.to ?: return@synchronized now to false
        val (at, known) = reckon(atWall, now, speed)
        if (at < to) to to known else at to known
    }

    /** Where the music asked for at [atWall], in another place, began; null while it has not. */
    fun begunSince(atWall: Double): Double? = synchronized(this) {
        gaps.firstOrNull { it.wall >= atWall - SAID_WITH_MS }?.to
    }

    /**
     * Where what the engine plays at [atMusic] began: nothing before it is of
     * the same song, or of the same run of it.
     */
    fun partStart(atMusic: Double): Double = synchronized(this) {
        val gap = gaps.lastOrNull { atMusic >= it.from } ?: return@synchronized 0.0
        minOf(gap.to ?: atMusic, atMusic)
    }

    private fun reckon(atWall: Double, now: Double, speed: Double): Pair<Double, Boolean> {
        if (count == 0) return now to false
        val last = (next - 1 + SIZE) % SIZE
        if (atWall >= wall[last]) {
            if (still) return music[last] to true
            val since = (atWall - wall[last]).coerceAtMost(AHEAD_MAX_MS)
            return music[last] + since * speed to (atWall == wall[last])
        }
        for (back in 1 until count) {
            val i = (last - back + SIZE) % SIZE
            if (wall[i] > atWall) continue
            val after = (i + 1) % SIZE
            return music[i] + (music[after] - music[i]) * (atWall - wall[i]) / (wall[after] - wall[i]) to true
        }
        return music[(next - count + SIZE) % SIZE] to true
    }

    private companion object {
        /** Pieces of ten milliseconds: twenty seconds of them. */
        const val SIZE = 2_048
        const val GAPS = 4
        const val PIECE_MS = 10.0
        const val CLOCK_SET_MS = 1_000.0

        /** How far ahead of the music that is here an engine can be: what the FIFO holds. */
        const val AHEAD_MAX_MS = 500.0

        const val WORDS = 4

        /** A place said this little before the old music was dropped is the next one's already. */
        const val SAID_WITH_MS = 30.0
    }
}

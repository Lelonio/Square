package dev.lelonio.square.playback.core

/**
 * What of the music given to an output has been heard: the one clock the time
 * on screen and the lyrics run on. See docs/playback-clock.md.
 *
 * Music goes in at one end and is heard at the other, some of it held on the
 * way: by the effects, by the track's buffer, by the headphones. Each part of
 * that used to be guessed at by whoever needed the time, and each guess was
 * off by a little of its own. Here every piece written is noted down with how
 * far into the music it goes, so that how many frames have been played says
 * how much of the music has been.
 *
 * All times in milliseconds of music, counted since the output was made and
 * never back: a tempo set by the listener makes them pass faster, a pause
 * stops them.
 */
class HeardClock {

    /** From [at] on the music is [uri]'s, from [positionMs] in it. */
    private class Place(val serial: Long, val at: Double, val uri: String, var positionMs: Double)

    private val lock = Any()
    private var taken = 0.0

    // With [frames] of the track written since it was last empty, the music
    // had got to [music]. The first is the empty track's own.
    private val frames = LongArray(MARKS)
    private val music = DoubleArray(MARKS)
    private var first = 0
    private var count = 1

    private val places = ArrayDeque<Place>()
    private var serial = 0L

    /** Music given to the output, ever. */
    fun taken(): Double = synchronized(lock) { taken }

    fun took(ms: Double) = synchronized(lock) { taken += ms }

    /** [total] frames are written now, and go as far as [upTo] in the music taken. */
    fun wrote(total: Long, upTo: Double) = synchronized(lock) {
        val last = (first + count - 1) % MARKS
        if (total <= frames[last]) return@synchronized
        val to = upTo.coerceIn(music[last], maxOf(music[last], taken))
        if (count == MARKS) {
            first = (first + 1) % MARKS
            count--
        }
        val at = (first + count) % MARKS
        frames[at] = total
        music[at] = to
        count++
    }

    /** The track, and the effects before it, emptied: what they held will not be heard, and the next music goes on from there. */
    fun emptied() = synchronized(lock) {
        first = 0
        count = 1
        frames[0] = 0
        music[0] = taken
    }

    /** How much music has been heard, with [played] frames of the track played since it was last empty. */
    fun heard(played: Long): Double = synchronized(lock) {
        for (k in count - 1 downTo 0) {
            val before = (first + k) % MARKS
            if (frames[before] > played) continue
            if (k == count - 1) return@synchronized music[before]
            val after = (before + 1) % MARKS
            val along = (played - frames[before]).toDouble() / (frames[after] - frames[before])
            return@synchronized music[before] + (music[after] - music[before]) * along
        }
        music[first]
    }

    /** The next music given is [uri]'s, from [positionMs] in it. */
    fun at(uri: String, positionMs: Double) = synchronized(lock) {
        places.addLast(Place(++serial, taken, uri, positionMs))
        if (places.size > PLACES) places.removeFirst()
    }

    /** [ms] of the song were not given after all, dropped on the way in: it is that much further on. */
    fun missed(ms: Double) = synchronized(lock) {
        val last = places.lastOrNull() ?: return@synchronized
        if (last.at == taken) last.positionMs += ms
        else places.addLast(Place(last.serial, taken, last.uri, last.positionMs + taken - last.at + ms))
        if (places.size > PLACES) places.removeFirst()
    }

    /** The last place said so far, for [placeIn]: a song sent for now is one said after it. */
    fun lastPlace(): Long = synchronized(lock) { serial }

    /**
     * Where in [uri] the music heard is, by the places said after [since]: its
     * start while it is only coming, null while nothing of it has been given.
     */
    fun placeIn(uri: String, played: Long, since: Long = 0): Long? = synchronized(lock) {
        val heard = heard(played)
        val own = places.filter { it.uri == uri && it.serial > since }
        val place = own.lastOrNull { it.at <= heard } ?: own.firstOrNull() ?: return@synchronized null
        (place.positionMs + (heard - place.at).coerceAtLeast(0.0)).toLong()
    }

    private companion object {
        /** Pieces of ten to twenty milliseconds: more than any buffer holds. */
        const val MARKS = 1_024
        const val PLACES = 16
    }
}

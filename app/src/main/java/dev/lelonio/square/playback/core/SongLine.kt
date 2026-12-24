package dev.lelonio.square.playback.core

import kotlin.math.abs

/**
 * Where on the music a song's beginning falls, from an engine's words on where
 * the song is. See docs/playback-clock.md.
 *
 * Each word is right to a tenth of a second or two, one way or the other: the
 * engine reckons it by its own clock. The music itself is counted to the
 * sample, and through one unbroken run of it the song's beginning does not
 * move. So the first word of a run settles it, and the later ones only matter
 * when they are of something else: another song, or another place in this one.
 */
class SongLine {
    private var part = Double.NaN
    private var origin = 0.0
    private var words = 0

    /** Whether [origin] is exact, and not only between a few words. */
    private var firm = false

    /**
     * The song said to be at [positionMs] in the piece of music at [at], of the
     * run that began at [partStart]: the piece that position really is in.
     * [sure], when it was said of music standing still, or not begun: exact.
     */
    fun said(positionMs: Long, at: Double, partStart: Double, sure: Boolean = at == partStart): Double = synchronized(this) {
        val told = at - positionMs
        val same = same(told, at, partStart)
        when {
            !same || (!firm && sure) -> {
                part = partStart
                origin = told
                words = 1
                firm = sure
            }
            // Only told of it as it went by: between the words, then.
            !firm && words < WORDS -> {
                words++
                origin += (told - origin) / words
            }
        }
        origin + positionMs
    }

    /** [said], for a piece of music only reckoned yet: further off, and nothing is learned from it. */
    fun reckoned(positionMs: Long, at: Double, partStart: Double): Double = synchronized(this) {
        if (part == partStart && abs(at - positionMs - origin) < EARLY_SLACK_MS) origin + positionMs else at
    }

    /** Whether the run that began at [partStart] has its song placed for good. */
    fun placedIn(partStart: Double): Boolean = synchronized(this) { firm && part == partStart }

    /** Music was lost: the next word starts anew. */
    fun broken() = synchronized(this) { part = Double.NaN }

    private fun same(told: Double, at: Double, partStart: Double): Boolean {
        val slack = if (firm && at - partStart < EARLY_MS) EARLY_SLACK_MS else SLACK_MS
        return part == partStart && abs(told - origin) < slack
    }

    internal companion object {
        /** Further off than an engine's word ever is. */
        const val SLACK_MS = 400.0

        /**
         * But at the beginning of a run its clock starts with the music, and
         * the first of that goes out as fast as whatever is on the way takes
         * it: most of a second at once for the buffers, and two more for the
         * separation of the voice.
         */
        const val EARLY_MS = 6_000.0
        private const val EARLY_SLACK_MS = 4_000.0
        const val WORDS = 8
    }
}

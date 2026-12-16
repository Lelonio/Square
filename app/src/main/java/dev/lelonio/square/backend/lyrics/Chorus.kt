package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.Lyrics

/**
 * Where a song's chorus starts, read off its timed lyrics.
 *
 * A chorus is the passage that comes back: two lines in a row sung again
 * later, word for word. The pair that comes back most often is taken, the
 * earlier one on a tie, and each time it is sung is a place on the progress
 * bar to jump to.
 *
 * Two lines rather than one, because single lines repeat inside a verse too
 * ("yeah", "oh-oh"), and a pair of them seldom does. Lines too short to tell
 * apart are left out of the pairs for the same reason.
 */
object Chorus {

    /** A pair has to come back at least this many times to be a chorus. */
    private const val MIN_TIMES = 2

    /** Shorter lines than this, as letters, say too little to match on. */
    private const val MIN_LETTERS = 6

    /** Two starts closer than this are one chorus sung with its pair twice. */
    private const val MIN_APART_MS = 15_000L

    /** How far before the first word a jump lands, so the line is heard whole. */
    private const val LEAD_MS = 400L

    /** The times, in the song, each chorus starts; empty when there is none. */
    fun starts(lyrics: Lyrics?): List<Long> {
        if (lyrics == null || !lyrics.synced) return emptyList()
        val lines = lyrics.lines.filter { it.startTimeMs != null && it.text.isNotBlank() }
        if (lines.size < 4) return emptyList()

        val keys = lines.map { normalise(it.text) }
        val pairs = LinkedHashMap<String, MutableList<Int>>()
        for (i in 0 until keys.size - 1) {
            val a = keys[i]
            val b = keys[i + 1]
            if (a.length < MIN_LETTERS || b.length < MIN_LETTERS) continue
            pairs.getOrPut("$a\n$b") { mutableListOf() } += i
        }
        val best = pairs.values
            .map { at -> spread(at.map { lines[it].startTimeMs!! }) }
            .filter { it.size >= MIN_TIMES }
            .maxByOrNull { it.size }
            ?: return emptyList()
        return best.map { (it - LEAD_MS).coerceAtLeast(0L) }
    }

    /** The times with any that follow another too closely left out. */
    private fun spread(times: List<Long>): List<Long> {
        val kept = mutableListOf<Long>()
        for (t in times.sorted()) {
            if (kept.isEmpty() || t - kept.last() >= MIN_APART_MS) kept += t
        }
        return kept
    }

    private fun normalise(text: String): String =
        text.lowercase().filter { it.isLetterOrDigit() }
}

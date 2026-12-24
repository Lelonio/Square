package dev.lelonio.square.playback.core

/**
 * How many frames of a track have been heard, from how many the phone has
 * taken off it: between the two is the way to the speaker, a tenth of a second
 * on the phone's own and up to a third to wireless headphones.
 *
 * At a pause what is on its way still comes out, and at a play nothing does
 * until the way is full again: paused, the count is where the track stopped,
 * which is where it goes on from, and it waits there for the sound.
 */
class Speaker(private val rate: Int) {
    private var stoppedAt = 0L

    /** [head] frames are off the track, each [delayMs] before it is heard; it is [playing] or not. */
    fun heard(head: Long, delayMs: Long, playing: Boolean): Long {
        if (!playing) {
            stoppedAt = head
            return head
        }
        return maxOf(head - delayMs * rate / 1000, minOf(stoppedAt, head))
    }

    /** The track emptied: its frames are counted from nothing again. */
    fun emptied() {
        stoppedAt = 0
    }
}

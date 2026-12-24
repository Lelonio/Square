package dev.lelonio.square.ui.player

import kotlin.math.abs

/**
 * A position drawn at every frame out of one read at every frame.
 *
 * What has been heard is known in the pieces the phone's audio takes, tens of
 * milliseconds each, and drawn as read the words would light in little steps.
 * This goes on by the frame's own time and is drawn a little towards the
 * position read each time, either way; far from it, it is on it at once.
 */
internal class Glide {
    private var shown = 0.0
    private var read = Long.MIN_VALUE
    private var readAt = 0.0
    private var frameAt = 0.0

    fun next(position: Long, frameMs: Double, rate: Float): Long {
        val passed = frameMs - frameAt
        frameAt = frameMs
        if (position != read) {
            readAt = frameMs
        }
        val first = read == Long.MIN_VALUE
        read = position
        // Stuck for longer than a piece lasts, the music is waiting: so is this.
        val runs = frameMs - readAt < STILL_MS
        val on = if (runs) shown + passed * rate else shown
        val off = position - on
        shown = if (first || abs(off) > SNAP_MS || passed > SNAP_MS) position.toDouble() else on + off * PULL
        return shown.toLong()
    }

    private companion object {
        const val STILL_MS = 100.0
        const val SNAP_MS = 120.0
        const val PULL = 0.12
    }
}

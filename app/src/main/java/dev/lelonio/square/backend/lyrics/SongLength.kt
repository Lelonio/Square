package dev.lelonio.square.backend.lyrics

import kotlin.math.abs

/**
 * Whether two lengths can be the same recording's, in milliseconds; one that is
 * not known, 0, says nothing against it.
 *
 * YouTube Music and the lyrics archives give the same recording within two or
 * three seconds of each other. Further apart it is an edit, an extended mix or
 * a live take, and its words come at other times.
 */
internal fun sameLength(foundMs: Long, wantedMs: Long): Boolean =
    foundMs <= 0 || wantedMs <= 0 || abs(foundMs - wantedMs) <= LENGTH_SLACK_MS

private const val LENGTH_SLACK_MS = 4_000L

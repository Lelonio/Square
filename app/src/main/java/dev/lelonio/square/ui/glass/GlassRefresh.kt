package dev.lelonio.square.ui.glass

import androidx.compose.runtime.mutableIntStateOf

/**
 * A count every pane of glass takes a fresh picture of what is behind it on.
 *
 * Bumped when the app's window comes back: from behind the notification
 * shade, from another app, from the screen being off. While it was away what
 * the panes sample can be drawn empty, and nothing they watch, where they are
 * or the version of their source, changes on the way back, so they kept a
 * picture of nothing: the player's buttons grey under a purple cover.
 */
object GlassRefresh {
    private val count = mutableIntStateOf(0)

    /** Read in draw, so a bump draws every pane again. */
    val generation: Int get() = count.intValue

    fun bump() {
        count.intValue++
    }
}

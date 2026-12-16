package dev.lelonio.square.playback.soloist

import java.util.concurrent.ConcurrentHashMap

/**
 * How a playlist's page is sorted, in Spotify's own words, for Soloist.
 *
 * Soloist plays only contexts Spotify knows: a list Square made up out of a
 * playlist sorted its way was refused outright ("Link is not a valid list
 * uri"). Spotify's own app sends the playlist itself, with the sort as the
 * context's `sorting.criteria`, and Soloist puts it in that order; these are
 * the criteria it sends, as read from the account's devices.
 *
 * Kept here rather than carried with every queue item: the playlist screen
 * says what it shows, and the player reads it when it sends the play.
 */
object ContextSort {
    const val TITLE = "title,original_index"
    const val ARTIST = "artist_name,album_title,album_disc_number,album_track_number,original_index"
    const val ADDED = "added_at DESC,album_title,album_disc_number,album_track_number,original_index"

    private val byContext = ConcurrentHashMap<String, String>()

    /**
     * Kept on disk as well: a queue put back after a restart is sent again as
     * its context, and without its sort it went on in the playlist's own
     * order rather than the one it had been playing in.
     */
    @Volatile
    private var store: android.content.SharedPreferences? = null

    fun init(context: android.content.Context) {
        val prefs = context.getSharedPreferences("context_sort", android.content.Context.MODE_PRIVATE)
        prefs.all.forEach { (uri, criteria) -> if (criteria is String) byContext[uri] = criteria }
        store = prefs
    }

    /** What [contextUri]'s page shows now; null for an order Spotify has no name for. */
    fun set(contextUri: String, criteria: String?) {
        if (byContext[contextUri] == criteria) return
        if (criteria == null) byContext.remove(contextUri) else byContext[contextUri] = criteria
        store?.edit()?.apply { if (criteria == null) remove(contextUri) else putString(contextUri, criteria) }?.apply()
    }

    fun of(contextUri: String): String? = byContext[contextUri]
}

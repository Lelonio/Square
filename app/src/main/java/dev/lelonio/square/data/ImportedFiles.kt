package dev.lelonio.square.data

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * The listener's own files, uploaded to their library with Spotify's "Import
 * to Your Library".
 *
 * Spotify keeps each as an episode of a show called "Local Files", and what
 * plays an episode plays them. They are songs all the same, and shown and
 * played as such: from the start, at a song's speed, on a song's row.
 *
 * Which episodes they are is kept, because most of the app has only the
 * address of what is playing: a queue put back after a restart names an
 * episode and nothing of its show.
 */
object ImportedFiles {

    /** What Spotify calls the show they are put in, in every language seen. */
    private const val SHOW = "Local Files"

    private val known: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var prefs: android.content.SharedPreferences? = null

    fun attach(context: Context) {
        val store = context.applicationContext.getSharedPreferences("imported_files", Context.MODE_PRIVATE)
        prefs = store
        known += store.getStringSet(KEY, null).orEmpty()
    }

    fun has(uri: String?): Boolean = uri != null && uri in known

    /**
     * Whether an episode is one of them: by its show, and by having nothing
     * to say of itself, since a podcast may be called that too.
     */
    fun isOne(showName: String, summary: String): Boolean =
        showName == SHOW && summary.trim().let { it.isEmpty() || it == "-" }

    fun remember(uris: Collection<String>) {
        val new = uris.filter(known::add)
        if (new.isEmpty()) return
        prefs?.edit()?.putStringSet(KEY, known.toSet())?.apply()
    }

    private const val KEY = "uris"
}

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
    private var app: Context? = null

    /**
     * What stands where the artist goes: nothing of Spotify's names them, only
     * who uploaded the file. Not to be searched by; see LyricsLibrary.fetch.
     */
    val artist: String get() = app?.getString(dev.lelonio.square.R.string.imported_file).orEmpty()

    /** [said], or [artist] for one of these. */
    fun artistOf(uri: String, said: String): String = if (has(uri)) artist else said

    fun attach(context: Context) {
        val store = context.applicationContext.getSharedPreferences("imported_files", Context.MODE_PRIVATE)
        prefs = store
        app = context.applicationContext
        known += store.getStringSet(KEY, null).orEmpty()
    }

    fun has(uri: String?): Boolean = uri != null && uri in known

    /**
     * Whether an episode is one of them: by its show, and by having nothing
     * to say of itself, since a podcast may be called that too.
     */
    fun isOne(showName: String, summary: String): Boolean =
        showName == SHOW && summary.trim().let { it.isEmpty() || it == "-" }

    /** [tracks] with the uploaded files among them, read as episodes, made the songs they are. */
    fun asSongs(tracks: List<CatalogTrack>): List<CatalogTrack> {
        fun isUpload(track: CatalogTrack) = track.isEpisode &&
            SpotifyPodcasts.isEpisode(track.uri) && isOne(track.artist, track.summary)
        val uploads = tracks.filter { it.imported || isUpload(it) }
        remember(uploads.map { it.uri })
        val artist = artist
        // Named so before, in another language perhaps.
        if (uploads.none { isUpload(it) || it.artist != artist }) return tracks
        return tracks.map { track ->
            if (!isUpload(track)) {
                if (track.imported) track.copy(artist = artist) else track
            } else {
                track.copy(
                    artist = artist, album = "", albumUri = null, year = "", releasedAt = null,
                    resumeMs = 0, played = false, summary = "", imported = true,
                )
            }
        }
    }

    fun remember(uris: Collection<String>) {
        val new = uris.filter(known::add)
        if (new.isEmpty()) return
        prefs?.edit()?.putStringSet(KEY, known.toSet())?.apply()
    }

    private const val KEY = "uris"
}

package dev.lelonio.square.data

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * The listener's own files, uploaded to their library with Spotify's "Import
 * to Your Library", or from here ([SpotifyUploads]).
 *
 * Spotify keeps each as an episode of a show called "Local Files", and what
 * plays an episode plays them. They are songs all the same, and shown and
 * played as such: from the start, at a song's speed, on a song's row.
 *
 * Which episodes they are is kept, because most of the app has only the
 * address of what is playing: a queue put back after a restart names an
 * episode and nothing of its show. And with each what it was as a local file,
 * the one place that says whose it is.
 */
object ImportedFiles {

    /** What Spotify calls the show they are put in, in every language seen. */
    private const val SHOW = "Local Files"

    /** Each episode, and the `spotify:local:` address it had, or blank. */
    private val known = ConcurrentHashMap<String, String>()
    private var prefs: android.content.SharedPreferences? = null
    private var app: Context? = null

    /** Entries made for a file that never got there whole; see [sending]. */
    private val empty = ConcurrentHashMap.newKeySet<String>()
    private var emptyPrefs: android.content.SharedPreferences? = null

    fun attach(context: Context) {
        val store = context.applicationContext.getSharedPreferences("imported_files", Context.MODE_PRIVATE)
        prefs = store
        app = context.applicationContext
        store.all.forEach { (uri, was) -> if (SpotifyPodcasts.isEpisode(uri)) known[uri] = was as? String ?: "" }
        val unsent = context.applicationContext.getSharedPreferences("imported_files_unsent", Context.MODE_PRIVATE)
        emptyPrefs = unsent
        empty.addAll(unsent.all.keys)
    }

    /**
     * The entry [uri] is there, and its file only on the way. Spotify makes
     * the entry first, and no way to take one back is known: kept in mind
     * until [sent], so that one left behind by a lost connection, or by the
     * app being closed, is not taken for the file.
     */
    fun sending(uri: String) {
        if (empty.add(uri)) emptyPrefs?.edit()?.putBoolean(uri, true)?.apply()
    }

    fun sent(uri: String) {
        if (empty.remove(uri)) emptyPrefs?.edit()?.remove(uri)?.apply()
    }

    /** Whether [uri] is an entry whose file did not get there. */
    fun isEmpty(uri: String): Boolean = uri in empty

    fun has(uri: String?): Boolean = uri != null && known.containsKey(uri)

    /**
     * The file among [files] that [upload] is a copy of, or null: by title and
     * length, and by artist where both have one. Its list names no artist for
     * a file uploaded from another phone; see [creditOf].
     */
    fun fileOf(upload: CatalogTrack, files: List<CatalogTrack>): CatalogTrack? {
        val credit = creditOf(upload.uri).orEmpty()
        val entry = CatalogTrack(
            uri = LocalLibrary.SPOTIFY_PREFIX, name = upload.name, artist = credit, durationMs = upload.durationMs,
        )
        return LocalLibrary.match(
            entry,
            files.filter { credit.isEmpty() || it.artist.isBlank() || it.artist.trim().equals(credit.trim(), ignoreCase = true) },
        )
    }

    /**
     * The phone's own files and those uploaded, as one list, the uploaded
     * first and none twice. One that is here as well is the uploaded one:
     * Spotify's to play, in its queue and on every device, as from any
     * playlist it is in.
     */
    fun shelf(files: List<CatalogTrack>, uploads: List<CatalogTrack>): List<CatalogTrack> {
        val left = files.toMutableList()
        val uploaded = uploads.map { upload ->
            val here = fileOf(upload, left) ?: return@map upload
            left -= here
            if (creditOf(upload.uri) == null && here.artist.isNotBlank()) upload.copy(artist = here.artist) else upload
        }
        return uploaded + left
    }

    /** Whose the file is, where that is known; null for anything else. */
    fun creditOf(uri: String): String? = known[uri]?.let { part(it, 0) }?.takeIf { it.isNotBlank() }

    /** [said], or for one of these whose it is, or that it is a file, when nothing says. */
    fun artistOf(uri: String, said: String): String =
        if (has(uri)) creditOf(uri) ?: app?.getString(dev.lelonio.square.R.string.imported_file).orEmpty() else said

    private fun part(localUri: String, index: Int): String = runCatching {
        java.net.URLDecoder.decode(localUri.removePrefix(LocalLibrary.SPOTIFY_PREFIX).split(':').getOrNull(index).orEmpty(), "UTF-8")
    }.getOrDefault("")

    /**
     * Whether an episode is one of them: by its show, and by having nothing
     * to say of itself, since a podcast may be called that too.
     */
    fun isOne(showName: String, summary: String): Boolean =
        showName == SHOW && summary.trim().let { it.isEmpty() || it == "-" }

    /** [tracks] with the uploaded files among them, read as episodes, made the songs they are. */
    fun asSongs(tracks: List<CatalogTrack>): List<CatalogTrack> {
        fun isUpload(track: CatalogTrack) = SpotifyPodcasts.isEpisode(track.uri) &&
            (track.imported || isOne(track.artist, track.summary))
        val uploads = tracks.filter(::isUpload)
        if (uploads.isEmpty()) return tracks
        remember(uploads.map { it.uri })
        return tracks.map { track ->
            if (!isUpload(track)) return@map track
            track.copy(
                artist = artistOf(track.uri, ""),
                album = known[track.uri]?.let { part(it, 1) }.orEmpty(),
                albumUri = null, year = "", releasedAt = null,
                resumeMs = 0, played = false, summary = "", imported = true,
            )
        }
    }

    fun remember(uris: Collection<String>) = learn(uris.filterNot(known::containsKey).associateWith { null }, all = false)

    /**
     * [files] with what each was. When it is [all] the listener has, one not in
     * it is somebody else's, or deleted: a file still, and no more theirs.
     */
    fun learn(files: Map<String, String?>, all: Boolean = true) {
        val before = HashMap(known)
        if (all) known.keys.filterNot(files::containsKey).forEach { known[it] = "" }
        files.forEach { (uri, was) -> known[uri] = was ?: known[uri].orEmpty() }
        if (known == before) return
        prefs?.edit()?.clear()?.apply { known.forEach { (uri, was) -> putString(uri, was) } }?.apply()
    }

    fun forget(uri: String) {
        known.remove(uri) ?: return
        prefs?.edit()?.remove(uri)?.apply()
    }
}

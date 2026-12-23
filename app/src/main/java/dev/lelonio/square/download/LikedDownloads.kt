package dev.lelonio.square.download

import dev.lelonio.square.SquareApplication
import dev.lelonio.square.data.Catalog
import dev.lelonio.square.data.CatalogTrack
import dev.lelonio.square.data.DownloadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Spotify's Liked Songs on the phone, turned on and off by the switch in the
 * settings; a song liked after that is added on its own, see
 * [DownloadStore.addLiked].
 *
 * A scope of its own rather than the page's: a long collection takes a moment
 * to read, and leaving the settings in that moment would have left the switch
 * on with nothing kept.
 */
object LikedDownloads {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The last turn of the switch, so that one replaces the one before. */
    private var turning: Job? = null

    @Synchronized
    fun turn(app: SquareApplication, on: Boolean) {
        turning?.cancel()
        turning = scope.launch {
            if (on) {
                val liked = likedSongs(app)
                ensureActive()
                if (liked.isEmpty()) return@launch
                app.downloads.setOwner(DownloadStore.LIKED, liked, label = null)
                DownloadService.start(app)
            } else {
                app.downloads.removeOwner(DownloadStore.LIKED)
                app.downloads.pruneOrphans().forEach { orphan ->
                    runCatching { YouTubeDownloads.forget(app, orphan) }
                    DownloadExtras.forget(orphan)
                }
            }
        }
    }

    /**
     * The liked songs as songs, not only as the addresses the hearts are kept
     * by. Downloaded from those alone they had no title, no artist and no cover,
     * neither in the downloads nor offline, and nothing gave them one later.
     *
     * The account's own list where it can be read; otherwise the hearts known
     * here, each looked up. One that cannot be looked up is kept all the same
     * and named when the list is next read, see [DownloadStore.describe].
     */
    private suspend fun likedSongs(app: SquareApplication): List<CatalogTrack> {
        app.gateway.readAll { offset -> app.gateway.savedTracks(offset) }
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }

        // Spotify's only: the hearts of YouTube Music are kept in the same place.
        val hearts = app.likedStore.likedTracks.value.filter { it.startsWith("spotify:track:") }
        val known = hearts.mapNotNull { uri -> app.downloads.trackOf(uri)?.takeIf { it.name.isNotBlank() } }
            .associateBy { it.uri }
        val found = hearts.filterNot(known::containsKey).chunked(LOOKUP_BATCH).flatMap { batch ->
            runCatching { Catalog.tracks(batch) }
                .onFailure { android.util.Log.w(TAG, "liked songs not looked up: ${it.message}") }
                .getOrDefault(emptyList())
        }.associateBy { it.uri }
        return hearts.map { uri -> known[uri] ?: found[uri] ?: CatalogTrack(uri = uri, name = "", artist = "") }
    }

    private const val TAG = "SquareDownloads"

    /** How many songs are looked up in one go, as elsewhere. */
    private const val LOOKUP_BATCH = 50
}

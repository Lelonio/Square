package dev.lelonio.square.desktop

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import dev.lelonio.square.SquareApplication
import dev.lelonio.square.data.CatalogTrack
import dev.lelonio.square.ui.*

/** How a tapped song reaches the player; the phone does this in MainActivity. */
class PlayActions(private val app: SquareApplication, private val player: Player) {

    fun play(
        tracks: List<CatalogTrack>,
        index: Int,
        contextUri: String?,
        asContext: Boolean,
        contextLabel: String,
        positionMs: Long,
    ) {
        val tapped = tracks.getOrNull(index) ?: return
        val playable = tracks.filter { it.uri.startsWith("spotify:track:") || it.uri.startsWith("spotify:episode:") }
        if (playable.isEmpty()) return
        val start = playable.indexOfFirst { it.uri == tapped.uri }.coerceAtLeast(0)
        val from = if (positionMs == 0L && tapped.isEpisode) app.episodeProgress.resumeFor(tapped) else positionMs
        player.setMediaItems(playable.map { item(it, contextUri, asContext, contextLabel) }, start, from)
        player.prepare()
        player.play()
    }

    fun enqueue(track: CatalogTrack) = add(listOf(item(track, playNext = true)))

    fun enqueueAll(tracks: List<CatalogTrack>) = add(tracks.map { item(it) })

    private fun add(items: List<MediaItem>) {
        if (items.isEmpty()) return
        val wasEmpty = player.mediaItemCount == 0
        player.addMediaItems(items)
        if (wasEmpty) {
            player.prepare()
            player.play()
        }
    }

    private fun item(
        track: CatalogTrack,
        contextUri: String? = null,
        asContext: Boolean = false,
        contextLabel: String = "",
        playNext: Boolean = false,
    ): MediaItem {
        val extras = Bundle().apply {
            contextUri?.let { putString(EXTRA_CONTEXT_URI, it) }
            putBoolean(EXTRA_CONTEXT_ORDERED, asContext)
            if (contextLabel.isNotEmpty()) putString(EXTRA_CONTEXT_LABEL, contextLabel)
            track.artistUri?.let { putString(EXTRA_ARTIST_URI, it) }
            track.albumUri?.let { putString(EXTRA_ALBUM_URI, it) }
            if (track.explicit) putBoolean(EXTRA_EXPLICIT, true)
            val credited = track.artists.filter { it.uri != null }
            if (credited.isNotEmpty()) {
                putStringArrayList(EXTRA_ARTIST_NAMES, ArrayList(credited.map { it.name }))
                putStringArrayList(EXTRA_ARTIST_URIS, ArrayList(credited.map { it.uri!! }))
            }
            if (playNext) putBoolean(EXTRA_PLAY_NEXT, true)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.name)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setDurationMs(track.durationMs.takeIf { it > 0 })
            .setArtworkUri(track.artworkUrl?.let(android.net.Uri::parse))
            .setExtras(extras)
            .build()
        return MediaItem.Builder().setMediaId(track.uri).setUri(track.uri).setMediaMetadata(metadata).build()
    }
}

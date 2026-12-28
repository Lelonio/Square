package dev.lelonio.square.ui

import android.content.Context
import dev.lelonio.square.backend.youtube.YouTubeBackend
import dev.lelonio.square.data.CatalogPlaylist

/** The public address of a playlist, album or artist, for something else to open. */
fun CatalogPlaylist.openLink(): String {
    val id = uri.substringAfterLast(':')
    return when {
        uri.startsWith(YouTubeBackend.PLAYLIST_PREFIX) -> "https://music.youtube.com/playlist?list=$id"
        uri.startsWith(YouTubeBackend.ARTIST_PREFIX) -> "https://music.youtube.com/channel/$id"
        uri.startsWith("spotify:album:") -> "https://open.spotify.com/album/$id"
        uri.startsWith("spotify:artist:") -> "https://open.spotify.com/artist/$id"
        else -> "https://open.spotify.com/playlist/$id"
    }
}

/** The phone hands links to a downloader app, which has no counterpart here. */
fun downloaderInstalled(context: Context): Boolean = false

fun sendForDownload(context: Context, url: String) = Unit

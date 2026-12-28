package dev.lelonio.square.widget

class WidgetPlaylists(context: android.content.Context) {
    fun record(uri: String, name: String, artworkUrl: String?, backend: dev.lelonio.square.backend.BackendId) = Unit
    fun fill(order: List<String>, playlists: List<dev.lelonio.square.data.CatalogPlaylist>, backend: dev.lelonio.square.backend.BackendId): Boolean = false
}

/** Home screen widgets have no counterpart here. */
object SquareWidget {
    data class NowPlaying(val title: String, val artist: String, val artworkUri: String?, val playing: Boolean)

    fun publish(context: android.content.Context, now: NowPlaying) = Unit
    fun refresh(context: android.content.Context) = Unit
}

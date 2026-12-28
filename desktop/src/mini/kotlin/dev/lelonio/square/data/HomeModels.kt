package dev.lelonio.square.data

/** The phone app's model from Catalog.kt, which as a whole file needs its web client. */
data class CatalogPlaylist(
    val uri: String,
    val name: String,
    val artworkUrl: String? = null,
    val subtitle: String? = null,
    val isArtist: Boolean = false,
    val mine: Boolean? = null,
)

/** What SpotifyHome.kt asks of the rest of the app: no DJ and no podcasts here. */
object Catalog {
    const val DJ_URI = "spotify:playlist:37i9dQZF1EYkqdzj48dyYq"
}

object SpotifyPodcasts {
    fun showTile(@Suppress("UNUSED_PARAMETER") data: org.json.JSONObject): CatalogPlaylist? = null
    fun episodeTile(@Suppress("UNUSED_PARAMETER") data: org.json.JSONObject): CatalogPlaylist? = null
}

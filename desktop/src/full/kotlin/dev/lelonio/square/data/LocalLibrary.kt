package dev.lelonio.square.data

/** The phone's own music files. Windows has no index of them to read yet, so there are none. */
object LocalLibrary {
    const val PREFIX = "local:track:"
    const val CONTEXT_URI = "local:files"
    const val COVER = "square:local-files-cover"
    const val SPOTIFY_PREFIX = "spotify:local:"
    val permission: String = ""

    fun isLocalContext(uri: String?): Boolean = uri == CONTEXT_URI || uri == DownloadStore.SINGLES
    fun granted(context: android.content.Context) = false
    fun idOfUri(uri: String): Long = uri.removePrefix(PREFIX).toLongOrNull() ?: -1L
    fun isLocal(uri: String): Boolean = uri.startsWith(PREFIX)
    fun together(tracks: List<CatalogTrack>): List<CatalogTrack> = tracks
    fun isSpotifyLocal(uri: String): Boolean = uri.startsWith(SPOTIFY_PREFIX)
    fun spotifyUri(file: CatalogTrack): String = file.uri
    fun match(entry: CatalogTrack, files: List<CatalogTrack>): CatalogTrack? = null
    fun contentUri(uri: String): android.net.Uri = android.net.Uri.EMPTY
    suspend fun tagged(context: android.content.Context, source: android.net.Uri, known: CatalogTrack? = null): CatalogTrack =
        requireNotNull(known) { "Local files are not supported on Windows yet" }

    suspend fun tracks(context: android.content.Context): List<CatalogTrack> = emptyList()
}

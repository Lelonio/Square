package dev.lelonio.square.backend

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.lelonio.square.SquareApplication
import dev.lelonio.square.data.Catalog
import dev.lelonio.square.data.CatalogPlaylist
import dev.lelonio.square.data.CatalogTrack
import dev.lelonio.square.data.PlaylistDetailsDto
import dev.lelonio.square.data.SearchResults
import dev.lelonio.square.data.toCatalogTrack
import dev.lelonio.square.data.toResults
import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.lelonio.square.playback.AudioOutput
import dev.lelonio.square.playback.LibrespotPlayer
import dev.lelonio.square.playback.PlayQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The existing Spotify path, behind [MusicBackend].
 *
 * Nothing here is new: the catalogue calls are the ones the UI already made
 * against [Catalog] and the Web API, and [createPlayer] builds the same
 * [LibrespotPlayer] `PlaybackService` built inline. The engine's *lifetime* is
 * deliberately still the service's — starting it needs a token, a language, a
 * bitrate and a restart path for each, none of which a backend should own.
 */
@UnstableApi
class SpotifyBackend(private val container: SquareApplication) : MusicBackend {

    override val id = BackendId.SPOTIFY

    override var searchNeedsSetup: Boolean = false
        private set

    private val _authState = MutableStateFlow<BackendAuthState>(
        if (container.spotifySignedIn) BackendAuthState.Connecting else BackendAuthState.LoggedOut,
    )
    override val authState: StateFlow<BackendAuthState> = _authState.asStateFlow()

    /**
     * Logged in *and* the access point has answered.
     *
     * Both halves matter: a stored token with no engine behind it yet is a
     * session every catalogue call would fail against.
     */
    override val isReady: Boolean
        get() = container.spotifySignedIn && NativeBridge.isConnected

    override suspend fun refreshAuth() {
        if (!container.spotifySignedIn) {
            _authState.value = BackendAuthState.LoggedOut
            return
        }
        _authState.value = runCatching { Catalog.username() }
            .fold(
                onSuccess = { BackendAuthState.LoggedIn(it) },
                onFailure = { BackendAuthState.Failed(it.message ?: it::class.java.simpleName) },
            )
    }

    override suspend fun logOut() {
        container.tokenStore.clear()
        _authState.value = BackendAuthState.LoggedOut
    }

    /**
     * Spotify's own search, with the Web API behind it.
     *
     * The gateway first, for two reasons. It searches the way Spotify's own
     * clients do, which includes the words *inside* a song — type a line you
     * remember and the song is the first result — and it answers anyone who is
     * signed in, where the Web API wants an application the listener has to
     * register for themselves.
     *
     * What it does not offer is any promise of being there tomorrow: the query
     * is addressed by a hash Spotify retires whenever it rebuilds its web
     * client. So the registered application stays as the fallback, and a search
     * only fails when both have nothing; see [dev.lelonio.square.data.Gateway].
     */
    override suspend fun search(
        query: String,
        labels: SearchLabels,
        offset: Int,
    ): SearchResults {
        val term = query.trim()
        container.gateway.search(term, offset)
            ?.let { dev.lelonio.square.data.GatewaySearch.parse(it, labels) }
            ?.let {
                searchNeedsSetup = false
                return it
            }

        if (!container.webApi.isReady) {
            searchNeedsSetup = true
            return SearchResults()
        }
        searchNeedsSetup = false
        suspend fun part(from: Int) = container.api.search(term, offset = from).toResults(
            artistLabel = labels.artist,
            albumLabel = labels.album,
            playlistLabel = labels.playlist,
        )
        val first = part(offset)
        // Two of its pages make one of the gateway's, which is what the next
        // page of results is counted on from.
        return try {
            first.plus(part(offset + dev.lelonio.square.data.SEARCH_LIMIT))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            first
        }
    }

    /**
     * The account's Liked Songs, which Spotify keeps outside the playlists.
     *
     * It behaves like one everywhere it matters — a name, a cover, a list to
     * open and play — so it is put at the head of the library rather than given
     * a screen of its own, with the same purple cover Spotify's own clients use.
     */
    private suspend fun likedSongs(): CatalogPlaylist? {
        val uri = withContext(Dispatchers.IO) {
            runCatching { NativeBridge.collectionUri() }.getOrDefault("")
        }
        if (uri.isEmpty()) return null
        return CatalogPlaylist(
            uri = uri,
            name = container.getString(dev.lelonio.square.R.string.liked_songs),
            artworkUrl = LIKED_SONGS_COVER,
        )
    }

    /** The access point first, the Web API when `rootlist` fails; see MainViewModel. */
    override suspend fun playlists(): List<CatalogPlaylist> =
        likedSongs().let { liked ->
            listOfNotNull(liked) +
                rootlist().filterNot {
                    it.uri == liked?.uri ||
                        (it.uri == Catalog.DJ_URI && !dev.lelonio.square.backend.spotify.SpotifyDj.enabled) ||
                        it.uri.startsWith("spotify:station:")
                }
        }

    private suspend fun rootlist(): List<CatalogPlaylist> =
        runCatching { Catalog.playlists() }
            .recoverCatching {
                check(container.webApi.isReady) { it.message ?: "rootlist non disponibile" }
                container.api.playlists(limit = WEB_API_LIBRARY_PAGE).items.map { dto ->
                    CatalogPlaylist(
                        uri = dto.uri,
                        name = dto.name,
                        artworkUrl = dto.images.firstOrNull()?.url,
                    )
                }
            }
            .getOrThrow()

    /**
     * A whole playlist, album or artist, resolved in one go.
     *
     * The detail screen does not call this: it publishes each page as it lands
     * and needs the loop itself. This is for callers that just want the list.
     */
    override suspend fun tracksOf(uri: String): List<CatalogTrack> = when {
        // The artist's top songs as the web player has them, then as the
        // access point lists the artist; the Web API only when both fail.
        uri.startsWith("spotify:artist:") -> {
            val id = uri.substringAfterLast(':')
            runCatching {
                container.gateway.artistOverview(uri)
                    ?.let { dev.lelonio.square.data.SpotifyWebArtist.parseOverview(it, id, container.resources) }
                    ?.tracks
            }.getOrNull()?.takeIf { it.isNotEmpty() }
                ?.let { top -> runCatching { Catalog.tracks(top.map { it.uri }) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: top }
                ?: runCatching { Catalog.tracks(Catalog.contextTrackUris(uri).take(10)) }.getOrNull()?.takeIf { it.isNotEmpty() }
                ?: if (container.webApi.isReady) {
                    container.api.artistTopTracks(id, market = container.userCountry).tracks.map { it.toCatalogTrack() }
                } else {
                    emptyList()
                }
        }

        // Spotify's own gateway first, for both of the lists it answers for:
        // it needs nothing of the listener beyond being logged in, and hands
        // back whole tracks rather than URIs to look up one at a time. The Web
        // API, which is metered against an application the listener has to
        // register themselves, is what is left when a query hash is retired.
        uri.startsWith("spotify:playlist:") ->
            Catalog.playlistWhole(uri)
                ?: container.gateway.readAll { offset -> container.gateway.playlistTracks(uri, offset) }
                ?: if (container.webApi.isReady) {
                    webApiPlaylistTracks(uri.substringAfterLast(':'))
                } else {
                    Catalog.tracks(Catalog.contextTrackUris(uri))
                }

        // Liked Songs is not a context the access point will resolve either:
        // asked for it answers 503. So when both of these fail there is
        // nothing left to try.
        uri.endsWith(":collection") ->
            container.gateway.readAll { offset -> container.gateway.savedTracks(offset) } ?: run {
                check(container.webApi.isReady) {
                    container.getString(dev.lelonio.square.R.string.liked_songs_failed)
                }
                savedTracks()
            }

        else -> Catalog.tracks(Catalog.contextTrackUris(uri))
    }

    /** Everything the account has saved, newest first, a page at a time. */
    private suspend fun savedTracks(): List<CatalogTrack> {
        val loaded = mutableListOf<CatalogTrack>()
        var offset = 0
        while (true) {
            val page = container.api.savedTracks(limit = WEB_API_LIBRARY_PAGE, offset = offset)
            loaded += page.items.mapNotNull { saved ->
                saved.track
                    .takeIf { it.isPlayable != false && it.uri.startsWith("spotify:track:") }
                    ?.toCatalogTrack(saved.addedAt)
            }
            offset += page.items.size
            if (page.items.isEmpty() || offset >= page.total) return loaded
        }
    }

    private suspend fun webApiPlaylistTracks(id: String): List<CatalogTrack> {
        val loaded = mutableListOf<CatalogTrack>()
        var offset = 0
        while (true) {
            val page = container.api.playlistTracks(id, limit = WEB_API_PAGE, offset = offset, market = container.userCountry)
            // Episodes and delisted tracks arrive as a null track, and an
            // unplayable one is something the engine could only skip.
            loaded += page.items.mapNotNull { item ->
                item.track
                    ?.takeIf { it.isPlayable != false && it.uri.startsWith("spotify:track:") }
                    ?.toCatalogTrack(item.addedAt)
            }
            offset += page.items.size
            if (page.items.isEmpty() || offset >= page.total) return loaded
        }
    }

    /**
     * lossless.wtf first, Spotify's own behind it; see [Catalog.lyrics].
     *
     * Spotify's are line-synced and only cover what Spotify itself holds. The
     * TTML archive is timed to the word where it has a track, so it is asked
     * first here for the same reason it is on the other backend, and the access
     * point answers for everything it does not have.
     */
    override suspend fun lyrics(
        uri: String,
        title: String,
        artist: String,
        durationMs: Long,
    ) = dev.lelonio.square.backend.lyrics.SpotifyLyrics.lyrics(
        uri = uri,
        title = title,
        artist = artist,
        durationMs = durationMs,
        allowNetwork = !dev.lelonio.square.playback.OfflineMode.active.value,
    )

    /**
     * Whether playlists can be made and changed.
     *
     * The listener's own registered application is what does the writing, so
     * that is what this asks about. It used to ask for the app's own OAuth
     * session as well, and that session lapses while everything else goes on
     * working — playback holds the access point's credential and does not need
     * it. What the listener saw was the long press on a playlist doing nothing
     * and the button for a new one gone, on an account that was signed in and
     * could perfectly well edit.
     */
    override val canEditPlaylists: Boolean
        get() = container.spotifySignedIn

    override val describesPlaylists: Boolean get() = true

    override suspend fun createPlaylist(name: String, description: String, public: Boolean): CatalogPlaylist {
        // The playlist service first, as Spotify's own clients make one.
        withContext(Dispatchers.IO) {
            runCatching {
                NativeBridge.createPlaylist(name, description, public).also { uri ->
                    // The service makes the list without the name it was
                    // given: it came out "Untitled" until named in a change of
                    // its own, which is how Spotify's own clients name one.
                    NativeBridge.setPlaylistDetails(uri, name, description)
                }
            }
                .onFailure { android.util.Log.w("SpotifyBackend", "playlist service refused to create: $it") }
                .getOrNull()
        }?.let { return CatalogPlaylist(uri = it, name = name.trim(), artworkUrl = null) }
        // The account's own id: Spotify creates a playlist under a user rather
        // than under "me", even though the token already says who that is.
        val userId = withContext(Dispatchers.IO) { runCatching { NativeBridge.username() }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
            ?: container.api.me().id
        val created = container.api.createPlaylist(
            userId,
            // Sent even when empty: left out, Spotify stored the word "null"
            // as the description, and every client showed it.
            PlaylistDetailsDto(name, isPublic = public, description = description.trim()),
        )
        return CatalogPlaylist(
            uri = created.uri,
            name = created.name,
            artworkUrl = created.images.firstOrNull()?.url,
        )
    }

    override suspend fun setPlaylistCover(uri: String, jpeg: ByteArray) {
        // As Spotify's own clients do: the picture to the image service, then
        // given to the playlist by the playlist service. The Web API only when
        // that fails.
        val own = withContext(Dispatchers.IO) {
            runCatching {
                val token = NativeBridge.accessToken() ?: error("no access token")
                val request = okhttp3.Request.Builder()
                    .url("https://image-upload.spotify.com/v4/playlist")
                    .header("Authorization", "Bearer $token")
                    .post(jpeg.toRequestBody("image/jpeg".toMediaType()))
                    .build()
                val upload = container.sharedHttpClient.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "image upload answered ${response.code}" }
                    org.json.JSONObject(response.body.string()).getString("uploadToken")
                }
                NativeBridge.setPlaylistCover(uri, upload)
            }.onFailure { android.util.Log.w("SpotifyBackend", "cover not set here: $it") }.isSuccess
        }
        if (own) return
        val body = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
        container.api.uploadPlaylistCover(
            uri.substringAfterLast(':'),
            body.toRequestBody(null),
        )
    }

    override suspend fun playlistDetails(uri: String): PlaylistDetails {
        // The gateway's head of the playlist first. Whether it is public only
        // the Web API says, and only that is asked of it when it is there.
        container.gateway.playlistMetadata(uri)?.let { meta ->
            val public = withContext(Dispatchers.IO) { runCatching { NativeBridge.playlistPublic(uri) }.getOrNull() }
                ?: if (container.webApi.isReady) {
                    runCatching { container.api.playlist(uri.substringAfterLast(':'), fields = "public").public }.getOrNull()
                } else null
            return PlaylistDetails(
                name = meta.name.ifBlank { Catalog.playlistName(uri).orEmpty() },
                description = androidx.core.text.HtmlCompat
                    .fromHtml(meta.description.orEmpty(), androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY)
                    .toString(),
                public = public ?: false,
                artworkUrl = meta.artworkUrl,
            )
        }
        val dto = container.api.playlist(uri.substringAfterLast(':'), fields = "id,uri,name,description,public,images")
        return PlaylistDetails(
            name = dto.name,
            // Spotify hands descriptions back HTML-escaped: an apostrophe
            // arrives as &#x27;.
            description = androidx.core.text.HtmlCompat
                .fromHtml(dto.description.orEmpty(), androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY)
                .toString()
                // What a playlist made without one was given; saving the sheet
                // as it opens clears it.
                .takeUnless { it == "null" }
                .orEmpty(),
            public = dto.public ?: false,
            artworkUrl = dto.images.firstOrNull()?.url,
        )
    }

    override suspend fun updatePlaylist(uri: String, name: String, description: String, public: Boolean) {
        val written = withContext(Dispatchers.IO) {
            runCatching { NativeBridge.setPlaylistDetails(uri, name, description) }
                .onFailure { android.util.Log.w("SpotifyBackend", "playlist service refused the details: $it") }
                .isSuccess
        }
        // Whether it is public is an attribute of its place in the library;
        // the Web API only when that cannot be changed.
        if (written) {
            val visible = withContext(Dispatchers.IO) {
                runCatching {
                    if (NativeBridge.playlistPublic(uri) != public) NativeBridge.setPlaylistPublic(uri, public)
                }.onFailure { android.util.Log.w("SpotifyBackend", "visibility not changed here: $it") }.isSuccess
            }
            if (!visible && container.webApi.isReady) {
                runCatching {
                    container.api.updatePlaylistDetails(uri.substringAfterLast(':'), PlaylistDetailsDto(name, isPublic = public, description = description.trim()))
                }
            }
            return
        }
        container.api.updatePlaylistDetails(
            uri.substringAfterLast(':'),
            PlaylistDetailsDto(name, isPublic = public, description = description.trim()),
        )
    }

    override suspend fun renamePlaylist(uri: String, name: String) {
        // The description is sent back as it is, so it has to be known first:
        // sent empty, it would be taken off.
        val meta = runCatching { container.gateway.playlistMetadata(uri) }.getOrNull()
        val written = meta != null && withContext(Dispatchers.IO) {
            runCatching { NativeBridge.setPlaylistDetails(uri, name, meta.description.orEmpty()) }.isSuccess
        }
        if (!written) container.api.updatePlaylistDetails(uri.substringAfterLast(':'), PlaylistDetailsDto(name))
    }

    /** Out of the rootlist, as Spotify's own clients delete one; the Web API if that fails. */
    override suspend fun deletePlaylist(uri: String) {
        val removed = withContext(Dispatchers.IO) {
            runCatching { NativeBridge.setInRootlist(uri, keep = false) }
                .onFailure { android.util.Log.w("SpotifyBackend", "rootlist refused the delete: $it") }
                .isSuccess
        }
        if (!removed) container.api.unfollowPlaylist(uri.substringAfterLast(':'))
    }

    override fun owns(uri: String) = uri.startsWith("spotify:")

    /**
     * The queue behind the player built by [createPlayer].
     *
     * Exposed because only the queue knows the pre-shuffle order and the
     * permutation on top of it, which is what the service writes to disk; the
     * Media3 timeline carries just the current sequence.
     */
    lateinit var queue: PlayQueue
        private set

    /** Owns the AudioTrack the native sink writes into. */
    val audioOutput = AudioOutput()

    override fun createPlayer(host: PlaybackHost): Player {
        queue = PlayQueue()
        return LibrespotPlayer(
            host.context,
            host.looper,
            queue,
            audioOutput::setSpeedAndPitch,
            audioOutput::fadeOutThen,
            audioOutput::fadeIn,
            dissolves = {
                (host.context.applicationContext as? dev.lelonio.square.SquareApplication)
                    ?.preferences?.skipFadeMs()?.let { it > 0 } ?: false
            },
            audioOutput::setPlaybackActive,
            audioOutput::duck,
        )
    }

    private companion object {
        /** The Web API's own maximum page size for playlist tracks. */
        /** What the playlist endpoints take a page at a time. */
        const val WEB_API_PAGE = 100

        /**
         * What the account's own lists take, which is half that.
         *
         * `me/playlists` and `me/tracks` cap at 50 and answer 400 to anything
         * larger — not an empty page, an error. It surfaced only when the access
         * point was unreachable and these were asked instead of it, which is to
         * say on a bad connection: the library then failed twice over and
         * reported the second failure.
         */
        const val WEB_API_LIBRARY_PAGE = 50

        /**
         * The purple heart Spotify's own clients draw for Liked Songs.
         *
         * A fixed asset of theirs rather than anything account-specific, and
         * the only way to have this row look like the row it stands for: it is
         * not a playlist, so no cover comes back for it anywhere.
         */
        const val LIKED_SONGS_COVER = "https://misc.scdn.co/liked-songs/liked-songs-640.png"
    }
}

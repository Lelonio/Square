package dev.lelonio.square.data

import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What one person the account follows was last heard playing.
 *
 * Flat, like everything else that reaches the UI: the endpoint's own shape is
 * four levels of nesting and none of it belongs above this file.
 */
data class FriendListen(
    val userUri: String,
    val userName: String,
    val avatarUrl: String?,
    val trackUri: String,
    val trackName: String,
    val artist: String,
    val artworkUrl: String?,
    /** The playlist, album or artist page they were playing it from. */
    val contextName: String,
    /** When they were last heard from, in milliseconds since the epoch. */
    val at: Long,
)

/**
 * Spotify's "Friend Activity", read through the access point.
 *
 * The same list the desktop client shows down its right-hand side, and one of
 * the few things in this app that has no Web API equivalent at all: there is no
 * public endpoint for it, and the private one behind the desktop client answers
 * the session this app already holds.
 */
object FriendActivity {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The list, most recently heard first.
     *
     * Empty is an ordinary answer: an account can follow nobody, and everybody
     * it follows can have their listening set to private.
     *
     * Read as Spotify's own apps read it now, from the listening-activity feed
     * (see `friend_feed` in catalog.rs). The older buddylist the desktop client
     * used answers an empty list for accounts moved to the feed; it is still
     * asked when the feed will not answer.
     */
    suspend fun friends(): List<FriendListen> = withContext(Dispatchers.IO) {
        runCatching { fromFeed() }
            .onFailure { android.util.Log.w("FriendActivity", "feed unavailable, asking the buddylist: $it") }
            .getOrNull()
            ?: fromBuddyList()
    }

    /**
     * The feed gives addresses alone, as it does to Spotify's apps: who, what,
     * from where, and when. The songs, the people and the playlists are looked
     * up here, each once however many friends share it.
     */
    private suspend fun fromFeed(): List<FriendListen> = coroutineScope {
        val entries = json.decodeFromString<List<FeedEntry>>(NativeBridge.friendFeed())
            .filter { it.track.startsWith("spotify:track:") }
        if (entries.isEmpty()) return@coroutineScope emptyList()
        val tracks = async {
            runCatching { Catalog.tracks(entries.map { it.track }.distinct()) }.getOrDefault(emptyList())
                .associateBy { it.uri }
        }
        val people = entries.map { it.user }.distinct()
            .map { uri -> async { uri to profile(uri) } }
        val playlists = entries.map { it.context }.distinct()
            .filter { it.startsWith("spotify:playlist:") }
            .map { uri -> async { uri to Catalog.playlistName(uri) } }
        val byUri = tracks.await()
        val profiles = people.awaitAll().toMap()
        val playlistNames = playlists.awaitAll().toMap()
        val now = System.currentTimeMillis()
        entries.mapNotNull { entry ->
            val track = byUri[entry.track] ?: return@mapNotNull null
            val profile = profiles[entry.user]
            val context = when {
                entry.context.startsWith("spotify:playlist:") -> playlistNames[entry.context]
                entry.context.startsWith("spotify:album:") -> track.album
                entry.context.startsWith("spotify:artist:") ->
                    track.artists.firstOrNull { it.uri == entry.context }?.name
                else -> null
            }
            FriendListen(
                userUri = entry.user,
                userName = profile?.first ?: entry.user.substringAfterLast(':'),
                avatarUrl = profile?.second,
                trackUri = entry.track,
                trackName = track.name,
                artist = track.artist,
                artworkUrl = track.artworkUrl,
                contextName = context.orEmpty(),
                // Playing now is now, whenever the song began.
                at = if (entry.playing) now else entry.at,
            )
        }.sortedByDescending { it.at }
    }

    /** A person's name and picture, from their profile as Spotify's apps read it. */
    private fun profile(userUri: String): Pair<String, String?>? = runCatching {
        val id = userUri.substringAfterLast(':')
        val raw = NativeBridge.spclient(
            "GET",
            "/user-profile-view/v3/profile/${java.net.URLEncoder.encode(id, "UTF-8")}" +
                "?playlist_limit=0&artist_limit=0&episode_limit=0",
        )
        val profile = org.json.JSONObject(raw)
        val name = profile.optString("name").takeIf { it.isNotBlank() } ?: return@runCatching null
        name to profile.optString("image_url").takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun fromBuddyList(): List<FriendListen> {
        val raw = NativeBridge.friendActivity()
        return json.decodeFromString<BuddyList>(raw).friends
            .mapNotNull { friend ->
                val user = friend.user ?: return@mapNotNull null
                val track = friend.track ?: return@mapNotNull null
                FriendListen(
                    userUri = user.uri.orEmpty(),
                    userName = user.name.orEmpty(),
                    avatarUrl = user.imageUrl?.takeIf { it.isNotEmpty() },
                    trackUri = track.uri.orEmpty(),
                    trackName = track.name.orEmpty(),
                    artist = track.artist?.name.orEmpty(),
                    artworkUrl = track.imageUrl?.takeIf { it.isNotEmpty() },
                    contextName = track.context?.name.orEmpty(),
                    at = friend.timestamp,
                )
            }
            .filter { it.trackUri.startsWith("spotify:track:") }
            .sortedByDescending { it.at }
    }

    /** One person in the feed; see `friend_feed` in catalog.rs. */
    @Serializable
    private data class FeedEntry(
        val user: String,
        val track: String,
        val context: String = "",
        val playing: Boolean = false,
        val at: Long = 0,
    )

    @Serializable
    private data class BuddyList(val friends: List<Friend> = emptyList())

    @Serializable
    private data class Friend(
        val timestamp: Long = 0,
        val user: User? = null,
        val track: PlayedTrack? = null,
    )

    @Serializable
    private data class User(
        val uri: String? = null,
        val name: String? = null,
        @SerialName("imageUrl") val imageUrl: String? = null,
    )

    @Serializable
    private data class PlayedTrack(
        val uri: String? = null,
        val name: String? = null,
        @SerialName("imageUrl") val imageUrl: String? = null,
        val artist: Named? = null,
        val album: Named? = null,
        val context: Named? = null,
    )

    @Serializable
    private data class Named(val uri: String? = null, val name: String? = null)
}

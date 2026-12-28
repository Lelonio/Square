package dev.lelonio.square.desktop

import dev.lelonio.square.data.HomeShelf
import dev.lelonio.square.data.SpotifyHome
import dev.lelonio.square.nativecore.NativeBridge
import dev.lelonio.square.nativecore.NativeEvents
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

data class Track(
    val uri: String,
    val name: String,
    val artist: String,
    val durationMs: Long,
    val artworkUrl: String?,
)

data class LyricLine(val startMs: Long, val words: String)

enum class Repeat { OFF, ALL, ONE }

data class Playlist(val uri: String, val name: String, val artworkUrl: String? = null)

/** The account, its catalogue and its player, all through the engine. Every call blocks. */
object Spotify {
    /** A stream Spotify generates as you listen: listed as a playlist, with nothing in it. */
    private const val DJ_URI = "spotify:playlist:37i9dQZF1EYkqdzj48dyYq"

    /**
     * In the user's folder and not under AppData: what is here is the sign-in,
     * the device's id and the audio cache.
     */
    private val home = File(System.getProperty("user.home"), ".square-desktop")
    private val credentials = File(home, "librespot")
    private val cache = File(home, "cache")
    private val output = AudioOutput()

    private val keys by lazy {
        JSONObject(javaClass.getResource("/pathfinder.json")!!.readText())
    }

    val hasSavedSignIn: Boolean
        get() = File(credentials, "reusable/credentials.json").length() > 0

    /** Pass an empty token to use the saved sign-in. */
    fun start(accessToken: String, listener: NativeEvents) {
        credentials.mkdirs()
        cache.mkdirs()
        NativeBridge.load()
        NativeBridge.nativeSetAudioOutput(output)
        NativeBridge.nativeStart(
            SpotifyLogin.CLIENT_ID,
            "${System.getenv("COMPUTERNAME") ?: "PC"} (Square)",
            deviceId(),
            accessToken,
            credentials.absolutePath,
            cache.absolutePath,
            Locale.getDefault().language,
            320,
            0,
            listener,
        )
    }

    fun signOut() {
        runCatching { NativeBridge.nativeShutdown() }
        credentials.deleteRecursively()
    }

    private fun deviceId(): String {
        val file = File(home, "device-id")
        if (file.length() == 0L) file.writeText(UUID.randomUUID().toString().replace("-", ""))
        return file.readText().trim()
    }

    fun playlists(): List<Playlist> {
        val liked = Playlist(NativeBridge.nativeCollectionUri(), "Liked Songs")
        val list = JSONArray(NativeBridge.nativeRootlist())
        return listOf(liked) + list.objects()
            .map {
                Playlist(
                    it.getString("uri"),
                    it.optString("name"),
                    it.optString("artworkUrl").takeIf { url -> url.startsWith("http") },
                )
            }
            .filter { it.uri.startsWith("spotify:playlist:") && it.uri != liked.uri && it.uri != DJ_URI }
    }

    /** Spotify's own shelves for this account, read by the phone app's parser. */
    fun home(): List<HomeShelf> = SpotifyHome.parse(
        NativeBridge.nativeHomeFeed(
            TimeZone.getDefault().id,
            Locale.getDefault().language,
            keys.getString("home"),
            keys.getString("appVersion"),
        ),
    )

    /** Spotify's own lyrics; empty when it has none. */
    fun lyrics(trackUri: String): List<LyricLine> {
        val answer = NativeBridge.nativeLyrics(trackUri)
        if (answer.isBlank()) return emptyList()
        val lines = JSONObject(answer).optJSONObject("lyrics")?.optJSONArray("lines") ?: return emptyList()
        return lines.objects().map { LyricLine(it.optString("startTimeMs").toLongOrNull() ?: 0L, it.optString("words")) }
    }

    fun tracks(playlist: Playlist): List<Track> {
        if (playlist.uri == NativeBridge.nativeCollectionUri()) return likedSongs()
        val uris = JSONArray(NativeBridge.nativeContextTracks(playlist.uri))
        return (0 until uris.length()).map(uris::getString)
            .filter { it.startsWith("spotify:track:") }
            .chunked(100)
            .flatMap { chunk ->
                JSONArray(NativeBridge.nativeTracksMetadata(JSONArray(chunk).toString())).objects().map {
                    Track(
                        it.getString("uri"),
                        it.optString("name"),
                        it.optString("artist"),
                        it.optLong("durationMs"),
                        it.optString("artworkUrl").takeIf { url -> url.startsWith("http") },
                    )
                }
            }
    }

    private fun likedSongs(): List<Track> {
        val found = mutableListOf<Track>()
        var offset = 0
        while (true) {
            val page = query("getLikedSongs", "likedSongs", JSONObject().put("offset", offset).put("limit", 200))
                .getJSONObject("data").getJSONObject("me").getJSONObject("library").getJSONObject("tracks")
            found += page.getJSONArray("items").objects()
                .mapNotNull { gatewayTrack(it.optJSONObject("track")?.optJSONObject("data")) }
            val next = page.optJSONObject("pagingInfo")?.takeIf { !it.isNull("nextOffset") }?.getInt("nextOffset")
            if (next == null || next <= offset) return found
            offset = next
        }
    }

    fun search(term: String): List<Track> {
        // The web player's own variables, as the Android app sends them.
        val variables = JSONObject()
            .put("searchTerm", term).put("offset", 0).put("limit", 20).put("numberOfTopResults", 8)
            .put("includeAudiobooks", true).put("includeArtistHasConcertsField", false)
            .put("includePreReleases", true).put("includeLocalConcertsField", false)
            .put("includeAlbumPreReleases", false).put("includeAuthors", false)
            .put("includeEpisodeContentRatingsV2", false)
        return query("searchDesktop", "search", variables)
            .getJSONObject("data").getJSONObject("searchV2").getJSONObject("tracksV2")
            .getJSONArray("items").objects()
            .mapNotNull { gatewayTrack(it.optJSONObject("item")?.optJSONObject("data")) }
    }

    private fun query(operation: String, key: String, variables: JSONObject) = JSONObject(
        NativeBridge.nativeGatewayQuery(
            operation,
            keys.getString(key),
            variables.toString(),
            Locale.getDefault().language,
            keys.getString("appVersion"),
        ),
    )

    private fun gatewayTrack(data: JSONObject?): Track? {
        val uri = data?.optString("uri")?.takeIf { it.startsWith("spotify:track:") } ?: return null
        if (data.optJSONObject("playability")?.optBoolean("playable", true) == false) return null
        val artists = data.optJSONObject("artists")?.optJSONArray("items")?.objects().orEmpty()
            .mapNotNull { it.optJSONObject("profile")?.optString("name") }
        return Track(
            uri,
            data.optString("name"),
            artists.joinToString(", "),
            (data.optJSONObject("duration") ?: data.optJSONObject("trackDuration"))
                ?.optLong("totalMilliseconds") ?: 0L,
            data.optJSONObject("albumOfTrack")?.optJSONObject("coverArt")
                ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url"),
        )
    }

    fun play(queue: List<Track>, index: Int, contextUri: String) = NativeBridge.nativeLoadQueue(
        JSONArray(queue.map { it.uri }).toString(), index, true, 0, contextUri, false,
    )

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)
}

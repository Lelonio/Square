package dev.lelonio.square.data

import android.content.res.Resources
import android.util.Base64
import dev.lelonio.square.R
import dev.lelonio.square.ui.MainViewModel.ArtistPage
import dev.lelonio.square.ui.MainViewModel.ArtistRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves artist top tracks, albums, singles, followers, and monthly listeners
 * directly from Spotify's web player artist entity.
 *
 * Spotify's public Web API rate-limits librespot's shared client ID (HTTP 429)
 * for users without a custom developer app. Spotify's web player CDN renders
 * the full artist entity into the page HTML without authentication or API quota limits,
 * providing the top 5 tracks, all albums, singles/EPs, monthly listeners, and bio.
 */
object SpotifyWebArtist {
    private const val TAG = "SpotifyWebArtist"
    private val scriptRegex = Regex("<script[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)

    /** Session cache to prevent redundant scrapes across multiple callers. */
    private val sessionCache = ConcurrentHashMap<String, ArtistPage>()

    fun clearCache() {
        sessionCache.clear()
    }

    suspend fun fetch(
        artistId: String,
        client: OkHttpClient,
        resources: Resources? = null,
    ): ArtistPage? = withContext(Dispatchers.IO) {
        sessionCache[artistId]?.let { return@withContext it }

        val url = "https://open.spotify.com/artist/$artistId"
        val request = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            )
            .header("Accept-Language", Locale.getDefault().language)
            .build()

        runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    android.util.Log.w(TAG, "HTTP ${response.code} for artist $artistId")
                    return@withContext null
                }
                val html = response.body?.string() ?: return@withContext null
                val page = parseHtml(html, artistId, resources)
                if (page != null) {
                    sessionCache[artistId] = page
                }
                page
            }
        }.onFailure {
            android.util.Log.w(TAG, "Failed to load web artist $artistId: ${it.message}")
        }.getOrNull()
    }

    fun parseHtml(html: String, artistId: String, resources: Resources? = null): ArtistPage? {
        val matches = scriptRegex.findAll(html)
        for (match in matches) {
            val content = match.groupValues[1].trim()
            if (content.length < 500 || !content.startsWith("eyJ")) continue

            val decoded = runCatching {
                val bytes = Base64.decode(content, Base64.DEFAULT)
                String(bytes, Charsets.UTF_8)
            }.getOrNull() ?: continue

            if (!decoded.contains(artistId)) continue

            val root = runCatching { JSONObject(decoded) }.getOrNull() ?: continue
            val items = root.optJSONObject("entities")?.optJSONObject("items") ?: continue
            val artistKey = "spotify:artist:$artistId"
            val artistData = items.optJSONObject(artistKey)
                ?: items.keys().asSequence().firstOrNull { it.startsWith("spotify:artist:") }?.let { items.optJSONObject(it) }
                ?: continue

            return parseArtistData(artistData, artistId, resources)
        }
        return null
    }

    /**
     * The same page from the gateway's `queryArtistOverview`; see
     * Gateway.artistOverview.
     *
     * The web page used to carry this very object in its HTML and no longer
     * does: it ships the player and fetches the artist afterwards, so reading
     * the HTML found nothing, and an artist's page fell through to a search
     * for their name — someone else's songs in the wrong order, and no singles
     * or EPs at all (#183).
     */
    fun parseOverview(json: String, artistId: String, resources: Resources? = null): ArtistPage? = runCatching {
        val artist = JSONObject(json).getJSONObject("data").getJSONObject("artistUnion")
        if (artist.optString("__typename") != "Artist") return null
        parseArtistData(artist, artistId, resources)
    }.getOrNull()

    private fun parseArtistData(data: JSONObject, artistId: String, resources: Resources?): ArtistPage {
        val profile = data.optJSONObject("profile")
        val name = profile?.optString("name").orEmpty()
        // optString reads a null as the word "null", which stood under "About".
        val biography = profile?.optJSONObject("biography")?.takeUnless { it.isNull("text") }
            ?.optString("text")?.takeIf { it.isNotBlank() }

        val stats = data.optJSONObject("stats")
        val followersCount = stats?.optInt("followers") ?: 0
        val monthlyListenersCount = stats?.optLong("monthlyListeners") ?: 0L

        val monthlyListenersFormatted = if (monthlyListenersCount > 0) {
            val locale = Locale.getDefault()
            val formattedCount = when {
                monthlyListenersCount >= 1_000_000 -> String.format(locale, "%.1f M", monthlyListenersCount / 1_000_000.0)
                monthlyListenersCount >= 1_000 -> String.format(locale, "%.1f K", monthlyListenersCount / 1_000.0)
                else -> String.format(locale, "%,d", monthlyListenersCount)
            }
            if (resources != null) {
                val quantity = monthlyListenersCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                resources.getQuantityString(R.plurals.monthly_listeners, quantity, formattedCount)
            } else {
                formattedCount
            }
        } else null

        val visuals = data.optJSONObject("visuals")
        val avatarUrl = extractBestImage(visuals?.optJSONObject("avatarImage")?.optJSONArray("sources"), 320)

        val disco = data.optJSONObject("discography")

        // Parse top tracks (strictly top 5)
        val topTracksArray = disco?.optJSONObject("topTracks")?.optJSONArray("items")
        val tracks = mutableListOf<CatalogTrack>()
        if (topTracksArray != null) {
            for (i in 0 until topTracksArray.length()) {
                val item = topTracksArray.optJSONObject(i) ?: continue
                val track = item.optJSONObject("track") ?: continue
                val uri = track.optString("uri")
                if (!uri.startsWith("spotify:track:")) continue

                val trackName = track.optString("name")
                val albumObj = track.optJSONObject("albumOfTrack")
                val albumName = albumObj?.optString("name").orEmpty()
                val coverArt = extractBestImage(albumObj?.optJSONObject("coverArt")?.optJSONArray("sources"), 300)

                val artistsArray = track.optJSONObject("artists")?.optJSONArray("items")
                val credited = mutableListOf<CatalogArtist>()
                if (artistsArray != null) {
                    for (j in 0 until artistsArray.length()) {
                        val aObj = artistsArray.optJSONObject(j) ?: continue
                        val aName = aObj.optJSONObject("profile")?.optString("name").orEmpty()
                        if (aName.isNotEmpty()) {
                            credited.add(CatalogArtist(aName, aObj.optString("uri").takeIf { it.isNotEmpty() }))
                        }
                    }
                }

                val explicit = track.optJSONObject("contentRating")?.optString("label") == "EXPLICIT"

                // Extract real duration from Spotify entity:
                // Typically duration.totalMilliseconds or trackDuration.totalMilliseconds or duration_ms
                val durationMs = track.optJSONObject("duration")?.optLong("totalMilliseconds")
                    ?: track.optJSONObject("trackDuration")?.optLong("totalMilliseconds")
                    ?: track.optLong("durationMs")
                    ?: track.optLong("duration_ms")
                    ?: track.optLong("duration")
                    ?: 0L

                tracks.add(
                    CatalogTrack(
                        uri = uri,
                        name = trackName,
                        artist = credited.joinToString(", ") { it.name },
                        artistUri = credited.firstOrNull()?.uri,
                        artists = credited,
                        album = albumName,
                        albumUri = albumObj?.optString("uri")?.takeIf { it.startsWith("spotify:album:") },
                        durationMs = durationMs,
                        explicit = explicit,
                        artworkUrl = coverArt,
                    ),
                )
            }
        }


        fun extractReleases(sectionKey: String): List<SearchItem> =
            releasesIn(disco?.optJSONObject(sectionKey), resources)

        val albumsList = extractReleases("albums") + extractReleases("compilations")
        val singlesList = extractReleases("singles")

        val latestObj = disco?.optJSONObject("latest")
        val latestRelease = if (latestObj != null) {
            val lUri = latestObj.optString("uri")
            if (lUri.startsWith("spotify:album:")) {
                val lTitle = latestObj.optString("name")
                val lDate = latestObj.optJSONObject("date")?.optInt("year")?.takeIf { it > 0 }?.toString()
                    ?: latestObj.optString("date").take(4)
                val lCover = extractBestImage(latestObj.optJSONObject("coverArt")?.optJSONArray("sources"), 300)
                val totalCount = latestObj.optJSONObject("tracks")?.optInt("totalCount") ?: 1
                ArtistRelease(
                    uri = lUri,
                    title = lTitle,
                    artworkUrl = lCover,
                    releaseDate = lDate,
                    trackCount = totalCount,
                )
            } else null
        } else null

        val related = data.optJSONObject("relatedContent")

        // Records of others this artist is on, as the page's own row.
        val appearsOn = mutableListOf<SearchItem>()
        related?.optJSONObject("appearsOn")?.optJSONArray("items")?.let { groups ->
            for (i in 0 until groups.length()) {
                val releases = groups.optJSONObject(i)?.optJSONObject("releases")?.optJSONArray("items") ?: continue
                for (j in 0 until releases.length()) {
                    val rel = releases.optJSONObject(j) ?: continue
                    val uri = rel.optString("uri").takeIf { it.startsWith("spotify:album:") } ?: continue
                    val by = rel.optJSONObject("artists")?.optJSONArray("items")?.optJSONObject(0)
                        ?.optJSONObject("profile")?.optString("name").orEmpty()
                    appearsOn += SearchItem(
                        uri = uri,
                        title = rel.optString("name"),
                        subtitle = by,
                        artworkUrl = extractBestImage(rel.optJSONObject("coverArt")?.optJSONArray("sources"), 300),
                    )
                }
            }
        }

        val relatedArtists = mutableListOf<SearchItem>()
        related?.optJSONObject("relatedArtists")?.optJSONArray("items")?.let { items ->
            for (i in 0 until items.length()) {
                val other = items.optJSONObject(i) ?: continue
                val uri = other.optString("uri").takeIf { it.startsWith("spotify:artist:") } ?: continue
                val otherName = other.optJSONObject("profile")?.optString("name").orEmpty()
                if (otherName.isEmpty()) continue
                relatedArtists += SearchItem(
                    uri = uri,
                    title = otherName,
                    subtitle = resources?.getString(R.string.artist) ?: "Artist",
                    artworkUrl = extractBestImage(
                        other.optJSONObject("visuals")?.optJSONObject("avatarImage")?.optJSONArray("sources"),
                        320,
                    ),
                )
            }
        }

        return ArtistPage(
            playlists = emptyList(),
            tracks = tracks.take(5),
            latest = latestRelease,
            albums = albumsList,
            singles = singlesList,
            // A record and its reissue under the same name read as one.
            appearsOn = appearsOn.distinctBy { "${it.title.lowercase()}|${it.subtitle.lowercase()}" },
            relatedArtists = relatedArtists,
            followers = followersCount,
            genres = emptyList(),
            monthlyListeners = monthlyListenersFormatted,
            name = name.takeIf { it.isNotEmpty() },
            artworkUrl = avatarUrl,
            biography = biography,
        )
    }


    /**
     * The releases of one discography shelf ("albums", "singles"...), newest
     * first, one per name; the same rows the overview and the whole
     * discography both carry.
     */
    private fun releasesIn(section: JSONObject?, resources: Resources?): List<SearchItem> {
        val items = section?.optJSONArray("items") ?: return emptyList()
        val list = mutableListOf<Pair<SearchItem, Int>>()
        for (i in 0 until items.length()) {
            val group = items.optJSONObject(i) ?: continue
            val releases = group.optJSONObject("releases")?.optJSONArray("items") ?: continue
            for (j in 0 until releases.length()) {
                val rel = releases.optJSONObject(j) ?: continue
                val uri = rel.optString("uri")
                if (!uri.startsWith("spotify:album:")) continue

                val title = rel.optString("name")
                val type = rel.optString("type")
                val yearInt = rel.optJSONObject("date")?.optInt("year")?.takeIf { it > 0 }
                    ?: rel.optString("date").take(4).toIntOrNull()
                    ?: 0
                val yearStr = if (yearInt > 0) yearInt.toString() else ""

                val trackCount = rel.optJSONObject("tracks")?.optInt("totalCount") ?: 0
                val label = when (type) {
                    "EP" -> "EP"
                    // Spotify files EPs under singles; more than one song
                    // is what the Web API path calls an EP too.
                    "SINGLE" -> if (trackCount > 1) "EP" else resources?.getString(R.string.single) ?: "Single"
                    "ALBUM" -> resources?.getString(R.string.album) ?: "Album"
                    "COMPILATION" -> resources?.getString(R.string.compilation) ?: "Compilation"
                    else -> ""
                }
                val subtitle = if (label.isNotEmpty() && yearStr.isNotEmpty()) "$label • $yearStr" else yearStr.ifEmpty { label }
                val cover = extractBestImage(rel.optJSONObject("coverArt")?.optJSONArray("sources"), 300)
                list += SearchItem(uri = uri, title = title, subtitle = subtitle, artworkUrl = cover) to yearInt
            }
        }
        return list.distinctBy { releaseKey(it.first) }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    /**
     * What makes two releases the same one to a reader: the name, and the kind
     * and year under it. By the name alone, a second album called what an
     * earlier one was called was left out as a copy of it.
     */
    fun releaseKey(release: SearchItem): String = "${release.title.lowercase()}|${release.subtitle.lowercase()}"

    /**
     * One page of a discography shelf from the gateway's own query for it
     * (see Gateway.artistDiscography), and how many the shelf holds in all.
     * [shelf] is the key in the answer: "singles", "albums", "compilations".
     */
    fun parseDiscography(json: String, shelf: String, resources: Resources? = null): Pair<List<SearchItem>, Int>? = runCatching {
        val artist = JSONObject(json).getJSONObject("data").getJSONObject("artistUnion")
        if (artist.optString("__typename") != "Artist") return null
        val section = artist.optJSONObject("discography")?.optJSONObject(shelf) ?: return null
        releasesIn(section, resources) to section.optInt("totalCount")
    }.getOrNull()

    private fun extractBestImage(sources: JSONArray?, preferredWidth: Int): String? {
        if (sources == null || sources.length() == 0) return null
        var fallback: String? = null
        for (i in 0 until sources.length()) {
            val src = sources.optJSONObject(i) ?: continue
            val url = src.optString("url").takeIf { it.isNotEmpty() } ?: continue
            val width = src.optInt("width")
            if (width in (preferredWidth - 40)..(preferredWidth + 60)) return url
            if (fallback == null) fallback = url
        }
        return fallback
    }
}

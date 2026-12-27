package dev.lelonio.square.data

import dev.lelonio.square.backend.SearchLabels
import dev.lelonio.square.backend.youtube.YouTubeBackend
import java.text.Normalizer
import org.json.JSONObject

/**
 * Local search over downloaded songs, videos, episodes, playlists, albums,
 * artists, and downloaded synced lyrics.
 *
 * Keeps matching pure and free of Android framework state so offline search
 * and unit tests share the exact same ranking and deduplication logic.
 */
object DownloadedMusicSearch {

    private val DIACRITICS = Regex("\\p{Mn}+")
    private val WHITESPACE = Regex("\\s+")

    /** Lowercases, strips diacritics, and collapses repeated whitespace. */
    fun normalize(text: String): String {
        if (text.isBlank()) return ""
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        return DIACRITICS.replace(decomposed, "")
            .lowercase()
            .replace(WHITESPACE, " ")
            .trim()
    }

    /** Splits a normalized query into non-blank tokens. */
    fun tokens(query: String): List<String> =
        normalize(query).split(' ').filter { it.isNotEmpty() }

    /**
     * Flattens stored lyrics JSON (`{"lines":[{"text":"..."}]}`) into plain
     * normalized searchable text.
     */
    fun extractLyricsText(rawJson: String?): String? {
        if (rawJson.isNullOrBlank()) return null
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val lines = obj.optJSONArray("lines") ?: return null
        val text = buildString {
            for (i in 0 until lines.length()) {
                val line = lines.optJSONObject(i)?.optString("text")?.trim().orEmpty()
                if (line.isNotEmpty()) {
                    if (isNotEmpty()) append(' ')
                    append(line)
                }
            }
        }
        return normalize(text).takeIf { it.isNotEmpty() }
    }

    /**
     * Whether [track] matches [query] across its title, artist(s), and album,
     * optionally checking downloaded lyrics when metadata does not match.
     */
    fun matchesTrack(
        track: CatalogTrack,
        query: String,
        includeDownloadedLyrics: Boolean = false,
        lyricsText: String? = null,
    ): Boolean {
        val needle = normalize(query)
        if (needle.isEmpty()) return true
        val queryTokens = needle.split(' ').filter { it.isNotEmpty() }
        if (metadataScore(track, needle, queryTokens) > 0) return true
        if (!includeDownloadedLyrics) return false
        val normalizedLyrics = lyricsText
            ?: if (dev.lelonio.square.download.DownloadExtras.keeps(track.uri)) {
                extractLyricsText(dev.lelonio.square.download.DownloadExtras.lyrics(track.uri))
            } else {
                null
            }
        return lyricsMatches(normalizedLyrics, needle, queryTokens)
    }

    fun search(
        query: String,
        files: Map<String, DownloadStore.FileRecord>,
        trackOf: (String) -> CatalogTrack?,
        owners: Map<String, List<String>>,
        labelOf: (String) -> DownloadStore.OwnerLabel?,
        lyricsOf: (String) -> String?,
        labels: SearchLabels,
        extraTracks: List<CatalogTrack> = emptyList(),
    ): SearchResults {
        val needle = normalize(query)
        if (needle.isEmpty()) return SearchResults()
        val queryTokens = needle.split(' ').filter { it.isNotEmpty() }

        val candidateTracks = LinkedHashMap<String, CatalogTrack>()
        for (uri in files.keys) {
            val track = trackOf(uri) ?: continue
            candidateTracks[uri] = track
        }
        for (track in extraTracks) {
            candidateTracks.putIfAbsent(track.uri, track)
        }

        val scoredTracks = mutableListOf<ScoredTrack>()
        val lyricMatches = mutableSetOf<String>()

        for (track in candidateTracks.values) {
            val metaScore = metadataScore(track, needle, queryTokens)
            if (metaScore > 0) {
                scoredTracks += ScoredTrack(track, metaScore)
                continue
            }
            val normalizedLyrics = lyricsOf(track.uri)?.let(::normalize)?.takeIf { it.isNotEmpty() }
            if (lyricsMatches(normalizedLyrics, needle, queryTokens)) {
                lyricMatches += track.uri
                val phraseBonus = if (normalizedLyrics!!.contains(needle)) 15 else 0
                scoredTracks += ScoredTrack(track, SCORE_LYRICS + phraseBonus)
            }
        }

        val sortedTracks = scoredTracks.sortedWith(
            compareByDescending<ScoredTrack> { it.score }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.track.name },
        )

        val tracks = mutableListOf<CatalogTrack>()
        val videos = mutableListOf<CatalogTrack>()
        val episodes = mutableListOf<CatalogTrack>()
        for (entry in sortedTracks) {
            when {
                entry.track.isEpisode -> episodes += entry.track
                entry.track.uri.startsWith(YouTubeBackend.VIDEO_PREFIX) -> videos += entry.track
                else -> tracks += entry.track
            }
        }

        val scoredAlbums = LinkedHashMap<String, ScoredItem>()
        val scoredArtists = LinkedHashMap<String, ScoredItem>()
        val scoredPlaylists = LinkedHashMap<String, ScoredItem>()

        for ((ownerUri, memberUris) in owners) {
            if (memberUris.none(files::containsKey)) continue
            val label = labelOf(ownerUri) ?: continue
            if (label.name.isBlank()) continue
            val memberTracks = memberUris.mapNotNull { candidateTracks[it] ?: trackOf(it) }
            val artwork = label.artworkUrl?.takeIf { it.isNotBlank() }
                ?: memberTracks.firstOrNull { !it.artworkUrl.isNullOrBlank() }?.artworkUrl
            when (label.kind) {
                DownloadStore.KIND_ALBUM -> {
                    val albumArtist = memberTracks.firstOrNull { it.artist.isNotBlank() }?.artist.orEmpty()
                    val score = maxOf(
                        textScore(label.name, needle, queryTokens, exactBonus = 110, prefixBonus = 80, containsBonus = 55),
                        textScore(albumArtist, needle, queryTokens, exactBonus = 45, prefixBonus = 30, containsBonus = 20),
                    )
                    if (score > 0) {
                        scoredAlbums[ownerUri] = ScoredItem(
                            item = SearchItem(
                                uri = ownerUri,
                                title = label.name,
                                subtitle = albumArtist.ifBlank { labels.album },
                                artworkUrl = artwork,
                            ),
                            score = score,
                            round = false,
                        )
                    }
                }

                DownloadStore.KIND_ARTIST -> {
                    val score = textScore(label.name, needle, queryTokens, exactBonus = 120, prefixBonus = 85, containsBonus = 60)
                    if (score > 0) {
                        scoredArtists[ownerUri] = ScoredItem(
                            item = SearchItem(
                                uri = ownerUri,
                                title = label.name,
                                subtitle = labels.artist,
                                artworkUrl = artwork,
                            ),
                            score = score,
                            round = true,
                        )
                    }
                }

                DownloadStore.KIND_PLAYLIST -> {
                    if (ownerUri == DownloadStore.SINGLES || ownerUri == DownloadStore.LIKED) continue
                    val score = textScore(label.name, needle, queryTokens, exactBonus = 105, prefixBonus = 75, containsBonus = 50)
                    if (score > 0) {
                        scoredPlaylists[ownerUri] = ScoredItem(
                            item = SearchItem(
                                uri = ownerUri,
                                title = label.name,
                                subtitle = labels.playlist,
                                artworkUrl = artwork,
                            ),
                            score = score,
                            round = false,
                        )
                    }
                }
            }
        }

        // Synthesize albums and artists from downloaded tracks so searching for
        // an artist or record works even when only individual tracks were saved.
        for (track in candidateTracks.values) {
            val albumUri = track.albumUri?.takeIf { it.isNotBlank() }
            if (albumUri != null && track.album.isNotBlank() && !scoredAlbums.containsKey(albumUri)) {
                val score = textScore(track.album, needle, queryTokens, exactBonus = 100, prefixBonus = 72, containsBonus = 48)
                if (score > 0) {
                    scoredAlbums[albumUri] = ScoredItem(
                        item = SearchItem(
                            uri = albumUri,
                            title = track.album,
                            subtitle = track.artist.ifBlank { labels.album },
                            artworkUrl = track.artworkUrl,
                        ),
                        score = score,
                        round = false,
                    )
                }
            }
            val creditedArtists = buildList {
                addAll(track.artists)
                if (isEmpty() && track.artist.isNotBlank() && !track.artistUri.isNullOrBlank()) {
                    add(CatalogArtist(name = track.artist, uri = track.artistUri))
                }
            }
            for (artist in creditedArtists) {
                val artistUri = artist.uri?.takeIf { it.isNotBlank() } ?: continue
                if (artist.name.isBlank() || scoredArtists.containsKey(artistUri)) continue
                val score = textScore(artist.name, needle, queryTokens, exactBonus = 115, prefixBonus = 82, containsBonus = 55)
                if (score > 0) {
                    scoredArtists[artistUri] = ScoredItem(
                        item = SearchItem(
                            uri = artistUri,
                            title = artist.name,
                            subtitle = labels.artist,
                            artworkUrl = track.artworkUrl,
                        ),
                        score = score,
                        round = true,
                    )
                }
            }
        }

        val artists = scoredArtists.values
            .sortedWith(compareByDescending<ScoredItem> { it.score }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.item.title })
        val albums = scoredAlbums.values
            .sortedWith(compareByDescending<ScoredItem> { it.score }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.item.title })
        val playlists = scoredPlaylists.values
            .sortedWith(compareByDescending<ScoredItem> { it.score }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.item.title })

        val topCandidates = buildList {
            sortedTracks.forEach { add(ScoredHit(SearchHit(track = it.track), it.score, it.track.name)) }
            artists.forEach { add(ScoredHit(SearchHit(item = it.item, round = true), it.score, it.item.title)) }
            albums.forEach { add(ScoredHit(SearchHit(item = it.item, round = false), it.score, it.item.title)) }
            playlists.forEach { add(ScoredHit(SearchHit(item = it.item, round = false), it.score, it.item.title)) }
        }
        val top = topCandidates
            .sortedWith(compareByDescending<ScoredHit> { it.score }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label })
            .distinctBy { it.hit.uri }
            .take(TOP_LIMIT)
            .map { it.hit }

        return SearchResults(
            top = top,
            tracks = tracks,
            artists = artists.map { it.item },
            albums = albums.map { it.item },
            playlists = playlists.map { it.item },
            videos = videos,
            lyricMatches = lyricMatches,
            episodes = episodes,
        )
    }

    /**
     * Merges downloaded and online search results while deduplicating every
     * section by URI and unioning lyric match markers.
     */
    fun merge(downloaded: SearchResults, online: SearchResults): SearchResults =
        SearchResults(
            top = (downloaded.top + online.top).distinctBy { it.uri },
            tracks = (downloaded.tracks + online.tracks).distinctBy { it.uri },
            artists = (downloaded.artists + online.artists).distinctBy { it.uri },
            albums = (downloaded.albums + online.albums).distinctBy { it.uri },
            playlists = (downloaded.playlists + online.playlists).distinctBy { it.uri },
            videos = (downloaded.videos + online.videos).distinctBy { it.uri },
            lyricMatches = downloaded.lyricMatches + online.lyricMatches,
            podcasts = (downloaded.podcasts + online.podcasts).distinctBy { it.uri },
            episodes = (downloaded.episodes + online.episodes).distinctBy { it.uri },
        )

    private fun metadataScore(track: CatalogTrack, needle: String, queryTokens: List<String>): Int {
        val title = normalize(track.name)
        val artist = normalize(
            (listOf(track.artist) + track.artists.map { it.name })
                .filter { it.isNotBlank() }
                .joinToString(" "),
        )
        val album = normalize(track.album)
        val combined = listOf(title, artist, album).filter { it.isNotEmpty() }.joinToString(" ")
        if (combined.isEmpty() || !queryTokens.all(combined::contains)) return 0

        var score = SCORE_TOKEN_MATCH
        when {
            title == needle -> score = maxOf(score, SCORE_TITLE_EXACT)
            title.startsWith(needle) -> score = maxOf(score, SCORE_TITLE_PREFIX)
            title.contains(needle) -> score = maxOf(score, SCORE_TITLE_SUBSTRING)
        }
        when {
            artist == needle -> score = maxOf(score, SCORE_ARTIST_EXACT)
            artist.startsWith(needle) -> score = maxOf(score, SCORE_ARTIST_PREFIX)
            artist.contains(needle) -> score = maxOf(score, SCORE_ARTIST_SUBSTRING)
        }
        if (album.contains(needle)) {
            score = maxOf(score, SCORE_ALBUM_SUBSTRING)
        }
        return score
    }

    private fun textScore(
        text: String,
        needle: String,
        queryTokens: List<String>,
        exactBonus: Int,
        prefixBonus: Int,
        containsBonus: Int,
    ): Int {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return 0
        return when {
            normalized == needle -> exactBonus
            normalized.startsWith(needle) -> prefixBonus
            normalized.contains(needle) -> containsBonus
            queryTokens.size > 1 && queryTokens.all(normalized::contains) -> (containsBonus - 10).coerceAtLeast(1)
            else -> 0
        }
    }

    private fun lyricsMatches(normalizedLyrics: String?, needle: String, queryTokens: List<String>): Boolean {
        if (normalizedLyrics.isNullOrEmpty()) return false
        if (normalizedLyrics.contains(needle)) return true
        return queryTokens.size >= 2 && queryTokens.all(normalizedLyrics::contains)
    }

    private data class ScoredTrack(val track: CatalogTrack, val score: Int)
    private data class ScoredItem(val item: SearchItem, val score: Int, val round: Boolean)
    private data class ScoredHit(val hit: SearchHit, val score: Int, val label: String)

    private const val SCORE_TITLE_EXACT = 120
    private const val SCORE_TITLE_PREFIX = 95
    private const val SCORE_TITLE_SUBSTRING = 75
    private const val SCORE_ARTIST_EXACT = 85
    private const val SCORE_ARTIST_PREFIX = 70
    private const val SCORE_ARTIST_SUBSTRING = 55
    private const val SCORE_ALBUM_SUBSTRING = 45
    private const val SCORE_TOKEN_MATCH = 35
    private const val SCORE_LYRICS = 25
    private const val TOP_LIMIT = 4
}

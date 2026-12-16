package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.Lyrics
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Synchronized lyrics provider backed by NetEase Cloud Music.
 *
 * Upgraded with Lyricofy's YRC syllable-by-syllable and KLYRIC word-by-word support:
 * requests `os=pc&lv=-1&kv=-1&tv=-1&yv=-1` and prioritizes YRC -> KLYRIC -> LRC,
 * searching via `/api/cloudsearch/pc` with `/api/search/pc` fallback.
 */
object NetEase {

    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private const val CLOUD_SEARCH_URL = "https://music.163.com/api/cloudsearch/pc"
    private const val SEARCH_URL = "https://music.163.com/api/search/pc"
    private const val LYRIC_URL = "https://music.163.com/api/song/lyric"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val COOKIE = "os=pc; NMTID=00OAVK3xqDG726ITU6jopU6jF2yMk0AAAGCO8l1BA;"

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): Lyrics? = withContext(Dispatchers.IO) {
        val cleanTitle = title.songTitle()
        val artists = artist.allArtists()

        for (candidateArtist in artists) {
            val result = query(cleanTitle, candidateArtist, durationMs)
            if (result != null) return@withContext result
        }

        if (artists.size > 1) {
            query(cleanTitle, "", durationMs)?.let { return@withContext it }
        }

        null
    }

    private fun query(title: String, artist: String, durationMs: Long): Lyrics? {
        val q = if (artist.isBlank()) title else "$title $artist"
        val songId = searchSongId(CLOUD_SEARCH_URL, q, artist, durationMs)
            ?: searchSongId(SEARCH_URL, q, artist, durationMs)
            ?: (if (artist.isNotBlank()) searchSongId(CLOUD_SEARCH_URL, title, artist, durationMs) else null)
            ?: return null

        val lyricReq = Request.Builder()
            .url("$LYRIC_URL?id=$songId&os=pc&lv=-1&kv=-1&tv=-1&yv=-1")
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", COOKIE)
            .build()

        val lyricBody = runCatching {
            http.newCall(lyricReq).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return null

        val lyricRoot = runCatching { JSONObject(lyricBody) }.getOrNull() ?: return null

        // Priority 1: Syllable-by-syllable YRC format
        val rawYrc = lyricRoot.optJSONObject("yrc")?.optString("lyric")?.takeIf { it.isNotBlank() }
        if (rawYrc != null) {
            val yrcLines = LyricifyParser.parseYrc(rawYrc)
            if (yrcLines.isNotEmpty()) return Lyrics(lines = yrcLines, synced = true)
        }

        // Priority 2: Word-by-word KLYRIC karaoke format
        val rawKlyric = lyricRoot.optJSONObject("klyric")?.optString("lyric")?.takeIf { it.isNotBlank() }
        if (rawKlyric != null) {
            LyricifyParser.parseAutoToLyrics(rawKlyric)?.let { return it }
        }

        // Priority 3: Standard LRC with line timestamps & estimated word sweep
        val rawLrc = lyricRoot.optJSONObject("lrc")?.optString("lyric")?.takeIf { it.isNotBlank() }
            ?: return null

        return LyricifyParser.parseAutoToLyrics(rawLrc)
    }

    private fun searchSongId(endpoint: String, query: String, artist: String, durationMs: Long): Long? {
        val searchEncoded = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrNull() ?: return null
        val searchReq = Request.Builder()
            .url("$endpoint?s=$searchEncoded&type=1&offset=0&limit=6")
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", COOKIE)
            .build()

        val searchBody = runCatching {
            http.newCall(searchReq).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return null

        val root = runCatching { JSONObject(searchBody) }.getOrNull() ?: return null
        val songs = root.optJSONObject("result")?.optJSONArray("songs") ?: return null
        if (songs.length() == 0) return null

        var bestSongId: Long? = null
        var minDiff = Long.MAX_VALUE

        val targetArtistLower = artist.lowercase().trim()
        val hasTargetArtist = targetArtistLower.isNotEmpty()

        for (i in 0 until songs.length().coerceAtMost(10)) {
            val song = songs.optJSONObject(i) ?: continue
            val id = song.optLong("id")
            if (id <= 0) continue

            val artistArray = song.optJSONArray("ar") ?: song.optJSONArray("artists")
            val songArtists = (0 until (artistArray?.length() ?: 0)).mapNotNull {
                artistArray?.optJSONObject(it)?.optString("name")?.lowercase()
            }
            val matchesArtist = !hasTargetArtist || songArtists.any {
                it.contains(targetArtistLower) || targetArtistLower.contains(it)
            }
            if (hasTargetArtist && !matchesArtist) continue

            val songDur = song.optLong("dt", song.optLong("duration", 0L))
            val diff = if (durationMs > 0 && songDur > 0) abs(songDur - durationMs) else 0L

            if (diff < minDiff) {
                minDiff = diff
                bestSongId = id
            }
        }

        if (durationMs > 0 && minDiff > 8000L && bestSongId != null) {
            return null
        }

        return bestSongId
    }
}

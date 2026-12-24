package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.LyricLine
import dev.lelonio.square.data.Lyrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Lyrics from LrcLib, for tracks YouTube has none for.
 *
 * YouTube Music does carry lyrics, but only for accounts with a Premium
 * subscription and only through a browse endpoint that answers nothing without
 * one. LrcLib is an open, unauthenticated database of synced lyrics built for
 * exactly this, so it is what this backend asks — and it means the lyrics work
 * whether or not anyone has signed in.
 *
 * A miss is the ordinary case for a lot of the catalogue, so everything here
 * answers null rather than raising.
 */
object LrcLib {

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /**
     * @param durationMs used to tell versions apart — a single, an album cut and
     *   a live take share a title and an artist, and the length is what
     *   distinguishes them. LrcLib matches it within a couple of seconds.
     */
    suspend fun lyrics(title: String, artist: String, durationMs: Long): Lyrics? =
        withContext(Dispatchers.IO) {
            val cleaned = title.songTitle()
            val primary = artist.primaryArtist()

            // 1. Exact match with cleaned title, full artist and duration
            var body = get(url(cleaned, artist, durationMs))

            // 2. Exact match with primary artist and duration
            if (body == null && primary != artist) {
                body = get(url(cleaned, primary, durationMs))
            }

            if (body != null) {
                parseJson(body)?.let { return@withContext it }
            }

            // 3. Exact match with primary artist without duration
            val named = get(url(cleaned, primary, durationMs = null))
                ?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (named != null && fits(named, durationMs)) {
                (timed(named) ?: untimed(named))?.let { return@withContext it }
            }

            // 4. Fallback search via /api/search when exact lookup misses,
            // and last the words of another version of the song, whose times
            // are not this one's.
            get(searchUrl("$cleaned $primary".trim()))
                ?.let { runCatching { org.json.JSONArray(it) }.getOrNull() }
                ?.let { pick(it, cleaned, durationMs) }
                ?: named?.let(::untimed)
        }

    internal fun parseJson(body: String): Lyrics? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        return timed(json) ?: untimed(json)
    }

    private fun timed(json: JSONObject): Lyrics? =
        json.words("syncedLyrics")?.let { LyricifyParser.parseAutoToLyrics(it) ?: parseLrc(it) }

    private fun untimed(json: JSONObject): Lyrics? =
        json.words("plainLyrics")?.let { LyricifyParser.parsePlainLyrics(it) ?: parsePlain(it) }

    /**
     * Null where there are none, which LrcLib writes as null and Android's
     * optString reads as the word "null": a song with only plain lyrics was
     * taken for one with times, and shown without any.
     */
    private fun JSONObject.words(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private fun parsePlain(plain: String): Lyrics = Lyrics(
        lines = plain.lines()
            .filter { it.isNotBlank() }
            .map { LyricLine(startTimeMs = null, text = it.trim()) },
        synced = false,
    )

    /** How far apart in seconds the two lengths are; null where one is not known. */
    private fun apart(item: JSONObject, durationMs: Long): Double? {
        val length = item.optDouble("duration", 0.0)
        return if (durationMs > 0 && length > 0) kotlin.math.abs(length - durationMs / 1000.0) else null
    }

    private fun fits(item: JSONObject, durationMs: Long): Boolean = (apart(item, durationMs) ?: 0.0) <= MAX_APART

    /**
     * What a search found for the song, if it found it.
     *
     * A search answers with whatever is nearest to the words asked for, so
     * the length says whether it is this song and this version of it, and the
     * title where no length is known. The first one with times, whatever its
     * length, was the words of another song, or of this one at other times.
     */
    internal fun pick(found: org.json.JSONArray, title: String, durationMs: Long): Lyrics? {
        val items = (0 until found.length().coerceAtMost(10)).mapNotNull(found::optJSONObject)
            .filter { item ->
                fits(item, durationMs) && (apart(item, durationMs) != null ||
                    item.optString("trackName").songTitle().equals(title, ignoreCase = true))
            }
            .sortedBy { apart(it, durationMs) ?: 0.0 }
        return items.firstNotNullOfOrNull(::timed) ?: items.firstNotNullOfOrNull(::untimed)
    }

    private fun searchUrl(query: String): String =
        "https://lrclib.net/api/search?q=" + java.net.URLEncoder.encode(query, "UTF-8")

    private fun url(title: String, artist: String, durationMs: Long?): String = buildString {
        append("https://lrclib.net/api/get?track_name=")
        append(java.net.URLEncoder.encode(title, "UTF-8"))
        append("&artist_name=")
        append(java.net.URLEncoder.encode(artist, "UTF-8"))
        if (durationMs != null && durationMs > 0) {
            append("&duration=").append(durationMs / 1000)
        }
    }

    /** Null on anything but a 200, which includes LrcLib's 404 for "no match". */
    private fun get(url: String): String? = runCatching {
        val request = Request.Builder()
            .url(url)
            // LrcLib asks clients to identify themselves.
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else response.body.string()
        }
    }.getOrNull()

    /**
     * `[mm:ss.xx] words` per line.
     *
     * Lines with no words are kept as timed blanks rather than dropped: they are
     * the instrumental gaps, and without them the view holds the previous line
     * highlighted through a stretch where nothing is being sung.
     */
    private fun parseLrc(raw: String): Lyrics? {
        val lines = raw.lines().mapNotNull { line ->
            val match = LRC_LINE.find(line) ?: return@mapNotNull null
            val (minutes, seconds, fraction, text) = match.destructured
            val startMs = minutes.toLong() * 60_000 +
                seconds.toLong() * 1_000 +
                // Two digits are hundredths, three are milliseconds.
                fraction.padEnd(3, '0').take(3).toLong()
            LyricLine(startTimeMs = startMs, text = text.trim())
        }
        return lines.takeIf { it.isNotEmpty() }?.let { Lyrics(it, synced = true) }
    }

    private val LRC_LINE = Regex("\\[(\\d{1,2}):(\\d{2})[.:](\\d{2,3})\\](.*)")

    /** Further apart than this in seconds, it is another version. */
    private const val MAX_APART = 4.0

    private const val USER_AGENT = "Square (https://github.com/lelonio/square)"
}

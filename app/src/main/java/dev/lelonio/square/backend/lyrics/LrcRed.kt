package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.Lyrics
import dev.lelonio.square.data.LyricsCredit
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Open Apple Music TTML syllable-synced catalog via https://lrc.red (ported from Lyricofy).
 *
 * No API key required; searches `search.json`, scores hits by title/artist/remix/duration,
 * fetches `/s/{isrc}.ttml`, and credits lrc.red in the lyrics footer.
 */
object LrcRed {

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private const val BASE_URL = "https://lrc.red"
    private const val USER_AGENT = "Lyricify-Android/2.0 (Android; Cloud-Music-Sync)"

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): Lyrics? = withContext(Dispatchers.IO) {
        val cleanTitle = title.songTitle()
        val cleanArtist = artist.primaryArtist()
        val query = listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return@withContext null

        val searchReq = Request.Builder()
            .url("$BASE_URL/search.json?q=${URLEncoder.encode(query, "UTF-8")}")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()

        val searchBody = runCatching {
            http.newCall(searchReq).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return@withContext null

        val hits = runCatching { JSONObject(searchBody).optJSONArray("hits") }.getOrNull() ?: return@withContext null
        if (hits.length() == 0) return@withContext null

        val isrc = pick(hits, cleanTitle, cleanArtist, durationMs) ?: return@withContext null
        val ttmlReq = Request.Builder()
            .url("$BASE_URL/s/${URLEncoder.encode(isrc, "UTF-8")}.ttml")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/xml, text/xml, */*")
            .build()

        val xml = runCatching {
            http.newCall(ttmlReq).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return@withContext null

        Ttml.parse(xml)?.copy(credit = LyricsCredit(provider = "lrc.red"))
    }

    /**
     * The release whose words are this song's, by ISRC, or null for none.
     *
     * One of another length is not it, however well it is named: the times are
     * of that release, and the words ran off the music. "Alors on danse" at
     * 3:55 was shown the Extended Mix's, listed at 3:41 (#268). Those left out,
     * what remains has to be named as the song is, or the next best would be
     * another song that happens to be as long.
     */
    internal fun pick(hits: JSONArray, cleanTitle: String, cleanArtist: String, durationMs: Long): String? {
        val durationSec = (durationMs / 1000.0).takeIf { durationMs > 0L }
        val wantRemix = cleanTitle.contains("remix", ignoreCase = true)

        var bestIsrc: String? = null
        var bestScore = Int.MIN_VALUE

        for (i in 0 until hits.length()) {
            val hit = hits.optJSONObject(i) ?: continue
            val isrc = hit.optString("isrc", "").trim()
            if (isrc.isEmpty()) continue

            var score = 0
            val hitTitle = hit.optString("title", "")
            val hitArtist = hit.optString("artist", "")
            val hitDur = hit.optDouble("duration", 0.0)
            if (!sameLength((hitDur * 1000).toLong(), durationMs)) continue
            if (!names(hitTitle, cleanTitle)) continue
            // An artist spelt in another alphabet cannot be compared.
            if (latin(hitArtist) == latin(cleanArtist) && !names(hitArtist, cleanArtist)) continue
            if (hitTitle.equals(cleanTitle, ignoreCase = true)) {
                score += 100
            } else if (hitTitle.contains(cleanTitle, ignoreCase = true)) {
                score += 50
            }

            if (cleanArtist.isNotBlank()) {
                if (hitArtist.equals(cleanArtist, ignoreCase = true)) {
                    score += 80
                } else if (hitArtist.contains(cleanArtist, ignoreCase = true) ||
                    cleanArtist.contains(hitArtist, ignoreCase = true)
                ) {
                    score += 45
                }
            }

            if (!wantRemix && hitTitle.contains("remix", ignoreCase = true)) score -= 40
            if (!wantRemix && hitTitle.contains("mixed", ignoreCase = true)) score -= 40

            if (durationSec != null && hitDur > 0.0) {
                score += if (abs(hitDur - durationSec) <= 3.0) 30 else 10
            }

            if (score > bestScore) {
                bestScore = score
                bestIsrc = isrc
            }
        }

        return bestIsrc
    }

    /** Whether one name holds the other, but for case, accents, spaces and punctuation; an empty one says nothing. */
    private fun names(found: String, wanted: String): Boolean {
        val a = letters(found)
        val b = letters(wanted)
        return b.isEmpty() || (a.isNotEmpty() && (a.contains(b) || b.contains(a)))
    }

    private fun letters(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFD).lowercase().filter(Char::isLetterOrDigit)

    private fun latin(name: String): Boolean = letters(name).any { it in 'a'..'z' }
}

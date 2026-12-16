package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.Lyrics
import dev.lelonio.square.data.LyricsCredit
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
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

            if (durationSec != null && hit.has("duration")) {
                val hitDur = hit.optDouble("duration", -1.0)
                if (hitDur > 0.0) {
                    val diff = abs(hitDur - durationSec)
                    score += when {
                        diff <= 3.0 -> 30
                        diff <= 10.0 -> 10
                        else -> -20
                    }
                }
            }

            if (score > bestScore) {
                bestScore = score
                bestIsrc = isrc
            }
        }

        val isrc = bestIsrc ?: return@withContext null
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
}

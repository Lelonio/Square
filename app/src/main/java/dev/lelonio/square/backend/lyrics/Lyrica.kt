package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.LyricLine
import dev.lelonio.square.data.LyricWord
import dev.lelonio.square.data.Lyrics
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Multi-source syllable/word-synced lyrics provider backed by Lyrica (ported from Lyricofy).
 */
object Lyrica {

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private const val ENDPOINT = "https://lyrica.vercel.app/api/lyrics"
    private const val USER_AGENT = "Lyricify-Android/2.0 (Android; Cloud-Music-Sync)"

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
    ): Lyrics? = withContext(Dispatchers.IO) {
        val cleanTitle = title.songTitle()
        val cleanArtist = artist.primaryArtist()
        if (cleanTitle.isBlank()) return@withContext null

        val durationSec = (durationMs / 1000L).toInt().takeIf { it > 0 }
        val url = buildString {
            append(ENDPOINT)
            append("?track=").append(URLEncoder.encode(cleanTitle, "UTF-8"))
            append("&artist=").append(URLEncoder.encode(cleanArtist, "UTF-8"))
            if (durationSec != null) {
                append("&duration=").append(durationSec)
            }
            append("&sync=syllable")
        }

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()

        val body = runCatching {
            http.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return@withContext null

        runCatching { parse(JSONObject(body)) }.getOrNull()
    }

    internal fun parse(root: JSONObject): Lyrics? {
        val isSyllableType = root.optString("type").equals("syllable", ignoreCase = true) ||
            root.optString("syncType").equals("syllable", ignoreCase = true)

        // 1. Structured lines with words/syllables
        val linesArr = root.optJSONArray("lines")
        if (linesArr != null && linesArr.length() > 0) {
            val parsedLines = mutableListOf<LyricLine>()
            for (i in 0 until linesArr.length()) {
                val lineObj = linesArr.optJSONObject(i) ?: continue
                val startMs = lineObj.optLong("startMs", lineObj.optLong("startTimeMs", 0L))
                val endMs = lineObj.optLong("endMs", lineObj.optLong("endTimeMs", startMs + 3000L))
                val rawWords = lineObj.optJSONArray("words") ?: lineObj.optJSONArray("syllables")
                val words = mutableListOf<LyricWord>()
                if (rawWords != null) {
                    for (j in 0 until rawWords.length()) {
                        val wObj = rawWords.optJSONObject(j) ?: continue
                        val wText = wObj.optString("text", wObj.optString("word", ""))
                        if (wText.isEmpty()) continue
                        val wStart = wObj.optLong("startMs", wObj.optLong("startTimeMs", startMs))
                        val wEnd = wObj.optLong("endMs", wObj.optLong("endTimeMs", wStart + 300L))
                        words.add(LyricWord(startMs = wStart, endMs = wEnd, text = wText))
                    }
                }
                val text = lineObj.optString("text", "").takeIf { it.isNotBlank() }
                    ?: if (words.isNotEmpty()) words.joinToString("") { it.text }.trim() else "♪"
                val hasSyl = lineObj.has("syllables") || isSyllableType
                parsedLines.add(
                    LyricLine(
                        startTimeMs = startMs,
                        endTimeMs = endMs,
                        words = words,
                        text = text,
                        isEstimatedWords = false,
                        isSyllablePrecise = hasSyl && words.isNotEmpty(),
                        isBackground = LyricifyParser.isParenthesisBackgroundText(text),
                    ),
                )
            }
            val filtered = LyricifyParser.filterIntroCredits(parsedLines)
            if (filtered.isNotEmpty()) return Lyrics(lines = filtered, synced = true)
        }

        // 2. Flat word array
        val flatWordsArr = root.optJSONArray("words")
        if (flatWordsArr != null && flatWordsArr.length() > 0) {
            val flatWords = mutableListOf<LyricWord>()
            for (i in 0 until flatWordsArr.length()) {
                val wObj = flatWordsArr.optJSONObject(i) ?: continue
                val wText = wObj.optString("text", wObj.optString("word", ""))
                if (wText.isEmpty()) continue
                val wStart = wObj.optLong("startMs", wObj.optLong("startTimeMs", 0L))
                val wEnd = wObj.optLong("endMs", wObj.optLong("endTimeMs", wStart + 300L))
                flatWords.add(LyricWord(startMs = wStart, endMs = wEnd, text = wText))
            }
            val grouped = LyricifyParser.groupWordsIntoLines(flatWords)
            if (grouped.isNotEmpty()) return Lyrics(lines = grouped, synced = true)
        }

        // 3. Synced or plain lyrics strings
        val synced = root.optString("syncedLyrics", "").takeIf { it.isNotBlank() }
        if (synced != null) {
            LyricifyParser.parseAutoToLyrics(synced)?.let { return it }
        }
        val rawLyrics = root.optString("lyrics", "").takeIf { it.isNotBlank() }
        if (rawLyrics != null) {
            LyricifyParser.parseAutoToLyrics(rawLyrics)?.let { return it }
            LyricifyParser.parsePlainLyrics(rawLyrics)?.let { return it }
        }

        return null
    }
}

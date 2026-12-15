package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.LyricLine
import dev.lelonio.square.data.LyricWord
import dev.lelonio.square.data.Lyrics
import dev.lelonio.square.data.LyricsCredit
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Open LyricsPlus (KPoe v2) provider ported from Lyricofy.
 *
 * No personal API key required. Aggregates syllable-synced lyrics from
 * Apple Music, Musixmatch Word, LyricsPlus Community, and Spotify with
 * full syllable timing, background vocal separation, and duet alignment.
 */
object LyricsPlus {

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private const val ENDPOINT = "https://lyricsplus.prjktla.my.id/v2/lyrics/get"
    private const val SOURCES = "apple,lyricsplus,musixmatch-word,musixmatch,spotify"
    private const val USER_AGENT = "Lyricify-Android/2.0 (Android; Cloud-Music-Sync)"

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
    ): Lyrics? = withContext(Dispatchers.IO) {
        val cleanTitle = title.songTitle()
        val cleanArtist = artist.primaryArtist()
        if (cleanTitle.isBlank()) return@withContext null

        val durationSec = (durationMs / 1000L).toInt().takeIf { it > 0 }
        val url = buildString {
            append(ENDPOINT)
            append("?title=").append(encode(cleanTitle))
            append("&artist=").append(encode(cleanArtist))
            if (!album.isNullOrBlank()) {
                append("&album=").append(encode(album))
            }
            if (durationSec != null) {
                append("&duration=").append(durationSec)
            }
            append("&source=").append(encode(SOURCES))
        }

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("X-Client-Package", "Lyricify-Android")
            .header("Accept", "application/json")
            .build()

        val body = runCatching {
            http.newCall(request).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        }.getOrNull() ?: return@withContext null

        runCatching { parse(JSONObject(body)) }.getOrNull()
    }

    internal fun parse(root: JSONObject): Lyrics? {
        val rawLines = root.optJSONArray("lyrics") ?: return null
        if (rawLines.length() == 0) return null

        val metadata = root.optJSONObject("metadata")
        val agentsObj = metadata?.optJSONObject("agents")
        val agents = mutableMapOf<String, String>()
        if (agentsObj != null) {
            val keys = agentsObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val type = agentsObj.optJSONObject(key)?.optString("type").orEmpty()
                if (type.isNotBlank()) agents[key] = type
            }
        }

        val type = root.optString("type")
        val isWordType = type.equals("Word", ignoreCase = true) ||
            type.equals("Syllable", ignoreCase = true)

        fun isOppositeSinger(singer: String?): Boolean {
            if (singer.isNullOrBlank()) return false
            if (singer.equals("v1", ignoreCase = true) || singer.equals("v1000", ignoreCase = true)) {
                return false
            }
            val agentType = agents[singer]
            if (agentType.equals("group", ignoreCase = true)) return false
            return true
        }

        val result = mutableListOf<LyricLine>()

        for (i in 0 until rawLines.length()) {
            val line = rawLines.optJSONObject(i) ?: continue
            val element = line.optJSONObject("element")
            val isOpposite = isOppositeSinger(element?.optString("singer")?.takeIf { it.isNotBlank() })

            val lineStart = line.optLong("time", 0L)
            val lineDur = line.optLong("duration", 0L)
            val lineEnd = if (lineDur > 0L) lineStart + lineDur else lineStart + 3000L
            val syllabus = line.optJSONArray("syllabus")

            if (syllabus != null && syllabus.length() > 0) {
                val leadWords = mutableListOf<LyricWord>()
                val bgRuns = mutableListOf<MutableList<LyricWord>>()
                var currentBgRun: MutableList<LyricWord>? = null

                for (j in 0 until syllabus.length()) {
                    val syl = syllabus.optJSONObject(j) ?: continue
                    val text = syl.optString("text", "")
                    if (text.isEmpty()) continue
                    val sStart = if (syl.has("time")) syl.optLong("time", lineStart) else lineStart
                    val sDur = syl.optLong("duration", 0L)
                    val sEnd = if (sDur > 0L) sStart + sDur else sStart + 300L
                    val isBg = syl.optBoolean("isBackground", false)

                    if (isBg) {
                        val startsNewGroup = currentBgRun != null &&
                            text.trimStart().startsWith("(") &&
                            currentBgRun.lastOrNull()?.text?.trimEnd()?.endsWith(")") == true
                        if (currentBgRun == null || startsNewGroup) {
                            currentBgRun = mutableListOf()
                            bgRuns.add(currentBgRun)
                        }
                        currentBgRun.add(LyricWord(startMs = sStart, endMs = sEnd, text = text))
                    } else {
                        currentBgRun = null
                        leadWords.add(LyricWord(startMs = sStart, endMs = sEnd, text = text))
                    }
                }

                val bgLines = bgRuns.mapNotNull { run ->
                    val normalizedRun = LyricifyParser.normalizeWordSpacing(run)
                    if (normalizedRun.isEmpty()) return@mapNotNull null
                    val bgText = LyricifyParser.normalizeParenText(normalizedRun.joinToString("") { it.text }).trim()
                    if (bgText.isEmpty()) return@mapNotNull null
                    val bgStart = normalizedRun.first().startMs
                    val bgEnd = normalizedRun.maxOf { it.endMs }.coerceAtLeast(bgStart + 300L)
                    LyricLine(
                        startTimeMs = bgStart,
                        endTimeMs = bgEnd,
                        words = normalizedRun,
                        text = bgText,
                        isSyllablePrecise = isWordType,
                        isEstimatedWords = false,
                        isBackground = true,
                        isOppositeAligned = isOpposite,
                    )
                }

                val normalizedLeadWords = LyricifyParser.normalizeWordSpacing(leadWords)
                if (normalizedLeadWords.isNotEmpty()) {
                    val leadText = LyricifyParser.normalizeParenText(normalizedLeadWords.joinToString("") { it.text }).trim()
                    val leadStartMs = normalizedLeadWords.first().startMs
                    val leadEndMs = if (bgLines.isEmpty()) {
                        maxOf(lineEnd, normalizedLeadWords.maxOf { it.endMs })
                    } else {
                        normalizedLeadWords.maxOf { it.endMs }
                    }.coerceAtLeast(leadStartMs + 300L)

                    result.add(
                        LyricLine(
                            startTimeMs = leadStartMs,
                            endTimeMs = leadEndMs,
                            words = normalizedLeadWords,
                            text = leadText.ifEmpty { "♪" },
                            isSyllablePrecise = isWordType,
                            isEstimatedWords = false,
                            isBackground = LyricifyParser.isParenthesisBackgroundText(leadText),
                            backgroundLines = bgLines,
                            isOppositeAligned = isOpposite,
                        ),
                    )
                } else if (bgLines.isNotEmpty()) {
                    result.addAll(bgLines)
                }
            } else {
                val textStr = line.optString("text", "").trim()
                if (textStr.isNotEmpty()) {
                    val estimatedWords = LyricifyParser.estimateWordTimings(textStr, lineStart, lineEnd)
                    result.add(
                        LyricLine(
                            startTimeMs = lineStart,
                            endTimeMs = lineEnd,
                            words = estimatedWords,
                            text = textStr,
                            isSyllablePrecise = false,
                            isEstimatedWords = estimatedWords.isNotEmpty(),
                            isBackground = LyricifyParser.isParenthesisBackgroundText(textStr),
                            isOppositeAligned = isOpposite,
                        ),
                    )
                }
            }
        }

        val cleaned = LyricifyParser.filterIntroCredits(result.sortedBy { it.startTimeMs ?: 0L })
        if (cleaned.isEmpty()) return null

        val credit = LyricsCredit(provider = formatProviderLabel(root))
        return Lyrics(lines = cleaned, synced = true, credit = credit)
    }

    private fun formatProviderLabel(root: JSONObject): String {
        val metadataSource = root.optJSONObject("metadata")?.optString("source")?.takeIf { it.isNotBlank() }
        val processing = root.optJSONObject("processingTime")
        val winnerSource = processing?.optString("winnerSource")?.takeIf { it.isNotBlank() }
        val selectedSource = processing?.optJSONObject("selectedSongMetadata")?.optString("source")?.takeIf { it.isNotBlank() }
        val rawSource = (metadataSource ?: winnerSource ?: selectedSource ?: "").trim().lowercase()
        return when {
            rawSource.contains("apple") -> "Apple Music (LyricsPlus)"
            rawSource.contains("musixmatch") -> "Musixmatch (LyricsPlus)"
            rawSource.contains("spotify") -> "Spotify (LyricsPlus)"
            rawSource.contains("qq") -> "QQ Music (LyricsPlus)"
            rawSource.contains("lyricsplus") -> "LyricsPlus (Community)"
            else -> "LyricsPlus"
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}

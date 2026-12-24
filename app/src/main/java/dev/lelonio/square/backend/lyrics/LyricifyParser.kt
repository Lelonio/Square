package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.LyricLine
import dev.lelonio.square.data.LyricWord
import dev.lelonio.square.data.Lyrics
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject

/**
 * Multi-format lyrics parser ported from Lyricofy supporting:
 * 1. JSON word-sync arrays/objects (Lyrica & karaoke JSON formats)
 * 2. NetEase YRC syllable-by-syllable format `[startMs,durMs](sylStart,sylDur,0)text`
 * 3. Enhanced LRC (ELRC) inline `<mm:ss.xx>word` timestamps
 * 4. Standard line-by-line LRC `[mm:ss.xx]` with proportional word timing estimation
 * 5. Plain unsynced lyrics fallback
 *
 * Automatically filters intro credits/metadata and separates parenthesized background vocals
 * into attached `backgroundLines` while preserving any line translations.
 */
object LyricifyParser {

    private val STANDARD_TIMESTAMP_PATTERN = Pattern.compile("\\[(\\d{1,3}):(\\d{2})[.:](\\d{2,3})\\]")
    private val YRC_LINE_HEADER_PATTERN = Pattern.compile("^\\[(\\d+),(\\d+)\\]")
    private val YRC_SYLLABLE_PATTERN = Pattern.compile("\\((\\d+),(\\d+)(?:,\\d+)?\\)([^()]*)")
    private val ELRC_INLINE_TAG_PATTERN = Pattern.compile("<(\\d{1,3}):(\\d{2})[.:](\\d{2,3})>([^<]*)")

    private val CREDIT_KEYWORDS = listOf(
        "作词", "作曲", "编曲", "制作人", "混音", "母带", "吉他", "贝斯", "鼓", "键盘",
        "录音", "发行", "企划", "监制", "出品", "和声", "音频编辑", "音频工程", "弦乐", "文案",
        "op:", "sp:", "op：", "sp：", "词：", "曲：", "词:", "曲:", "制作:", "制作：", "演唱：", "演唱:",
        "written by", "lyrics by", "composed by", "produced by", "mixed by", "mastered by",
        "vocals by", "arranged by", "music by", "words by", "credits:", "album:", "artist:",
        "title:", "recorded by", "engineer:", "songwriter:", "performed by", "co-produced by",
        "guitar:", "bass:", "drums:", "keyboard:", "piano:", "mastering:", "mixing:", "producer:",
        "executive producer", "published by", "record label",
    )

    private val MULTI_PAREN_REGEX = Regex("^[\"']?\\s*([(\\[（【《{].*?[)\\]）】}》]\\s*)+[\"']?[!?.~…,:;\"']*$")
    private val PAREN_EXTRACT_REGEX = Regex("([(\\[（【{《][^)\\]）】}》]+[)\\]）】}》])")
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private const val OPEN_BRACKETS = "([（【{《"
    private const val CLOSE_BRACKETS = ")]）】}》"
    private val OPEN_BRACKET_SPACE_REGEX = Regex("([(\\[（【{《])\\s+")
    private val SPACE_CLOSE_BRACKET_REGEX = Regex("\\s+([)\\]）】}》])")
    internal val OPEN_BRACKET_ONLY_REGEX = Regex("^[(\\[（【{《]+$")
    internal val CLOSE_BRACKET_ONLY_REGEX = Regex("^[)\\]）】}》]+[,!?.~…:;\"'”’]*$")
    private val MULTI_SPACES_ONLY_REGEX = Regex(" {2,}")

    /**
     * Removes stray spaces immediately inside opening/closing brackets (e.g. `( ooh )` -> `(ooh)`).
     */
    fun normalizeParenText(text: String): String {
        if (text.isEmpty()) return text
        return text
            .replace(OPEN_BRACKET_SPACE_REGEX, "$1")
            .replace(SPACE_CLOSE_BRACKET_REGEX, "$1")
            .replace(MULTI_SPACES_ONLY_REGEX, " ")
    }

    /**
     * Normalizes spacing around parentheses/brackets across timed word/syllable tokens:
     *  - Strips stray spaces right after `(` or right before `)`
     *  - Merges detached opening-bracket tokens onto the start of the following word
     *  - Merges detached closing-bracket tokens onto the end of the preceding word
     *  - Moves leading word spaces onto the previous token's trailing space so words never
     *    render extra padding inside scaled karaoke boxes.
     */
    fun normalizeWordSpacing(words: List<LyricWord>): List<LyricWord> {
        if (words.isEmpty()) return words

        val result = ArrayList<LyricWord>(words.size)
        var pendingOpenText = ""
        var pendingOpenStartMs = Long.MAX_VALUE

        for (raw in words) {
            val cleaned = normalizeParenText(raw.text)
            val trimmed = cleaned.trim()

            if (trimmed.isEmpty()) {
                if (result.isNotEmpty() && pendingOpenText.isEmpty()) {
                    val prev = result.last()
                    val lastChar = prev.text.lastOrNull()
                    if (lastChar != null && !lastChar.isWhitespace() && lastChar !in OPEN_BRACKETS) {
                        result[result.lastIndex] = prev.copy(text = prev.text + " ")
                    }
                }
                continue
            }

            if (OPEN_BRACKET_ONLY_REGEX.matches(trimmed)) {
                if (cleaned.first().isWhitespace() && result.isNotEmpty() && pendingOpenText.isEmpty()) {
                    val prev = result.last()
                    if (!prev.text.endsWith(" ") && prev.text.lastOrNull()?.let { it !in OPEN_BRACKETS } != false) {
                        result[result.lastIndex] = prev.copy(text = prev.text + " ")
                    }
                }
                pendingOpenText += trimmed
                pendingOpenStartMs = minOf(pendingOpenStartMs, raw.startMs)
                continue
            }

            if (CLOSE_BRACKET_ONLY_REGEX.matches(trimmed) && result.isNotEmpty()) {
                val prev = result.last()
                val trailingSpace = if (cleaned.last().isWhitespace()) " " else ""
                result[result.lastIndex] = prev.copy(
                    text = prev.text.trimEnd() + trimmed + trailingSpace,
                    endMs = maxOf(prev.endMs, raw.endMs),
                )
                continue
            }

            var wText = cleaned
            var wStart = raw.startMs

            if (pendingOpenText.isNotEmpty()) {
                wText = pendingOpenText + wText.trimStart()
                wStart = minOf(pendingOpenStartMs, wStart)
                pendingOpenText = ""
                pendingOpenStartMs = Long.MAX_VALUE
            }

            if (result.isEmpty()) {
                wText = wText.trimStart()
            } else {
                val prev = result.last()
                val startsWithClose = wText.trimStart().firstOrNull()?.let { it in CLOSE_BRACKETS } == true
                val prevEndsWithOpen = prev.text.lastOrNull()?.let { it in OPEN_BRACKETS } == true

                when {
                    startsWithClose -> {
                        if (prev.text.endsWith(" ")) {
                            result[result.lastIndex] = prev.copy(text = prev.text.trimEnd())
                        }
                        wText = wText.trimStart()
                    }
                    prevEndsWithOpen -> {
                        wText = wText.trimStart()
                    }
                    wText.firstOrNull()?.isWhitespace() == true -> {
                        if (!prev.text.endsWith(" ")) {
                            result[result.lastIndex] = prev.copy(text = prev.text + " ")
                        }
                        wText = wText.trimStart()
                    }
                }
            }

            if (wText.isNotEmpty()) {
                result.add(raw.copy(startMs = wStart, text = wText))
            }
        }

        if (pendingOpenText.isNotEmpty()) {
            val fallbackStart = if (pendingOpenStartMs == Long.MAX_VALUE) 0L else pendingOpenStartMs
            result.add(LyricWord(startMs = fallbackStart, endMs = fallbackStart + 200L, text = pendingOpenText))
        }

        if (result.isNotEmpty()) {
            val last = result.last()
            val trimmedEnd = last.text.trimEnd()
            if (trimmedEnd.lastOrNull()?.let { it in CLOSE_BRACKETS } == true && last.text.length > trimmedEnd.length) {
                result[result.lastIndex] = last.copy(text = trimmedEnd)
            }
        }

        return result
    }

    fun isCreditOrMetadataText(text: String): Boolean {
        val clean = text.trim().lowercase()
        if (clean.isEmpty()) return true

        if (clean.startsWith("[ti:") || clean.startsWith("[ar:") || clean.startsWith("[al:") ||
            clean.startsWith("[by:") || clean.startsWith("[offset:") || clean.startsWith("[length:")
        ) {
            return true
        }

        for (keyword in CREDIT_KEYWORDS) {
            if (clean.startsWith(keyword) || clean.contains(":$keyword") || clean.contains("：$keyword")) {
                return true
            }
        }

        if ((clean.contains("作词") || clean.contains("作曲") || clean.contains("编曲") ||
                clean.contains("written by") || clean.contains("produced by") || clean.contains("lyrics by")) &&
            (clean.contains(":") || clean.contains("：") || clean.contains("-") || clean.contains("/"))
        ) {
            return true
        }

        return false
    }

    fun isParenthesisBackgroundText(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty() || isCreditOrMetadataText(clean)) return false

        var endIdx = clean.length - 1
        while (endIdx >= 0 && clean[endIdx] in "!?.~…,:;\"'”’ ") {
            endIdx--
        }
        if (endIdx < 0) return false
        val strippedEnd = clean.substring(0, endIdx + 1)

        var startIdx = 0
        while (startIdx < strippedEnd.length && strippedEnd[startIdx] in "\" '“‘") {
            startIdx++
        }
        val stripped = strippedEnd.substring(startIdx)
        if (stripped.length < 2) return false

        val first = stripped.first()
        val last = stripped.last()

        if ((first == '(' && last == ')') ||
            (first == '（' && last == '）') ||
            (first == '[' && last == ']' && !stripped.startsWith("[ti:") && !stripped.startsWith("[ar:") && !stripped.startsWith("[al:") && !stripped.startsWith("[by:")) ||
            (first == '【' && last == '】') ||
            (first == '《' && last == '》') ||
            (first == '{' && last == '}')
        ) {
            return true
        }

        return MULTI_PAREN_REGEX.matches(clean)
    }

    fun extractBackgroundVocalsFromLine(line: LyricLine): LyricLine {
        val text = line.text.trim()
        if (text.isEmpty() || isCreditOrMetadataText(text)) {
            return line
        }

        if (line.isBackground || isParenthesisBackgroundText(text)) {
            return line.copy(isBackground = true)
        }

        val hasOpeningBrace = text.any { it in "([（【{《" }
        if (!hasOpeningBrace) {
            return line
        }

        if (line.words.isNotEmpty()) {
            val leadWords = mutableListOf<LyricWord>()
            val bgWords = mutableListOf<LyricWord>()
            var inParen = false

            for (word in line.words) {
                val wText = word.text
                val containsOpen = wText.any { it in "([（【{《" }
                val containsClose = wText.any { it in ")]）】}》" }

                if (containsOpen) inParen = true
                if (inParen) bgWords.add(word) else leadWords.add(word)
                if (containsClose) inParen = false
            }

            if (bgWords.isNotEmpty() && leadWords.isNotEmpty()) {
                val normalizedLead = normalizeWordSpacing(leadWords)
                val normalizedBg = normalizeWordSpacing(bgWords)
                val leadText = normalizeParenText(joinWordsText(normalizedLead)).trim()
                val bgText = normalizeParenText(joinWordsText(normalizedBg)).trim()

                val leadStartMs = normalizedLead.first().startMs
                val leadEndMs = normalizedLead.last().endMs
                val bgStartMs = normalizedBg.first().startMs
                val bgEndMs = normalizedBg.last().endMs

                val bgLine = LyricLine(
                    startTimeMs = bgStartMs,
                    endTimeMs = if (bgEndMs > bgStartMs) bgEndMs else bgStartMs + 1000L,
                    words = normalizedBg,
                    text = if (bgText.isNotEmpty()) bgText else "♪",
                    isSyllablePrecise = line.isSyllablePrecise,
                    isEstimatedWords = line.isEstimatedWords,
                    isBackground = true,
                    isOppositeAligned = line.isOppositeAligned,
                )

                return line.copy(
                    startTimeMs = leadStartMs,
                    endTimeMs = if (leadEndMs > leadStartMs) leadEndMs else leadStartMs + 1000L,
                    words = normalizedLead,
                    text = if (leadText.isNotEmpty()) leadText else "♪",
                    backgroundLines = line.backgroundLines + bgLine,
                )
            } else if (bgWords.isNotEmpty()) {
                val normalizedBg = normalizeWordSpacing(bgWords)
                val bgText = normalizeParenText(joinWordsText(normalizedBg)).trim()
                return line.copy(
                    words = normalizedBg,
                    text = if (bgText.isNotEmpty()) bgText else normalizeParenText(line.text),
                    isBackground = true,
                )
            }
        } else {
            val matches = PAREN_EXTRACT_REGEX.findAll(text).map { it.value }.toList()
            if (matches.isNotEmpty()) {
                val leadText = PAREN_EXTRACT_REGEX.replace(text, "").replace(MULTI_SPACE_REGEX, " ").trim()
                if (leadText.isNotEmpty()) {
                    val bgText = matches.joinToString(" ")
                    val bgLine = LyricLine(
                        startTimeMs = line.startTimeMs,
                        endTimeMs = line.endTimeMs,
                        text = bgText,
                        isBackground = true,
                        isOppositeAligned = line.isOppositeAligned,
                    )
                    return line.copy(
                        text = leadText,
                        backgroundLines = line.backgroundLines + bgLine,
                    )
                } else {
                    return line.copy(isBackground = true)
                }
            }
        }

        return line
    }

    private fun joinWordsText(words: List<LyricWord>): String {
        val preservesSpacing = words.any { it.text.endsWith(" ") || it.text.startsWith(" ") }
        return if (preservesSpacing) {
            words.joinToString("") { it.text }
        } else {
            words.joinToString(" ") { it.text }
        }
    }

    /**
     * Strips leading credit/metadata lines before the first sung lyric line
     * and extracts inline parenthesized background vocals (preserving translations).
     */
    fun filterIntroCredits(lines: List<LyricLine>): List<LyricLine> {
        if (lines.isEmpty()) return emptyList()

        var firstRealIndex = 0
        while (firstRealIndex < lines.size) {
            if (!isCreditOrMetadataText(lines[firstRealIndex].text)) break
            firstRealIndex++
        }

        val filtered = if (firstRealIndex > 0) lines.subList(firstRealIndex, lines.size) else lines
        return filtered.map { line ->
            val normalizedWords = normalizeWordSpacing(line.words)
            val normalizedText = normalizeParenText(line.text)
            val normalizedBg = line.backgroundLines.map { bg ->
                bg.copy(
                    words = normalizeWordSpacing(bg.words),
                    text = normalizeParenText(bg.text),
                )
            }
            extractBackgroundVocalsFromLine(
                line.copy(
                    words = normalizedWords,
                    text = normalizedText,
                    backgroundLines = normalizedBg,
                ),
            )
        }
    }

    /**
     * Universal auto-detecting parser: YRC -> Enhanced LRC -> Standard LRC.
     */
    fun parseAuto(rawContent: String?): List<LyricLine> {
        if (rawContent.isNullOrBlank()) return emptyList()

        val yrc = parseYrc(rawContent)
        if (yrc.isNotEmpty()) return yrc

        val elrc = parseEnhancedLrc(rawContent)
        if (elrc.isNotEmpty()) return elrc

        return parseStandardLrc(rawContent)
    }

    fun parseAutoToLyrics(rawContent: String?): Lyrics? {
        val lines = sooner(parseAuto(rawContent), offsetIn(rawContent))
        return lines.takeIf { it.isNotEmpty() }?.let { Lyrics(lines = it, synced = true) }
    }

    private val OFFSET = Regex("\\[offset:\\s*([+-]?\\d+)\\s*]", RegexOption.IGNORE_CASE)

    /** What a file says all its times are off by, in milliseconds: `[offset:+250]`. */
    fun offsetIn(raw: String?): Long = raw?.let { OFFSET.find(it) }?.groupValues?.get(1)?.toLongOrNull() ?: 0L

    /** [lines] with every time in them [ms] sooner, which is what a positive offset means. */
    fun sooner(lines: List<LyricLine>, ms: Long): List<LyricLine> {
        if (ms == 0L) return lines
        fun moved(time: Long) = (time - ms).coerceAtLeast(0)
        return lines.map { line ->
            line.copy(
                startTimeMs = line.startTimeMs?.let(::moved),
                endTimeMs = line.endTimeMs?.let(::moved),
                words = line.words.map { it.copy(startMs = moved(it.startMs), endMs = moved(it.endMs)) },
                backgroundLines = sooner(line.backgroundLines, ms),
            )
        }
    }

    fun parseWordSyncJson(jsonString: String?): List<LyricLine> {
        if (jsonString.isNullOrBlank()) return emptyList()

        return runCatching {
            val trimmed = jsonString.trim()
            val lines = when {
                trimmed.startsWith("[") -> {
                    val rootArray = JSONArray(trimmed)
                    if (rootArray.length() == 0) return emptyList()

                    val firstObj = rootArray.optJSONObject(0)
                    if (firstObj != null && firstObj.has("words")) {
                        val result = mutableListOf<LyricLine>()
                        for (i in 0 until rootArray.length()) {
                            val lineObj = rootArray.optJSONObject(i) ?: continue
                            val lineStart = lineObj.optLong("startMs", lineObj.optLong("startTimeMs", 0L))
                            val lineEnd = lineObj.optLong("endMs", lineObj.optLong("endTimeMs", lineStart + 3000L))
                            val wordsArray = lineObj.optJSONArray("words") ?: JSONArray()

                            val words = mutableListOf<LyricWord>()
                            val textBuilder = StringBuilder()
                            for (j in 0 until wordsArray.length()) {
                                val wObj = wordsArray.optJSONObject(j) ?: continue
                                val text = wObj.optString("text", wObj.optString("word", ""))
                                val wStart = wObj.optLong("startMs", wObj.optLong("startTimeMs", lineStart))
                                val wEnd = wObj.optLong("endMs", wObj.optLong("endTimeMs", wStart + 300L))
                                if (text.isNotEmpty()) {
                                    textBuilder.append(text)
                                    words.add(LyricWord(startMs = wStart, endMs = wEnd, text = text))
                                }
                            }

                            val fullLineText = if (textBuilder.isNotEmpty()) textBuilder.toString().trim() else lineObj.optString("text", "♪")
                            result.add(
                                LyricLine(
                                    startTimeMs = lineStart,
                                    endTimeMs = lineEnd,
                                    words = words,
                                    text = fullLineText,
                                    isEstimatedWords = false,
                                    isSyllablePrecise = false,
                                    isBackground = isParenthesisBackgroundText(fullLineText),
                                ),
                            )
                        }
                        result
                    } else {
                        val allWords = mutableListOf<LyricWord>()
                        for (i in 0 until rootArray.length()) {
                            val wObj = rootArray.optJSONObject(i) ?: continue
                            val text = wObj.optString("word", wObj.optString("text", ""))
                            val startMs = wObj.optLong("startTimeMs", wObj.optLong("startMs", 0L))
                            val endMs = wObj.optLong("endTimeMs", wObj.optLong("endMs", startMs + 300L))
                            if (text.isNotEmpty()) {
                                allWords.add(LyricWord(startMs = startMs, endMs = endMs, text = text))
                            }
                        }
                        groupWordsIntoLines(allWords)
                    }
                }
                trimmed.startsWith("{") -> {
                    val rootObj = JSONObject(trimmed)
                    when {
                        rootObj.has("lyrics") -> parseWordSyncJson(rootObj.optString("lyrics"))
                        rootObj.has("lines") -> parseWordSyncJson(rootObj.optJSONArray("lines")?.toString())
                        else -> emptyList()
                    }
                }
                else -> emptyList()
            }

            filterIntroCredits(lines)
        }.getOrDefault(emptyList())
    }

    fun groupWordsIntoLines(words: List<LyricWord>): List<LyricLine> {
        if (words.isEmpty()) return emptyList()

        val lines = mutableListOf<LyricLine>()
        var currentLineWords = mutableListOf<LyricWord>()

        for (i in words.indices) {
            val word = words[i]
            currentLineWords.add(word)

            val isLast = i == words.size - 1
            val hasPause = !isLast && (words[i + 1].startMs - word.endMs >= 1100L)
            val hasNewline = word.text.contains("\n")

            if (isLast || hasPause || hasNewline || currentLineWords.size >= 12) {
                val firstStart = currentLineWords.first().startMs
                val lastEnd = currentLineWords.last().endMs
                val lineText = currentLineWords.joinToString("") { it.text }.trim()
                val fullLineText = if (lineText.isNotEmpty()) lineText else "♪"

                lines.add(
                    LyricLine(
                        startTimeMs = firstStart,
                        endTimeMs = lastEnd + 400L,
                        words = currentLineWords.toList(),
                        text = fullLineText,
                        isEstimatedWords = false,
                        isSyllablePrecise = false,
                        isBackground = isParenthesisBackgroundText(fullLineText),
                    ),
                )
                currentLineWords = mutableListOf()
            }
        }

        return filterIntroCredits(lines)
    }

    /**
     * Tokenizes a line into display words/syllables, preserving trailing spaces
     * and splitting CJK characters individually.
     */
    fun tokenizeLine(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val tokens = mutableListOf<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val isCjk = c.code in 0x4E00..0x9FFF || c.code in 0x3040..0x30FF || c.code in 0xAC00..0xD7AF
            if (isCjk) {
                if (sb.isNotEmpty()) {
                    tokens.add(sb.toString())
                    sb.clear()
                }
                var j = i + 1
                while (j < text.length && text[j].isWhitespace()) j++
                tokens.add(text.substring(i, j))
                i = j
            } else if (c.isWhitespace()) {
                sb.append(c)
                tokens.add(sb.toString())
                sb.clear()
                i++
            } else {
                sb.append(c)
                if (i + 1 == text.length || text[i + 1].isWhitespace() ||
                    (text[i + 1].code in 0x4E00..0x9FFF || text[i + 1].code in 0x3040..0x30FF || text[i + 1].code in 0xAC00..0xD7AF)
                ) {
                    var j = i + 1
                    while (j < text.length && text[j].isWhitespace()) j++
                    sb.append(text.substring(i + 1, j))
                    tokens.add(sb.toString())
                    sb.clear()
                    i = j
                } else {
                    i++
                }
            }
        }
        if (sb.isNotEmpty()) {
            tokens.add(sb.toString())
        }
        return tokens.filter { it.isNotEmpty() }
    }

    /**
     * Generates timer-estimated word timings for a line-synced lyric so word/syllable
     * visual sweep stays fluid even on line-only providers.
     */
    fun estimateWordTimings(text: String, lineStartMs: Long, lineEndMs: Long): List<LyricWord> {
        val clean = text.trim()
        if (clean.isEmpty() || clean == "♪" || isCreditOrMetadataText(clean)) return emptyList()

        val tokens = tokenizeLine(text)
        if (tokens.isEmpty()) return emptyList()

        val totalDurationMs = (lineEndMs - lineStartMs).coerceAtLeast(800L)
        val activeSingingMs = (totalDurationMs * 0.90f).toLong()

        val weights = tokens.map { it.trim().length.coerceAtLeast(1) }
        val totalWeight = weights.sum().coerceAtLeast(1)

        var currentOffset = 0L
        val result = ArrayList<LyricWord>(tokens.size)

        for (index in tokens.indices) {
            val token = tokens[index]
            val weight = weights[index]
            val isLast = index == tokens.size - 1

            val tokenDuration = if (isLast) {
                (activeSingingMs - currentOffset).coerceAtLeast(120L)
            } else {
                ((weight.toDouble() / totalWeight.toDouble()) * activeSingingMs).toLong().coerceAtLeast(120L)
            }

            val wordStart = lineStartMs + currentOffset
            val wordEnd = if (isLast) lineEndMs else (wordStart + tokenDuration).coerceAtMost(lineEndMs)
            currentOffset += tokenDuration

            result.add(LyricWord(startMs = wordStart, endMs = wordEnd, text = token))
        }

        return normalizeWordSpacing(result)
    }

    /**
     * Parses NetEase YRC syllable-by-syllable format.
     * Example: `[1500,4000](1500,400,0)Ne(1900,300,0)on (2200,800,0)lights (3000,1000,0)glow`
     */
    fun parseYrc(content: String): List<LyricLine> {
        val result = mutableListOf<LyricLine>()

        for (rawLine in content.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            val headerMatcher = YRC_LINE_HEADER_PATTERN.matcher(trimmed)
            if (headerMatcher.find()) {
                val lineStartMs = headerMatcher.group(1)?.toLongOrNull() ?: continue
                val lineDurationMs = headerMatcher.group(2)?.toLongOrNull() ?: 3000L
                val lineEndMs = lineStartMs + lineDurationMs
                val contentPart = trimmed.substring(headerMatcher.end())

                val syllables = mutableListOf<LyricWord>()
                val fullTextBuilder = StringBuilder()

                val syllableMatcher = YRC_SYLLABLE_PATTERN.matcher(contentPart)
                while (syllableMatcher.find()) {
                    val sylStartMs = syllableMatcher.group(1)?.toLongOrNull() ?: lineStartMs
                    val sylDurationMs = syllableMatcher.group(2)?.toLongOrNull() ?: 200L
                    val sylText = syllableMatcher.group(3) ?: ""

                    if (sylText.isNotEmpty()) {
                        fullTextBuilder.append(sylText)
                        syllables.add(
                            LyricWord(
                                startMs = sylStartMs,
                                endMs = sylStartMs + sylDurationMs,
                                text = sylText,
                            ),
                        )
                    }
                }

                val fullText = fullTextBuilder.toString().trim()
                if (fullText.isNotEmpty()) {
                    result.add(
                        LyricLine(
                            startTimeMs = lineStartMs,
                            endTimeMs = lineEndMs,
                            text = fullText,
                            words = syllables,
                            isEstimatedWords = false,
                            isSyllablePrecise = true,
                            isBackground = isParenthesisBackgroundText(fullText),
                        ),
                    )
                }
            }
        }

        return filterIntroCredits(result)
    }

    /**
     * Parses Enhanced LRC (ELRC) with inline `<mm:ss.xx>` word/syllable timestamps.
     */
    fun parseEnhancedLrc(content: String): List<LyricLine> {
        if (!content.contains("<")) return emptyList()

        val result = mutableListOf<LyricLine>()

        for (rawLine in content.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            val headerMatcher = STANDARD_TIMESTAMP_PATTERN.matcher(trimmed)
            if (headerMatcher.find()) {
                val lineStartMs = parseTimestampToMs(headerMatcher.group(1), headerMatcher.group(2), headerMatcher.group(3))
                val contentPart = trimmed.substring(headerMatcher.end()).trim()

                val elrcMatcher = ELRC_INLINE_TAG_PATTERN.matcher(contentPart)
                val rawTags = mutableListOf<Pair<Long, String>>()
                while (elrcMatcher.find()) {
                    val sylStartMs = parseTimestampToMs(elrcMatcher.group(1), elrcMatcher.group(2), elrcMatcher.group(3))
                    val sylText = elrcMatcher.group(4) ?: ""
                    if (sylText.isNotEmpty()) {
                        rawTags.add(sylStartMs to sylText)
                    }
                }

                if (rawTags.isNotEmpty()) {
                    val syllables = mutableListOf<LyricWord>()
                    val fullTextBuilder = StringBuilder()

                    for (i in rawTags.indices) {
                        val curr = rawTags[i]
                        val nextStart = if (i + 1 < rawTags.size) rawTags[i + 1].first else curr.first + 600L
                        val endMs = if (nextStart > curr.first) nextStart else curr.first + 400L

                        fullTextBuilder.append(curr.second)
                        syllables.add(LyricWord(startMs = curr.first, endMs = endMs, text = curr.second))
                    }

                    val fullText = fullTextBuilder.toString().trim()
                    val lineEndMs = if (syllables.isNotEmpty()) syllables.last().endMs + 500L else lineStartMs + 3000L
                    val displayText = if (fullText.isNotEmpty()) fullText else "♪"

                    result.add(
                        LyricLine(
                            startTimeMs = lineStartMs,
                            endTimeMs = lineEndMs,
                            text = displayText,
                            words = syllables,
                            isEstimatedWords = false,
                            isSyllablePrecise = false,
                            isBackground = isParenthesisBackgroundText(displayText),
                        ),
                    )
                }
            }
        }

        return filterIntroCredits(result)
    }

    /**
     * Parses standard line-by-line LRC `[mm:ss.xx]` with estimated word timings.
     */
    fun parseStandardLrc(lrcContent: String?): List<LyricLine> {
        if (lrcContent.isNullOrBlank()) return emptyList()

        val rawEntries = mutableListOf<Pair<Long, String>>()

        for (line in lrcContent.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            if (trimmed.startsWith("[ar:") || trimmed.startsWith("[ti:") ||
                trimmed.startsWith("[al:") || trimmed.startsWith("[by:") ||
                trimmed.startsWith("[offset:") || trimmed.startsWith("[length:")
            ) {
                continue
            }

            val matcher = STANDARD_TIMESTAMP_PATTERN.matcher(trimmed)
            val timestamps = mutableListOf<Long>()
            var lastMatchEnd = 0

            while (matcher.find()) {
                val totalMs = parseTimestampToMs(matcher.group(1), matcher.group(2), matcher.group(3))
                timestamps.add(totalMs)
                lastMatchEnd = matcher.end()
            }

            if (timestamps.isNotEmpty()) {
                val lyricText = trimmed.substring(lastMatchEnd).trim()
                for (timeMs in timestamps) {
                    rawEntries.add(timeMs to lyricText)
                }
            }
        }

        if (rawEntries.isEmpty()) return emptyList()

        rawEntries.sortBy { it.first }

        val result = ArrayList<LyricLine>(rawEntries.size)
        for (i in rawEntries.indices) {
            val current = rawEntries[i]
            val nextStartTime = if (i + 1 < rawEntries.size) rawEntries[i + 1].first else current.first + 4000L
            val endTime = if (nextStartTime > current.first) nextStartTime else current.first + 3000L
            val textStr = if (current.second.isNotEmpty()) current.second else "♪"
            val estimatedWords = estimateWordTimings(textStr, current.first, endTime)

            result.add(
                LyricLine(
                    startTimeMs = current.first,
                    endTimeMs = endTime,
                    text = textStr,
                    words = estimatedWords,
                    isEstimatedWords = estimatedWords.isNotEmpty(),
                    isSyllablePrecise = false,
                    isBackground = isParenthesisBackgroundText(textStr),
                ),
            )
        }

        return filterIntroCredits(result)
    }

    fun parsePlainLyrics(plainLyrics: String?): Lyrics? {
        if (plainLyrics.isNullOrBlank()) return null
        val rawLines = plainLyrics.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (rawLines.isEmpty()) return null
        val lines = rawLines.map { text ->
            LyricLine(
                startTimeMs = null,
                text = text,
                isBackground = isParenthesisBackgroundText(text),
            )
        }
        val filtered = filterIntroCredits(lines)
        return filtered.takeIf { it.isNotEmpty() }?.let { Lyrics(lines = it, synced = false) }
    }

    private fun parseTimestampToMs(minStr: String?, secStr: String?, fractionStr: String?): Long {
        val minutes = minStr?.toLongOrNull() ?: 0L
        val seconds = secStr?.toLongOrNull() ?: 0L
        val frac = fractionStr ?: "0"
        val millis = if (frac.length == 2) {
            (frac.toLongOrNull() ?: 0L) * 10L
        } else {
            frac.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        }
        return (minutes * 60_000L) + (seconds * 1000L) + millis
    }
}

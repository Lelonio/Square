package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.LyricLine
import dev.lelonio.square.data.LyricWord
import dev.lelonio.square.data.Lyrics
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/**
 * Timed Text Markup Language (TTML) parser for Apple Music / BetterLyrics / lrc.red / AMLL.
 *
 * Upgraded with Lyricofy's full TTML capabilities:
 *  - Exact intra-word vs word-boundary spacing between syllable `<span>` elements
 *  - Attached `<span ttm:role="x-bg">` background vocal lines (syllable & line timed)
 *  - Duet / call-and-response alignment via `<ttm:agent>` and `ttm:agent` attributes
 *  - Intro credit filtering and parenthesized background vocal extraction
 *  - Listener-locale `<translation xml:lang="...">` `<text for="itunes:key">` preservation
 *
 * Uses `DocumentBuilderFactory` (with XXE disabled) so it works identically on Android
 * and pure JVM unit tests.
 */
object Ttml {

    /**
     * @return null when [raw] is not a TTML document, carries no lines, or has untimed lines.
     */
    fun parse(raw: String): Lyrics? {
        if (raw.isBlank() || !raw.contains("<")) return null

        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching {
                    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                    setFeature("http://xml.org/sax/features/external-general-entities", false)
                    setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                }
            }

            val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(raw)))
            val root = doc.documentElement ?: return@runCatching null

            val timingAttr = root.getAttributeNS(ITUNES_NS, "timing")
                .ifBlank { root.getAttribute("itunes:timing") }
            val isWordTiming = timingAttr.equals("Word", ignoreCase = true) ||
                timingAttr.equals("Syllable", ignoreCase = true)

            // Parse vocal agents (<ttm:agent type="person|group" xml:id="v1">)
            val agentTypes = mutableMapOf<String, String>()
            val agentNodes = doc.getElementsByTagNameNS("*", "agent")
            for (i in 0 until agentNodes.length) {
                val el = agentNodes.item(i) as? Element ?: continue
                val id = el.getAttributeNS(XML_NS, "id")
                    .ifBlank { el.getAttribute("xml:id") }
                    .ifBlank { el.getAttribute("id") }
                val type = el.getAttribute("type")
                if (id.isNotBlank()) agentTypes[id] = type
            }

            // Parse embedded <translation xml:lang="..."> blocks matching listener locale
            val translations = readTranslations(doc)
            val chosenTranslations = chosen(translations)

            // Only read <p> elements inside <body>
            val bodyNodes = doc.getElementsByTagNameNS("*", "body")
            val bodyElement = (if (bodyNodes.length > 0) bodyNodes.item(0) as? Element else null) ?: root
            val pNodes = bodyElement.getElementsByTagNameNS("*", "p")
            if (pNodes.length == 0) return@runCatching null

            val result = mutableListOf<LyricLine>()

            for (i in 0 until pNodes.length) {
                val pEl = pNodes.item(i) as? Element ?: continue

                val key = pEl.getAttributeNS(ITUNES_NS, "key")
                    .ifBlank { pEl.getAttribute("itunes:key") }
                    .ifBlank { pEl.getAttribute("key") }
                    .ifBlank { null }
                val translation = key?.let(chosenTranslations::get)

                val agentId = pEl.getAttributeNS(TTM_NS, "agent")
                    .ifBlank { pEl.getAttribute("ttm:agent") }
                    .ifBlank { null }
                val isOpposite = agentId != null &&
                    !agentId.equals("v1", ignoreCase = true) &&
                    !agentId.equals("v1000", ignoreCase = true) &&
                    !agentTypes[agentId].equals("group", ignoreCase = true)

                val leadWords = extractSyllables(pEl)

                val rawPBegin = time(pEl.getAttribute("begin"))
                val pBegin = rawPBegin ?: leadWords.firstOrNull()?.startMs
                // Every sung line must be placed; an untimed TTML document is a miss.
                if (pBegin == null) {
                    val hasAnyText = pEl.textContent?.isNotBlank() == true
                    if (hasAnyText) return@runCatching null else continue
                }
                val pEnd = time(pEl.getAttribute("end"))
                    ?: leadWords.maxOfOrNull { it.endMs }
                    ?: (pBegin + DEFAULT_LINE_MS)

                // Extract attached <span ttm:role="x-bg"> background vocals
                val bgLines = mutableListOf<LyricLine>()
                val children = pEl.childNodes
                for (cIdx in 0 until children.length) {
                    val child = children.item(cIdx)
                    if (child.nodeType != Node.ELEMENT_NODE) continue
                    val el = child as Element
                    val localName = el.localName ?: el.tagName.substringAfter(':')
                    if (!localName.equals("span", ignoreCase = true)) continue
                    if (!getTtmRole(el).equals("x-bg", ignoreCase = true)) continue

                    val bgWords = extractSyllables(el)
                    if (bgWords.isNotEmpty()) {
                        val bgText = bgWords.joinToString("") { it.text }.replace(WHITESPACE, " ").trim()
                        if (bgText.isNotEmpty()) {
                            val bgStart = bgWords.first().startMs
                            val bgEnd = bgWords.maxOf { it.endMs }.coerceAtLeast(bgStart + WORD_MS)
                            bgLines.add(
                                LyricLine(
                                    startTimeMs = bgStart,
                                    endTimeMs = bgEnd,
                                    words = bgWords,
                                    text = bgText,
                                    isSyllablePrecise = true,
                                    isEstimatedWords = false,
                                    isBackground = true,
                                    isOppositeAligned = isOpposite,
                                ),
                            )
                        }
                    } else {
                        val bgText = el.textContent?.replace(WHITESPACE, " ")?.trim().orEmpty()
                        if (bgText.isNotEmpty()) {
                            val bgStart = time(el.getAttribute("begin")) ?: pBegin
                            val bgEnd = time(el.getAttribute("end")) ?: pEnd
                            val safeBgEnd = if (bgEnd > bgStart) bgEnd else bgStart + 1000L
                            val estBgWords = LyricifyParser.estimateWordTimings(bgText, bgStart, safeBgEnd)
                            bgLines.add(
                                LyricLine(
                                    startTimeMs = bgStart,
                                    endTimeMs = safeBgEnd,
                                    words = estBgWords,
                                    text = bgText,
                                    isSyllablePrecise = false,
                                    isEstimatedWords = estBgWords.isNotEmpty(),
                                    isBackground = true,
                                    isOppositeAligned = isOpposite,
                                ),
                            )
                        }
                    }
                }

                if (leadWords.isNotEmpty()) {
                    val leadText = leadWords.joinToString("") { it.text }.replace(WHITESPACE, " ").trim()
                    val leadStartMs = leadWords.first().startMs
                    val leadEndMs = if (bgLines.isEmpty()) {
                        maxOf(pEnd, leadWords.maxOf { it.endMs })
                    } else {
                        leadWords.maxOf { it.endMs }
                    }.coerceAtLeast(leadStartMs + WORD_MS)

                    result.add(
                        LyricLine(
                            startTimeMs = leadStartMs,
                            endTimeMs = leadEndMs,
                            words = leadWords,
                            text = leadText.ifEmpty { "♪" },
                            translation = translation,
                            isSyllablePrecise = isWordTiming || leadWords.isNotEmpty(),
                            isEstimatedWords = false,
                            isBackground = LyricifyParser.isParenthesisBackgroundText(leadText),
                            backgroundLines = bgLines,
                            isOppositeAligned = isOpposite,
                        ),
                    )
                } else if (bgLines.isNotEmpty()) {
                    result.addAll(bgLines)
                } else {
                    val plainBuilder = StringBuilder()
                    for (cIdx in 0 until children.length) {
                        val child = children.item(cIdx)
                        when (child.nodeType) {
                            Node.TEXT_NODE -> plainBuilder.append(child.nodeValue ?: "")
                            Node.ELEMENT_NODE -> {
                                val el = child as Element
                                val localName = el.localName ?: el.tagName.substringAfter(':')
                                if (localName.equals("br", ignoreCase = true)) {
                                    plainBuilder.append(' ')
                                } else {
                                    val role = getTtmRole(el)
                                    if (!role.equals("x-bg", ignoreCase = true) &&
                                        !role.equals("x-translation", ignoreCase = true) &&
                                        !role.equals("x-roman", ignoreCase = true)
                                    ) {
                                        plainBuilder.append(el.textContent ?: "")
                                    }
                                }
                            }
                        }
                    }
                    val lineText = WHITESPACE.replace(plainBuilder.toString(), " ").trim()
                    if (lineText.isNotEmpty()) {
                        val safeEnd = if (pEnd > pBegin) pEnd else pBegin + DEFAULT_LINE_MS
                        val estWords = LyricifyParser.estimateWordTimings(lineText, pBegin, safeEnd)
                        result.add(
                            LyricLine(
                                startTimeMs = pBegin,
                                endTimeMs = safeEnd,
                                words = estWords,
                                text = lineText,
                                translation = translation,
                                isSyllablePrecise = false,
                                isEstimatedWords = estWords.isNotEmpty(),
                                isBackground = LyricifyParser.isParenthesisBackgroundText(lineText),
                                isOppositeAligned = isOpposite,
                            ),
                        )
                    }
                }
            }

            val cleaned = LyricifyParser.filterIntroCredits(result.sortedBy { it.startTimeMs ?: 0L })
            cleaned.takeIf { it.isNotEmpty() }?.let { Lyrics(lines = it, synced = true) }
        }.getOrNull()
    }

    private fun getTtmRole(el: Element): String =
        el.getAttributeNS(TTM_NS, "role").ifBlank { el.getAttribute("ttm:role") }

    private fun extractSyllables(container: Element): List<LyricWord> {
        val words = mutableListOf<LyricWord>()
        val children = container.childNodes
        var pendingPrefix = ""

        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.TEXT_NODE) {
                val trimmed = (node.nodeValue ?: "").trim()
                if (trimmed.isNotEmpty()) {
                    when {
                        LyricifyParser.OPEN_BRACKET_ONLY_REGEX.matches(trimmed) -> pendingPrefix += trimmed
                        LyricifyParser.CLOSE_BRACKET_ONLY_REGEX.matches(trimmed) && words.isNotEmpty() -> {
                            val prev = words.last()
                            val rawNode = node.nodeValue ?: ""
                            val trailingSpace = if (rawNode.lastOrNull()?.isWhitespace() == true && !rawNode.contains('\n')) " " else ""
                            words[words.lastIndex] = prev.copy(text = prev.text.trimEnd() + trimmed + trailingSpace)
                        }
                    }
                }
                continue
            }
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val el = node as Element
            val localName = el.localName ?: el.tagName.substringAfter(':')
            if (!localName.equals("span", ignoreCase = true)) continue

            val role = getTtmRole(el)
            if (role.equals("x-bg", ignoreCase = true) ||
                role.equals("x-translation", ignoreCase = true) ||
                role.equals("x-roman", ignoreCase = true)
            ) {
                continue
            }

            val sBegin = time(el.getAttribute("begin")) ?: continue
            val sEnd = time(el.getAttribute("end"))
            val rawText = el.textContent?.replace(NEWLINES, " ") ?: ""
            if (rawText.isBlank()) continue

            val nextNode = if (i + 1 < children.length) children.item(i + 1) else null
            val nextText = if (nextNode != null && nextNode.nodeType == Node.TEXT_NODE) {
                nextNode.nodeValue ?: ""
            } else {
                ""
            }
            val nextIsBr = nextNode != null && nextNode.nodeType == Node.ELEMENT_NODE &&
                ((nextNode as Element).localName ?: nextNode.tagName.substringAfter(':')).equals("br", ignoreCase = true)
            val hasWordBoundarySpace = nextIsBr || (nextText.isNotEmpty() && !nextText.contains('\n') && nextText.isBlank())

            val prefixed = if (pendingPrefix.isNotEmpty()) {
                val combined = pendingPrefix + rawText.trimStart()
                pendingPrefix = ""
                combined
            } else {
                rawText
            }
            val finalText = if (hasWordBoundarySpace && !prefixed.endsWith(" ")) "$prefixed " else prefixed
            words.add(
                LyricWord(
                    startMs = sBegin,
                    endMs = if (sEnd != null && sEnd > sBegin) sEnd else sBegin + WORD_MS,
                    text = finalText,
                ),
            )
        }
        return LyricifyParser.normalizeWordSpacing(words)
    }

    private fun readTranslations(doc: org.w3c.dom.Document): Map<String, Map<String, String>> {
        val translations = mutableMapOf<String, MutableMap<String, String>>()
        val nodes = doc.getElementsByTagNameNS("*", "translation")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val language = el.getAttributeNS(XML_NS, "lang")
                .ifBlank { el.getAttribute("xml:lang") }
                .ifBlank { el.getAttribute("lang") }
                .ifBlank { continue }
            val texts = translations.getOrPut(language) { mutableMapOf() }
            val textNodes = el.getElementsByTagNameNS("*", "text")
            for (j in 0 until textNodes.length) {
                val textEl = textNodes.item(j) as? Element ?: continue
                val key = textEl.getAttribute("for").ifBlank { continue }
                val value = textEl.textContent?.trim().orEmpty()
                if (value.isNotEmpty()) texts[key] = value
            }
        }
        return translations
    }

    private fun chosen(translations: Map<String, Map<String, String>>): Map<String, String> {
        if (translations.isEmpty()) return emptyMap()
        val wanted = Locale.getDefault().language
        return translations.entries
            .firstOrNull { it.key.substringBefore('-').equals(wanted, ignoreCase = true) }
            ?.value
            .orEmpty()
    }

    /**
     * Parses TTML time expressions (`HH:MM:SS.mmm`, `MM:SS.mmm`, `SS.mmm`, `12.5s`, `1200ms`).
     */
    internal fun time(value: String?): Long? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return null

        CLOCK.matchEntire(text)?.let { match ->
            val (hours, minutes, seconds) = match.destructured
            return (hours.ifEmpty { "0" }.toLong() * 3_600_000) +
                (minutes.toLong() * 60_000) +
                Math.round(seconds.toDouble() * 1_000)
        }

        OFFSET.matchEntire(text)?.let { match ->
            val (amount, unit) = match.destructured
            val millis = when (unit.lowercase()) {
                "h" -> 3_600_000.0
                "m" -> 60_000.0
                "s", "" -> 1_000.0
                "ms" -> 1.0
                else -> return null
            }
            return Math.round(amount.toDouble() * millis)
        }

        return null
    }

    private const val WORD_MS = 300L
    private const val DEFAULT_LINE_MS = 3_000L

    private val CLOCK = Regex("(?:(\\d+):)?(\\d{1,2}):(\\d{1,2}(?:\\.\\d+)?)")
    private val OFFSET = Regex("(\\d+(?:\\.\\d+)?)(ms|h|m|s)?", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("\\s+")
    private val NEWLINES = Regex("[\\r\\n]+")

    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"
    private const val TTM_NS = "http://www.w3.org/ns/ttml#metadata"
    private const val ITUNES_NS = "http://music.apple.com/lyric-ttml-internal"
}

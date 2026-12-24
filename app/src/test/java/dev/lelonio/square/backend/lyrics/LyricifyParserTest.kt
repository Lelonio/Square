package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.LyricLine
import dev.lelonio.square.data.LyricWord
import dev.lelonio.square.data.Lyrics
import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricifyParserTest {

    @Test
    fun parsesNetEaseYrcSyllablesAndFiltersCredits() {
        val raw = """
            [0,1000](0,1000,0)作词 : Test Writer
            [1500,4000](1500,400,0)Ne(1900,300,0)on (2200,800,0)lights (3000,1000,0)glow
        """.trimIndent()

        val lines = LyricifyParser.parseYrc(raw)
        assertEquals(1, lines.size)
        val line = lines.single()
        assertEquals(1500L, line.startTimeMs)
        assertEquals(5500L, line.endTimeMs)
        assertEquals("Neon lights glow", line.text)
        assertTrue(line.hasTrueSyllableSync)
        assertFalse(line.isEstimatedWords)
        assertEquals(listOf("Ne", "on ", "lights ", "glow"), line.words.map { it.text })
    }

    @Test
    fun parsesEnhancedLrcWordByWord() {
        val raw = "[00:15.00] <00:15.00>Neon <00:15.40>lights <00:16.20>glow"
        val lines = LyricifyParser.parseAuto(raw)
        assertEquals(1, lines.size)
        val line = lines.single()
        assertEquals("Neon lights glow", line.text)
        assertTrue(line.hasTrueWordSync)
        assertFalse(line.isEstimatedWords)
        assertEquals(3, line.words.size)
    }

    @Test
    fun standardLrcGeneratesEstimatedWordsAndExtractsParenthesizedBackground() {
        val raw = """
            [ti:Song]
            [00:10.00]Hold on tight (ooh yeah)
            [00:14.00]Next line
        """.trimIndent()

        val lines = LyricifyParser.parseAuto(raw)
        assertEquals(2, lines.size)
        val first = lines[0]
        assertTrue(first.isEstimatedWords)
        assertFalse(first.hasTrueWordSync)
        assertEquals("Hold on tight", first.text)
        assertEquals(1, first.backgroundLines.size)
        assertEquals("(ooh yeah)", first.backgroundLines.single().text)
        assertTrue(first.backgroundLines.single().isBackground)
    }

    @Test
    fun ttmlParsesDuetAgentsBackgroundVocalsAndTranslations() {
        val lang = Locale.getDefault().language
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal"
                itunes:timing="Word">
              <head>
                <metadata>
                  <ttm:agent type="person" xml:id="v1"/>
                  <ttm:agent type="person" xml:id="v2"/>
                  <iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal">
                    <translations>
                      <translation xml:lang="$lang">
                        <text for="L1">Translated lead</text>
                      </translation>
                    </translations>
                  </iTunesMetadata>
                </metadata>
              </head>
              <body>
                <div>
                  <p begin="00:01.000" end="00:04.000" ttm:agent="v1" itunes:key="L1">
                    <span begin="00:01.000" end="00:01.500">Hel</span><span begin="00:01.500" end="00:02.000">lo</span> <span begin="00:02.000" end="00:03.000">world</span>
                    <span ttm:role="x-bg"><span begin="00:02.500" end="00:03.800">(echo)</span></span>
                  </p>
                  <p begin="00:04.500" end="00:07.000" ttm:agent="v2" itunes:key="L2">
                    <span begin="00:04.500" end="00:06.500">Answer</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val lyrics = Ttml.parse(xml)
        assertNotNull(lyrics)
        assertEquals(2, lyrics!!.lines.size)

        val l1 = lyrics.lines[0]
        assertEquals("Hello world", l1.text)
        assertEquals("Translated lead", l1.translation)
        assertFalse(l1.isOppositeAligned)
        assertTrue(l1.hasTrueSyllableSync)
        assertEquals(listOf("Hel", "lo ", "world"), l1.words.map { it.text })
        assertEquals(1, l1.backgroundLines.size)
        assertEquals("(echo)", l1.backgroundLines.single().text)
        assertTrue(l1.backgroundLines.single().isBackground)

        val l2 = lyrics.lines[1]
        assertEquals("Answer", l2.text)
        assertTrue(l2.isOppositeAligned)
    }

    @Test
    fun lyricsPlusParsesSyllablesBackgroundAndDuet() {
        val json = JSONObject(
            """
            {
              "type": "Word",
              "metadata": {
                "source": "Apple",
                "agents": {
                  "v1": { "type": "person" },
                  "v2": { "type": "person" }
                }
              },
              "lyrics": [
                {
                  "time": 1000,
                  "duration": 3000,
                  "element": { "singer": "v2" },
                  "syllabus": [
                    { "time": 1000, "duration": 500, "text": "Stay " },
                    { "time": 1500, "duration": 700, "text": "here" },
                    { "time": 2200, "duration": 800, "text": "(stay)", "isBackground": true }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        val lyrics = LyricsPlus.parse(json)
        assertNotNull(lyrics)
        assertEquals("Apple Music (LyricsPlus)", lyrics!!.credit?.provider)
        val line = lyrics.lines.single()
        assertEquals("Stay here", line.text)
        assertTrue(line.hasTrueSyllableSync)
        assertTrue(line.isOppositeAligned)
        assertEquals(1, line.backgroundLines.size)
        assertEquals("(stay)", line.backgroundLines.single().text)
    }

    @Test
    fun trueSyllableSyncBeatsEstimatedLineSyncInWinner() {
        val order = listOf(LyricsSource.LRCLIB, LyricsSource.LYRICS_PLUS)
        val estimatedLine = Lyrics(
            lines = listOf(
                LyricLine(
                    startTimeMs = 1000L,
                    endTimeMs = 3000L,
                    text = "hello world",
                    words = LyricifyParser.estimateWordTimings("hello world", 1000L, 3000L),
                    isEstimatedWords = true,
                ),
            ),
            synced = true,
            source = LyricsSource.LRCLIB.name,
        )
        val trueSyllable = Lyrics(
            lines = listOf(
                LyricLine(
                    startTimeMs = 1000L,
                    endTimeMs = 3000L,
                    text = "hello world",
                    words = listOf(LyricWord(1000L, 1800L, "hello "), LyricWord(1800L, 2800L, "world")),
                    isEstimatedWords = false,
                    isSyllablePrecise = true,
                ),
            ),
            synced = true,
            source = LyricsSource.LYRICS_PLUS.name,
        )

        val winner = LyricsLibrary.winner(
            order = order,
            answered = mapOf(LyricsSource.LRCLIB to estimatedLine, LyricsSource.LYRICS_PLUS to trueSyllable),
            final = true,
        )
        assertEquals(LyricsSource.LYRICS_PLUS.name, winner?.source)
    }

    @Test
    fun prepareAnimatedLinesEstimatesWordsForLineOnlySyncedLyrics() {
        val lineOnly = Lyrics(
            lines = listOf(
                LyricLine(startTimeMs = 1_000L, text = "Hello world (echo)"),
                LyricLine(startTimeMs = 20_000L, text = "After long solo"),
            ),
            synced = true,
        )

        val animated = dev.lelonio.square.ui.player.prepareAnimatedLines(lineOnly)
        assertEquals(2, animated.size)

        val first = animated[0]
        assertTrue(first.words.isNotEmpty())
        assertTrue(first.isEstimatedWords)
        assertEquals("Hello world", first.text)
        assertEquals(1, first.backgroundLines.size)
        assertEquals("(echo)", first.backgroundLines.single().text)
        // Leaves a >= 7s instrumental gap before the 20s line for InterludeDotsItem
        assertTrue(20_000L - first.effectiveEndMs >= 7_000L)

        val second = animated[1]
        assertTrue(second.words.isNotEmpty())
        assertTrue(second.isEstimatedWords)
    }

    @Test
    fun normalizesDetachedAndSpacedParenthesesAcrossParsersAndLetterClusters() {
        val detached = listOf(
            LyricWord(1000L, 1100L, "("),
            LyricWord(1100L, 1500L, "Ooh "),
            LyricWord(1500L, 2000L, "yeah "),
            LyricWord(2000L, 2100L, ")"),
        )
        val normalized = LyricifyParser.normalizeWordSpacing(detached)
        assertEquals(listOf("(Ooh ", "yeah)"), normalized.map { it.text })
        assertEquals(1000L, normalized.first().startMs)
        assertEquals(2100L, normalized.last().endMs)

        val spaced = listOf(
            LyricWord(1000L, 1100L, "( "),
            LyricWord(1100L, 1500L, " ooh "),
            LyricWord(1500L, 1600L, " )"),
        )
        assertEquals(listOf("(ooh)"), LyricifyParser.normalizeWordSpacing(spaced).map { it.text })

        val ttmlWithOutsideParens = """
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body>
                <div>
                  <p begin="1.000" end="4.000">
                    <span begin="1.000" end="2.000">Hey</span>
                    <span ttm:role="x-bg">(<span begin="2.000" end="2.500">C'mon</span> <span begin="2.500" end="3.500">now</span>)</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val parsed = Ttml.parse(ttmlWithOutsideParens)!!
        assertEquals("(C'mon now)", parsed.lines.single().backgroundLines.single().text)
        assertEquals(
            listOf("(C'mon ", "now)"),
            parsed.lines.single().backgroundLines.single().words.map { it.text },
        )

        val clusters = dev.lelonio.square.ui.player.calculateCharacterTimings(
            LyricWord(1000L, 2500L, "(Woo)"),
            "(Woo)",
        )
        assertEquals(listOf("(W", "o", "o)"), clusters.map { it.text })
    }

    @Test
    fun movesEveryLineByTheOffsetTheFileGives() {
        val raw = "[offset:250]\n[00:01.00]First\n[00:03.00]Second"
        val lines = LyricifyParser.parseAutoToLyrics(raw)!!.lines
        assertEquals(listOf(750L, 2750L), lines.map { it.startTimeMs })
        assertEquals(750L, lines.first().words.first().startMs)
        // The other way, and not at all.
        assertEquals(1500L, LyricifyParser.parseAutoToLyrics("[offset:-500]\n[00:01.00]First")!!.lines.first().startTimeMs)
        assertEquals(1000L, LyricifyParser.parseAutoToLyrics("[00:01.00]First")!!.lines.first().startTimeMs)
    }
}

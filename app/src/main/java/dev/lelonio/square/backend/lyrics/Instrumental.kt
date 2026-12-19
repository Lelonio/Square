package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.Lyrics

/**
 * Words that only say a track has none.
 *
 * Chinese sources answer an instrumental with a single line such as
 * 纯音乐，请欣赏 ("instrumental, please enjoy"), at times after the credits;
 * others with "Instrumental" or a note. Taken for lyrics, that line was shown
 * as if sung, and put in the notification where the artist goes (#362).
 */
object Instrumental {

    private val placeholders = listOf(
        Regex("""^(此歌曲为)?(没有填词的)?纯音乐[，,]?\s*(请(您)?欣赏)?[。.!！]?$"""),
        Regex("""^(暂无歌词|此歌曲暂无歌词|无歌词|歌词正在制作中)[。.!！]?$"""),
        Regex("""^[\[(（]?\s*(instrumental|inst\.?|no lyrics|music only)\s*[\])）]?[.!]?$""", RegexOption.IGNORE_CASE),
        Regex("""^[♪♫♬\s.…-]+$"""),
    )

    /** A credit line ("作曲 : …", "Composer: …") a source puts before the words. */
    private val credit = Regex("""^[^:：]{1,12}\s*[:：].*$""")

    fun isPlaceholder(line: String): Boolean {
        val text = line.trim()
        return placeholders.any { it.matches(text) }
    }

    /** Whether [lyrics] only say there are none: placeholders and credits, nothing sung. */
    fun only(lyrics: Lyrics): Boolean {
        val lines = lyrics.lines.map { it.text.trim() }.filter { it.isNotEmpty() }
        return lines.any(::isPlaceholder) && lines.all { isPlaceholder(it) || credit.matches(it) }
    }
}

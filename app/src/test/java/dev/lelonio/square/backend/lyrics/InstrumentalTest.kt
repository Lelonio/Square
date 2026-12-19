package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.LyricLine
import dev.lelonio.square.data.Lyrics
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Words that only say a track has none are told from words (#362). */
class InstrumentalTest {

    private fun lyrics(vararg lines: String) =
        Lyrics(lines.mapIndexed { i, text -> LyricLine(i * 1000L, text) }, synced = true)

    @Test fun placeholdersAreNotWords() {
        assertTrue(Instrumental.only(lyrics("纯音乐，请欣赏")))
        assertTrue(Instrumental.only(lyrics("作曲 : CXSPER", "", "此歌曲为没有填词的纯音乐，请您欣赏")))
        assertTrue(Instrumental.only(lyrics("[Instrumental]")))
        assertTrue(Instrumental.only(lyrics("♪")))
        assertTrue(Instrumental.only(lyrics("暂无歌词")))
    }

    @Test fun wordsStayWords() {
        assertFalse(Instrumental.only(lyrics("作词 : 周杰伦", "窗外的麻雀 在电线杆上多嘴")))
        assertFalse(Instrumental.only(lyrics("♪", "Wake me up when it's all over", "♪")))
        assertFalse(Instrumental.only(lyrics("Love: it's all we need")))
        assertFalse(Instrumental.only(lyrics("Instrumental love", "is what I feel")))
    }
}

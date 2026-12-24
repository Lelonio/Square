package dev.lelonio.square.backend.youtube

import com.metrolist.innertube.models.MusicResponsiveListItemRenderer
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.PlaylistPage
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LikedVideoTest {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /** A row of Liked Music: played as [song], with its heart on [liked]. */
    private fun row(song: String, liked: String): SongItem {
        val renderer = json.decodeFromString<MusicResponsiveListItemRenderer>(
            """
            {
              "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "A song"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Somebody"}]}}}
              ],
              "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://example.com/a", "width": 60, "height": 60}]}}},
              "playlistItemData": {"playlistSetVideoId": "SET", "videoId": "$song"},
              "menu": {"menuRenderer": {"topLevelButtons": [
                {"likeButtonRenderer": {"target": {"videoId": "$liked"}, "likeStatus": "LIKE", "likesAllowed": true}}
              ]}}
            }
            """,
        )
        return PlaylistPage.fromMusicResponsiveListItemRenderer(renderer).also { assertNotNull(it) }!!
    }

    @Test fun theVideoALikeIsOnIsFoundAgain() {
        val item = row(song = "songsongson", liked = "videovideov")
        assertEquals("songsongson", item.id)
        assertEquals("videovideov", item.likeTargetId)
        SongCounterparts.learn(listOf(item))
        assertEquals(listOf("videovideov"), SongCounterparts.videosOf("songsongson"))
    }

    @Test fun aSongLikedAsItselfHasNoVideo() {
        SongCounterparts.learn(listOf(row(song = "plainsong01", liked = "plainsong01")))
        assertEquals(emptyList<String>(), SongCounterparts.videosOf("plainsong01"))
    }
}

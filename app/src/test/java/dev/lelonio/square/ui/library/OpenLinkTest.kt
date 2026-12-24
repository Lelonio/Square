package dev.lelonio.square.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test

class OpenLinkTest {
    @Test fun spotifyPages() {
        assertEquals("https://open.spotify.com/album/1", openLinkOf("spotify:album:1"))
        assertEquals("https://open.spotify.com/playlist/2", openLinkOf("spotify:playlist:2"))
        assertEquals("https://open.spotify.com/collection/tracks", openLinkOf("spotify:user:me:collection"))
    }

    @Test fun youTubePagesEachHaveTheirOwnAddress() {
        assertEquals("https://music.youtube.com/playlist?list=PL1", openLinkOf("ytmusic:playlist:PL1"))
        assertEquals("https://music.youtube.com/channel/UC1", openLinkOf("ytmusic:artist:MPLAUC1"))
        assertEquals("https://music.youtube.com/browse/MPREb_1", openLinkOf("ytmusic:album:MPREb_1"))
        assertEquals("https://music.youtube.com/playlist?list=PL2", openLinkOf("ytmusic:playlist:MPSPPL2"))
    }
}

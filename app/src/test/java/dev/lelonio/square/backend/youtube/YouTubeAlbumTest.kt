package dev.lelonio.square.backend.youtube

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeAlbumTest {
    @Test fun aRecordIsOneByItsPageAndByItsSongs() {
        assertTrue(YouTubeBackend.isAlbum("ytmusic:album:MPREb_1"))
        assertTrue(YouTubeBackend.isAlbum("ytmusic:playlist:OLAK5uy_1"))
    }

    @Test fun otherListsAreNone() {
        assertFalse(YouTubeBackend.isAlbum("ytmusic:playlist:PL1"))
        assertFalse(YouTubeBackend.isAlbum("ytmusic:playlist:LM"))
        assertFalse(YouTubeBackend.isAlbum("ytmusic:artist:UC1"))
        assertFalse(YouTubeBackend.isAlbum("spotify:album:1"))
    }
}

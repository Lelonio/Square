package dev.lelonio.square.download

import dev.lelonio.square.data.CatalogTrack
import dev.lelonio.square.ui.components.canonicalArtworkKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSyncExtrasTest {

    @Test
    fun coverKeyAndCanonicalArtworkKeyNormalizeAllSupportedImageHosts() {
        val sp300 = "https://i.scdn.co/image/ab67616d00001e02aabbccddeeff001122334455"
        val sp640 = "https://i.scdn.co/image/ab67616d0000b273aabbccddeeff001122334455"
        val sp2000 = "https://i.scdn.co/image/ab67616d000082c1aabbccddeeff001122334455"
        assertEquals(DownloadExtras.coverKey(sp300), DownloadExtras.coverKey(sp640))
        assertEquals(DownloadExtras.coverKey(sp640), DownloadExtras.coverKey(sp2000))
        assertEquals(DownloadExtras.coverKey(sp300), canonicalArtworkKey(sp2000))

        val mosaic300 = "https://mosaic.scdn.co/300/abc123def456"
        val mosaic640 = "https://mosaic.scdn.co/640/abc123def456"
        assertEquals(DownloadExtras.coverKey(mosaic300), DownloadExtras.coverKey(mosaic640))
        assertEquals(DownloadExtras.coverKey(mosaic300), canonicalArtworkKey(mosaic640))

        val ytLh3Small = "https://lh3.googleusercontent.com/sampleImagePath=w120-h120-l90-rj"
        val ytLh3Large = "https://lh3.googleusercontent.com/sampleImagePath=w720-h720-p-l90-rj"
        val ytYt3Small = "https://yt3.googleusercontent.com/otherImagePath=w60-h60-l90-rj"
        val ytYt3Large = "https://yt3.googleusercontent.com/otherImagePath=w720-h720-p-l90-rj"
        assertEquals(DownloadExtras.coverKey(ytLh3Small), DownloadExtras.coverKey(ytLh3Large))
        assertEquals(DownloadExtras.coverKey(ytLh3Small), canonicalArtworkKey(ytLh3Large))
        assertEquals(DownloadExtras.coverKey(ytYt3Small), DownloadExtras.coverKey(ytYt3Large))

        val ggphtSmall = "https://yt3.ggpht.com/artistAvatar=s120-c-k-c0x00ffffff-no-rj"
        val ggphtLarge = "https://yt3.ggpht.com/artistAvatar=s720"
        assertEquals(DownloadExtras.coverKey(ggphtSmall), DownloadExtras.coverKey(ggphtLarge))
        assertEquals(DownloadExtras.coverKey(ggphtSmall), canonicalArtworkKey(ggphtLarge))

        val ytImgHq = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"
        val ytImgSd = "https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg"
        assertEquals(DownloadExtras.coverKey(ytImgHq), DownloadExtras.coverKey(ytImgSd))
        assertEquals(DownloadExtras.coverKey(ytImgHq), canonicalArtworkKey(ytImgSd))
    }

    @Test
    fun mergeSidecarTrackHydratesBlankFieldsWhilePreservingExistingMetadata() {
        val sidecar = """
            {
              "name": "Sidecar Title",
              "album": "Sidecar Album",
              "durationMs": 215000,
              "isExplicit": true,
              "coverUrl": "https://i.scdn.co/image/ab67616d0000b273aabbccddeeff001122334455",
              "artists": [
                {"name": "Primary Artist", "uri": "spotify:artist:p1"},
                {"name": "Guest Artist", "uri": "spotify:artist:g2"}
              ]
            }
        """.trimIndent()

        val created = DownloadQueue.mergeSidecarTrack("spotify:track:t1", sidecar, existing = null)
        assertNotNull(created)
        assertEquals("Sidecar Title", created!!.name)
        assertEquals("Primary Artist, Guest Artist", created.artist)
        assertEquals("spotify:artist:p1", created.artistUri)
        assertEquals(2, created.artists.size)
        assertEquals("Sidecar Album", created.album)
        assertEquals(215000L, created.durationMs)
        assertTrue(created.explicit)
        assertEquals("https://i.scdn.co/image/ab67616d0000b273aabbccddeeff001122334455", created.artworkUrl)

        val partialExisting = CatalogTrack(
            uri = "spotify:track:t1",
            name = "Existing Title",
            artist = "",
            album = "",
            durationMs = 0L,
            explicit = false,
            artworkUrl = null,
        )
        val merged = DownloadQueue.mergeSidecarTrack("spotify:track:t1", sidecar, partialExisting)
        assertNotNull(merged)
        assertEquals("Existing Title", merged!!.name)
        assertEquals("Primary Artist, Guest Artist", merged.artist)
        assertEquals("spotify:artist:p1", merged.artistUri)
        assertEquals("Sidecar Album", merged.album)
        assertEquals(215000L, merged.durationMs)
        assertTrue(merged.explicit)
        assertEquals("https://i.scdn.co/image/ab67616d0000b273aabbccddeeff001122334455", merged.artworkUrl)
    }
}

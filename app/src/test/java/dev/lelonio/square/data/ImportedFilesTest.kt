package dev.lelonio.square.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportedFilesTest {

    private val uri = "spotify:episode:0Q2915Qj99UkIRaGO4I3hu"

    /** As Spotify answered for the first one uploaded, December 2026. */
    @Test fun anUploadedFileIsKnownByItsShowAndByHavingNothingToSay() {
        assertTrue(ImportedFiles.isOne("Local Files", "-"))
        assertTrue(ImportedFiles.isOne("Local Files", ""))
        assertFalse(ImportedFiles.isOne("Local Files", "News from the files of our town."))
        assertFalse(ImportedFiles.isOne("The Daily", "-"))
    }

    @Test fun anUploadedFileIsASong() {
        val track = CatalogTrack(uri = uri, name = "Paparazzi (Dubstep)", artist = "", durationMs = 171_000)
        assertTrue(track.isEpisode)
        assertFalse(track.copy(imported = true).isEpisode)
    }

    @Test fun onceMetItIsNoPodcastByItsAddressAlone() {
        assertTrue(SpotifyPodcasts.isPodcast(uri))
        ImportedFiles.remember(listOf(uri))
        assertFalse(SpotifyPodcasts.isPodcast(uri))
        assertTrue(SpotifyPodcasts.isPodcast("spotify:episode:4rOoJ6Egrf8K2IrywzwOMk"))
    }
}

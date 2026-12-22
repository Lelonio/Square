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

    /** A playlist that has not changed is shown from the copy kept of it. */
    @Test fun aListKeptFromBeforeHasItAsASong() {
        val song = CatalogTrack(uri = "spotify:track:1", name = "A", artist = "B", durationMs = 1)
        val podcast = CatalogTrack(
            uri = "spotify:episode:2", name = "Monday", artist = "The Daily", durationMs = 1,
            releasedAt = "2026-12-21T00:00:00Z", summary = "The news.",
        )
        val upload = CatalogTrack(
            uri = "spotify:episode:3", name = "Mine", artist = "Local Files", album = "Local Files",
            durationMs = 171_000, releasedAt = "2026-12-22T00:00:00Z", summary = "-",
        )
        val read = ImportedFiles.asSongs(listOf(song, podcast, upload))
        assertTrue(read.take(2) == listOf(song, podcast))
        assertFalse(read[2].isEpisode)
        assertTrue(read[2].name == "Mine" && read[2].artist.isEmpty() && read[2].durationMs == 171_000L)
        assertTrue(ImportedFiles.asSongs(read) == read)
    }

    /** Spotify's list of uploads says what each was; nothing else has the artist. */
    @Test fun theArtistIsTheOneTheFileHad() {
        val uri = "spotify:episode:4"
        val was = "spotify:local:Alximo:Album:Paparazzi+%28Dubstep%29:171"
        val upload = CatalogTrack(uri = uri, name = "Paparazzi (Dubstep)", artist = "", durationMs = 1, imported = true)
        ImportedFiles.learn(mapOf(uri to was))
        assertTrue(ImportedFiles.holds(was) && ImportedFiles.any)
        val read = ImportedFiles.asSongs(listOf(upload)).single()
        assertTrue(read.artist == "Alximo" && read.album == "Album")
        // Deleted from Spotify: a song still where a playlist has it, and free to upload again.
        ImportedFiles.learn(emptyMap())
        assertFalse(ImportedFiles.holds(was))
        assertTrue(ImportedFiles.has(uri))
    }

    @Test fun onceMetItIsNoPodcastByItsAddressAlone() {
        assertTrue(SpotifyPodcasts.isPodcast(uri))
        ImportedFiles.remember(listOf(uri))
        assertFalse(SpotifyPodcasts.isPodcast(uri))
        assertTrue(SpotifyPodcasts.isPodcast("spotify:episode:4rOoJ6Egrf8K2IrywzwOMk"))
    }
}

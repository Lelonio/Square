package dev.lelonio.square.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportedFilesTest {

    private val uri = "spotify:episode:1a2B3c4D5e6F7g8H9i0JkL"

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
        val read = ImportedFiles.asSongs(listOf(upload)).single()
        assertTrue(read.artist == "Alximo" && read.album == "Album")
        // Deleted from Spotify: a song still where a playlist has it.
        ImportedFiles.learn(emptyMap())
        assertTrue(ImportedFiles.has(uri))
    }

    /** The shelf: the uploaded first, as Spotify's to play, and none twice. */
    @Test fun theShelfHasEachSongOnce() {
        val uri = "spotify:episode:5"
        ImportedFiles.learn(mapOf(uri to "spotify:local:Teddy+Swims::Lose+Control:399"), all = false)
        val upload = CatalogTrack(uri = uri, name = "Lose Control", artist = "Teddy Swims", durationMs = 399_012, imported = true)
        val away = CatalogTrack(uri = "spotify:episode:6", name = "Paparazzi", artist = "Alximo", durationMs = 171_000, imported = true)
        val same = CatalogTrack(uri = "local:track:1", name = "Lose Control", artist = "Teddy Swims", durationMs = 399_012)
        val other = CatalogTrack(uri = "local:track:2", name = "Lose Control", artist = "Somebody Else", durationMs = 399_500)
        val shelf = ImportedFiles.shelf(listOf(other, same), listOf(upload, away))
        assertTrue(shelf.map { it.uri } == listOf(uri, "spotify:episode:6", "local:track:2"))
        assertTrue(shelf.map { it.imported } == listOf(true, true, false))
        assertTrue(LocalLibrary.together(shelf).map { it.uri } == listOf(uri, "spotify:episode:6"))
    }

    @Test fun onceMetItIsNoPodcastByItsAddressAlone() {
        assertTrue(SpotifyPodcasts.isPodcast(uri))
        ImportedFiles.remember(listOf(uri))
        assertFalse(SpotifyPodcasts.isPodcast(uri))
        assertTrue(SpotifyPodcasts.isPodcast("spotify:episode:4rOoJ6Egrf8K2IrywzwOMk"))
    }
}

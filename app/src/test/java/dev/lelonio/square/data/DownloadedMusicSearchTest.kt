package dev.lelonio.square.data

import dev.lelonio.square.backend.SearchLabels
import dev.lelonio.square.backend.youtube.YouTubeBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedMusicSearchTest {

    private val labels = SearchLabels(
        artist = "Artist",
        album = "Album",
        playlist = "Playlist",
        podcast = "Podcast",
    )

    private fun record(id: String) = DownloadStore.FileRecord(
        trackId = id,
        format = "OGG_VORBIS_320",
        bytes = 1_000_000L,
        kbps = 320,
        downloadedAt = 1_700_000_000_000L,
    )

    @Test
    fun searchesTracksByTitleArtistAlbumWithAccentInsensitivityAndMultiToken() {
        val beyonce = CatalogTrack(
            uri = "spotify:track:t1",
            name = "Crazy in Love",
            artist = "Beyoncé",
            artists = listOf(CatalogArtist(name = "Beyoncé", uri = "spotify:artist:a1")),
            album = "Dangerously in Love",
            albumUri = "spotify:album:al1",
            artworkUrl = "https://i.scdn.co/image/ab67616d0000b273000000000000000000000001",
        )
        val radiohead = CatalogTrack(
            uri = "spotify:track:t2",
            name = "Paranoid Android",
            artist = "Radiohead",
            album = "OK Computer",
        )
        val tracks = listOf(beyonce, radiohead).associateBy { it.uri }
        val files = tracks.keys.associateWith { record(it.substringAfterLast(':')) }

        val byAccent = DownloadedMusicSearch.search(
            query = "beyonce",
            files = files,
            trackOf = tracks::get,
            owners = emptyMap(),
            labelOf = { null },
            lyricsOf = { null },
            labels = labels,
        )
        assertEquals(listOf("spotify:track:t1"), byAccent.tracks.map { it.uri })
        assertTrue(byAccent.lyricMatches.isEmpty())

        val byMultiToken = DownloadedMusicSearch.search(
            query = "radiohead computer",
            files = files,
            trackOf = tracks::get,
            owners = emptyMap(),
            labelOf = { null },
            lyricsOf = { null },
            labels = labels,
        )
        assertEquals(listOf("spotify:track:t2"), byMultiToken.tracks.map { it.uri })
    }

    @Test
    fun searchesDownloadedLyricsAndMarksLyricMatchesOnlyWhenMetadataDoesNotMatch() {
        val track = CatalogTrack(
            uri = "spotify:track:t3",
            name = "Midnight Rain",
            artist = "Echo",
            album = "Static",
        )
        val files = mapOf(track.uri to record("t3"))
        val rawLyrics = """
            {
              "synced": true,
              "lines": [
                {"startTimeMs": 1000, "text": "Silver lanterns in the harbour"},
                {"startTimeMs": 3000, "text": "Café lights across the water"}
              ]
            }
        """.trimIndent()
        val extracted = DownloadedMusicSearch.extractLyricsText(rawLyrics)
        assertEquals("silver lanterns in the harbour cafe lights across the water", extracted)
        assertNull(DownloadedMusicSearch.extractLyricsText("   "))
        assertNull(DownloadedMusicSearch.extractLyricsText("not json"))

        val lyricHit = DownloadedMusicSearch.search(
            query = "cafe lights",
            files = files,
            trackOf = { if (it == track.uri) track else null },
            owners = emptyMap(),
            labelOf = { null },
            lyricsOf = { if (it == track.uri) extracted else null },
            labels = labels,
        )
        assertEquals(listOf(track.uri), lyricHit.tracks.map { it.uri })
        assertTrue(track.uri in lyricHit.lyricMatches)

        val titleHit = DownloadedMusicSearch.search(
            query = "midnight",
            files = files,
            trackOf = { if (it == track.uri) track else null },
            owners = emptyMap(),
            labelOf = { null },
            lyricsOf = { if (it == track.uri) extracted else null },
            labels = labels,
        )
        assertEquals(listOf(track.uri), titleHit.tracks.map { it.uri })
        assertFalse(track.uri in titleHit.lyricMatches)
    }

    @Test
    fun searchesOwnersSynthesizesAlbumsAndArtistsPartitionsVideosAndRanksTopHits() {
        val albumTrack = CatalogTrack(
            uri = "spotify:track:a1",
            name = "Starlight",
            artist = "Aurora Synth",
            artists = listOf(CatalogArtist("Aurora Synth", "spotify:artist:aurora")),
            album = "Neon Horizon",
            albumUri = "spotify:album:neon",
            artworkUrl = "https://example.com/art.jpg",
        )
        val ytVideo = CatalogTrack(
            uri = "${YouTubeBackend.VIDEO_PREFIX}vid123",
            name = "Starlight Live Session",
            artist = "Aurora Synth",
        )
        val episode = CatalogTrack(
            uri = "spotify:episode:ep1",
            name = "Starlight Talk",
            artist = "Host",
            releasedAt = "2026-01-01T00:00:00Z",
        )
        val map = listOf(albumTrack, ytVideo, episode).associateBy { it.uri }
        val files = map.keys.associateWith { record(it.substringAfterLast(':')) }
        val owners = mapOf(
            "spotify:playlist:p1" to listOf(albumTrack.uri),
            "spotify:album:owned" to listOf(albumTrack.uri),
            "spotify:artist:ownedArtist" to listOf(albumTrack.uri),
            DownloadStore.SINGLES to listOf(ytVideo.uri),
        )
        val ownerLabels = mapOf(
            "spotify:playlist:p1" to DownloadStore.OwnerLabel("Starlight Drive", kind = DownloadStore.KIND_PLAYLIST),
            "spotify:album:owned" to DownloadStore.OwnerLabel("Starlight EP", kind = DownloadStore.KIND_ALBUM),
            "spotify:artist:ownedArtist" to DownloadStore.OwnerLabel("Starlight Band", kind = DownloadStore.KIND_ARTIST),
            DownloadStore.SINGLES to DownloadStore.OwnerLabel("Downloaded songs", kind = DownloadStore.KIND_PLAYLIST),
        )

        val result = DownloadedMusicSearch.search(
            query = "starlight",
            files = files,
            trackOf = map::get,
            owners = owners,
            labelOf = ownerLabels::get,
            lyricsOf = { null },
            labels = labels,
        )
        assertEquals(listOf(albumTrack.uri), result.tracks.map { it.uri })
        assertEquals(listOf(ytVideo.uri), result.videos.map { it.uri })
        assertEquals(listOf(episode.uri), result.episodes.map { it.uri })
        assertEquals(listOf("spotify:playlist:p1"), result.playlists.map { it.uri })
        assertEquals(listOf("spotify:album:owned"), result.albums.map { it.uri })
        assertEquals(listOf("spotify:artist:ownedArtist"), result.artists.map { it.uri })
        assertEquals(4, result.top.size)
        // Exact title match ranks first.
        assertEquals(albumTrack.uri, result.top.first().uri)

        // Track-synthesized album & artist also match even without owners.
        val synth = DownloadedMusicSearch.search(
            query = "neon horizon",
            files = mapOf(albumTrack.uri to record("a1")),
            trackOf = map::get,
            owners = emptyMap(),
            labelOf = { null },
            lyricsOf = { null },
            labels = labels,
        )
        assertEquals(listOf("spotify:album:neon"), synth.albums.map { it.uri })

        val synthArtist = DownloadedMusicSearch.search(
            query = "aurora synth",
            files = mapOf(albumTrack.uri to record("a1")),
            trackOf = map::get,
            owners = emptyMap(),
            labelOf = { null },
            lyricsOf = { null },
            labels = labels,
        )
        assertEquals(listOf("spotify:artist:aurora"), synthArtist.artists.map { it.uri })
    }

    @Test
    fun mergeDeduplicatesByUriAndUnionsLyricMatches() {
        val localTrack = CatalogTrack(uri = "spotify:track:1", name = "Song One", artist = "A")
        val onlineDup = CatalogTrack(uri = "spotify:track:1", name = "Song One", artist = "A")
        val onlineOnly = CatalogTrack(uri = "spotify:track:2", name = "Song Two", artist = "B")

        val downloaded = SearchResults(
            top = listOf(SearchHit(track = localTrack)),
            tracks = listOf(localTrack),
            lyricMatches = setOf("spotify:track:1"),
        )
        val online = SearchResults(
            top = listOf(SearchHit(track = onlineDup), SearchHit(track = onlineOnly)),
            tracks = listOf(onlineDup, onlineOnly),
            lyricMatches = setOf("spotify:track:2"),
        )

        val merged = DownloadedMusicSearch.merge(downloaded, online)
        assertEquals(listOf("spotify:track:1", "spotify:track:2"), merged.tracks.map { it.uri })
        assertEquals(listOf("spotify:track:1", "spotify:track:2"), merged.top.map { it.uri })
        assertEquals(setOf("spotify:track:1", "spotify:track:2"), merged.lyricMatches)
    }
}

package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.Catalog
import dev.lelonio.square.data.Lyrics
import dev.lelonio.square.download.DownloadExtras
import dev.lelonio.square.playback.NetworkWatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * The words behind a Spotify track, and the copy kept beside a download.
 *
 * The chain itself is not new — the TTML archive, then lossless.wtf, then
 * Spotify's own — but it now has two callers rather than one: the player, which
 * asks when a song starts, and the download queue, which asks so that the same
 * song has its words in a tunnel. One function so the two cannot drift: a
 * listener who downloads a song and then plays it offline must be shown the
 * lyrics they would have been shown online, not a different source's.
 *
 * Storing is part of asking, for the same reason. Every answer that arrives for
 * a downloaded track is written down on the way past — [DownloadExtras] decides
 * which tracks those are — so nothing else has to remember to do it, and a song
 * whose words were fetched while the player was showing them is a song that
 * keeps them.
 */
object SpotifyLyrics {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * @param allowNetwork false offline, where the only lyrics are the kept ones.
     */
    suspend fun lyrics(
        uri: String,
        title: String,
        artist: String,
        durationMs: Long,
        allowNetwork: Boolean = true,
    ): Lyrics? {
        // Talk, not a song: asked for by its title, an episode was given the
        // words of a song called something like it.
        if (dev.lelonio.square.data.SpotifyPodcasts.isPodcast(uri)) return null

        // Offline: the copy beside a download, or words this phone has shown
        // before, which LyricsLibrary kept.
        // Either only from the source the listener prefers, if they named one.
        // And whatever is kept when that source has nothing here: with nobody
        // to ask, words from another are better than none, and a download's
        // were shown as "no lyrics". The network gone counts before the app
        // calls itself offline, which it does some seconds later.
        if (!allowNetwork || NetworkWatch.gone) return withNobodyToAsk(uri)

        // Repeat views cost nothing: LyricsLibrary keeps its answers in memory
        // as well as on disk, and a source picked by the listener with them.
        kept(uri)?.takeIf { LyricsLibrary.shows(uri, it) }?.let { downloaded ->
            // A download's own copy first, at once; and if it is not timed to
            // the word, the sources are asked whether one is now.
            // Asked too when it does not say which source it is; see
            // LyricsLibrary.name.
            if (LyricsLibrary.worthAskingAgain(uri, downloaded)) {
                LyricsLibrary.improveLater(LyricsQuery(uri, title, artist, durationMs), downloaded)
            }
            return downloaded
        }

        // The order, and every source in it, lives in LyricsLibrary, which
        // also keeps what it found and the source the listener chose.
        val query = LyricsQuery(uri, title, artist, durationMs)
        val found = LyricsLibrary.lyrics(query)

        return withContext(Dispatchers.IO) {
            if (found == null && NetworkWatch.gone) return@withContext withNobodyToAsk(uri)
            if (found != null && LyricsLibrary.keptForGood(found)) {
                runCatching { DownloadExtras.rememberLyrics(uri, json.encodeToString(found)) }
            } else if (DownloadExtras.keeps(uri)) {
                LyricsLibrary.later { keepForDownload(query) }
            }
            found
        }
    }

    /**
     * Words kept beside a downloaded song that has none: the best any source
     * has that may be kept. None anywhere is written down too, so the song is
     * not asked about on every turn of the queue (see DownloadExtras.note),
     * but only when the network was there throughout: a question nobody heard
     * is not an answer.
     */
    suspend fun keepForDownload(query: LyricsQuery) = withContext(Dispatchers.IO) {
        if (NetworkWatch.gone || kept(query.uri) != null) return@withContext
        val network = NetworkWatch.turns
        val found = LyricsLibrary.forDownload(query)
        android.util.Log.i("LyricsLibrary", "for the download of ${query.uri}: ${found?.source ?: "no lyrics"}")
        if (found != null) {
            runCatching { DownloadExtras.rememberLyrics(query.uri, json.encodeToString(found)) }
        } else if (!NetworkWatch.gone && NetworkWatch.turns == network) {
            DownloadExtras.note("lyrics", query.uri)
        }
    }

    /** The words this phone has for the track: the preferred source's, or any. */
    private suspend fun withNobodyToAsk(uri: String): Lyrics? {
        val download = kept(uri)
        val found = download?.takeIf { LyricsLibrary.shows(uri, it) }
            ?: LyricsLibrary.cachedLyrics(uri)
            ?: LyricsLibrary.anyKept(uri, download)
        android.util.Log.i(
            "LyricsLibrary",
            "offline: ${found?.source ?: if (found != null) "unnamed" else "no"} lyrics for $uri " +
                "(with the download: ${download != null}, asked: ${DownloadExtras.asked("lyrics", uri)})",
        )
        return found
    }

    /** What was written down for this track, if it was ever asked about. */
    suspend fun kept(uri: String): Lyrics? = withContext(Dispatchers.IO) {
        val raw = DownloadExtras.lyrics(uri) ?: return@withContext null
        runCatching { json.decodeFromString<Lyrics>(raw) }.getOrNull()
    }
}

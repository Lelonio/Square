package dev.lelonio.square.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import dev.lelonio.square.data.Lyrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the line being sung where the artist is, in the notification, on the
 * lock screen and in the car; see CarArtworkPlayer.showLine.
 *
 * The service's own, so it carries on with the app closed. The words are asked
 * for as the app asks for them, and the lyrics library answers a song it has
 * already been asked about from what it kept, so the two cost one lookup.
 *
 * Only the line's change is sent on, a few times a minute: four looks a
 * second at the position, and nothing done between lines.
 */
class LyricLineTicker(
    private val app: dev.lelonio.square.SquareApplication,
    private val scope: CoroutineScope,
    private val player: () -> Player?,
    private val out: () -> CarArtworkPlayer?,
) {
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { run() }
    }

    private suspend fun CoroutineScope.run() {
        var forUri: String? = null
        var lyrics: Lyrics? = null
        var fetch: Job? = null
        var shownOn: CarArtworkPlayer? = null
        while (isActive) {
            val session = out()
            // The session's player is made again when the engine changes; the
            // line goes on the new one, and off the old.
            if (session !== shownOn) {
                shownOn?.showLine(null)
                shownOn = session
            }
            val p = player()
            val uri = p?.currentMediaItem?.mediaId
            if (p == null || uri == null || !app.preferences.lyricsInNotification.value) {
                session?.showLine(null)
                delay(IDLE_MS)
                continue
            }
            if (uri != forUri) {
                val metadata = p.mediaMetadata
                val title = metadata.title?.toString().orEmpty()
                session?.showLine(null)
                lyrics = null
                fetch?.cancel()
                // Not yet named: asking now would find nothing and keep that.
                if (title.isBlank()) {
                    delay(IDLE_MS)
                    continue
                }
                forUri = uri
                val artist = metadata.artist?.toString().orEmpty()
                val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
                fetch = launch {
                    val found = runCatching {
                        withContext(Dispatchers.IO) { app.activeBackend.lyrics(uri, title, artist, duration) }
                    }.getOrNull()
                    if (forUri == uri) lyrics = found?.takeIf { it.synced }
                }
            }
            val words = lyrics
            if (words == null || !p.isPlaying) {
                delay(IDLE_MS)
                continue
            }
            val position = p.currentPosition
            val line = words.lines
                .lastOrNull { (it.startTimeMs ?: Long.MAX_VALUE) <= position }
                ?.text?.trim()?.takeIf { it.isNotEmpty() }
            session?.showLine(line)
            delay(TICK_MS)
        }
    }

    private companion object {
        const val TICK_MS = 250L
        const val IDLE_MS = 1_000L
    }
}

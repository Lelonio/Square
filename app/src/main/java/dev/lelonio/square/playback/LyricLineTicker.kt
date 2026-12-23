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
 * Only the line's change is sent on, a few times a minute, and a little before
 * it is sung: the system takes a moment to draw it. The wait is for the next
 * line's own time, cut short a few times a second for a seek to be noticed.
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
        var forChoices = 0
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
            // Other words picked in the player are other words here.
            val choices = dev.lelonio.square.backend.lyrics.LyricsLibrary.choices
            if (uri != forUri || choices != forChoices) {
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
                forChoices = choices
                val artist = metadata.artist?.toString().orEmpty()
                val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
                fetch = launch {
                    val found = runCatching {
                        withContext(Dispatchers.IO) { app.activeBackend.lyrics(uri, title, artist, duration) }
                    }.getOrNull()
                    if (forUri == uri && forChoices == choices) lyrics = found?.takeIf { it.synced }
                }
            }
            val words = lyrics
            if (words == null || !p.isPlaying) {
                delay(IDLE_MS)
                continue
            }
            val speed = p.playbackParameters.speed.coerceAtLeast(0.1f)
            val position = p.currentPosition - offsetMs() + (DRAWN_AFTER_MS * speed).toLong()
            val (line, next) = lineAt(words.lines, position)
            session?.showLine(line)
            delay(next?.let { ((it - position) / speed).toLong().coerceIn(1, TICK_MS) } ?: TICK_MS)
        }
    }

    /** How much later than heard the listener has the words shown on these headphones, as in the player (#143). */
    private fun offsetMs(): Long {
        val offsets = app.preferences.lyricsOffsets.value
        if (offsets.isEmpty()) return 0
        val audio = app.getSystemService(android.media.AudioManager::class.java) ?: return 0
        return (offsets[dev.lelonio.square.ui.player.currentOutput(audio).key] ?: 0).toLong()
    }

    internal companion object {
        /** The line sung at [position], null before the first and in a gap, and when the one after it starts. */
        fun lineAt(lines: List<dev.lelonio.square.data.LyricLine>, position: Long): Pair<String?, Long?> {
            val line = lines.lastOrNull { (it.startTimeMs ?: Long.MAX_VALUE) <= position }
            val next = lines.mapNotNull { it.startTimeMs }.filter { it > position }.minOrNull()
            return line?.text?.trim()?.takeIf { it.isNotEmpty() } to next
        }

        /** From the line being handed over to it standing in the notification: about what the system takes. */
        private const val DRAWN_AFTER_MS = 200L
        private const val TICK_MS = 250L
        private const val IDLE_MS = 1_000L
    }
}

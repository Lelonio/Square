package dev.lelonio.square.playback.core

import dev.lelonio.square.nativecore.NativeBridge
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * librespot's player as one voice: a song from its file, and word of how it
 * goes. No queue, no Connect. See docs/playback-core.md.
 *
 * Commands are sent in order on a thread of their own, and what the engine
 * says comes back through [post], for the song loaded last alone: a word about
 * the one before it is late, and says nothing.
 */
class FileVoice(
    /** Runs something on the player's thread, where all of this is used. */
    private val post: (() -> Unit) -> Unit,
    private val heard: (Turns.Event) -> Unit,
    private val changed: () -> Unit,
    /** How fast the song goes: its place between two words of the engine's. */
    private val rate: () -> Float = { 1f },
    private val engine: Engine = Native,
    private val ear: Ear? = null,
    private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val line: Executor =
        Executors.newSingleThreadExecutor { Thread(it, "file-voice").apply { isDaemon = true } },
) {
    /** What the voice needs of the engine; [Native] is librespot. */
    interface Engine {
        fun load(uri: String, play: Boolean, positionMs: Long, contextUri: String)
        fun play()
        fun pause()
        fun stop()
        fun seek(positionMs: Long)
    }

    /** What has been heard of it; see AudioOutput.placeIn. */
    interface Ear {
        fun place(uri: String, since: Long): Long?
        fun last(): Long
    }

    object Native : Engine {
        override fun load(uri: String, play: Boolean, positionMs: Long, contextUri: String) =
            NativeBridge.fileLoad(uri, play, positionMs, contextUri)
        override fun play() = NativeBridge.filePlay()
        override fun pause() = NativeBridge.filePause()
        override fun stop() = NativeBridge.fileStop()
        override fun seek(positionMs: Long) = NativeBridge.fileSeek(positionMs)
    }

    /** The song loaded, null when there is none. */
    var uri: String? = null
        private set
    var playing = false
        private set

    /** Its end has been announced and is still going out: over for the queue, not for the ear. */
    private var ending = false

    /**
     * Whether anything of it is to be heard. Its output is kept open by this
     * and not by [playing]: closed at the word that the song had ended, which
     * comes a crossfade early, it cut the song there and there was nothing
     * left to dissolve out of. A pause shuts it as it is asked for, not when
     * the engine gets to it.
     */
    val sounding: Boolean get() = wanted && (playing || ending)

    /** Whether it was last told to play, and where Soloist has the song from. */
    private var wanted = false
    private var contextUri: String? = null

    /** Where the song is, true at [positionAt]: until any of it is heard, and [ear] says. */
    private var positionMs = 0L
    private var positionAt = 0L

    /** The last place said before the song was loaded, or moved in: what is heard of it from before is not its place now. */
    private var since = 0L

    /** Counts the loads, so that a failure of one long gone is not this one's. */
    private var loads = 0

    fun load(uri: String, play: Boolean, positionMs: Long, contextUri: String?) {
        this.uri = uri
        this.contextUri = contextUri
        wanted = play
        playing = false
        ending = false
        since = ear?.last() ?: 0
        place(positionMs)
        val load = ++loads
        send("load", { if (load == loads) failed(uri) }) { engine.load(uri, play, positionMs, contextUri.orEmpty()) }
    }

    /** The song is playing in the engine already, from before this voice: taken up as it is. */
    fun adopt(uri: String, positionMs: Long, contextUri: String?) {
        this.uri = uri
        this.contextUri = contextUri
        wanted = true
        playing = true
        ending = false
        loads++
        since = 0
        place(positionMs)
    }

    fun play() {
        wanted = true
        changed()
        send("play") { engine.play() }
    }

    fun pause() {
        wanted = false
        changed()
        send("pause") { engine.pause() }
    }

    /** The song is over for everyone but the ear: its last seconds go on until [stop]. */
    fun leave() {
        uri = null
        playing = false
        loads++
    }

    fun stop() {
        leave()
        ending = false
        send("stop") { engine.stop() }
    }

    fun seek(positionMs: Long) {
        since = ear?.last() ?: 0
        place(positionMs)
        send("seek") { engine.seek(positionMs) }
    }

    /**
     * The engine was built again (the network went and came back) and its new
     * player has nothing: the song goes on in it from where it had got to.
     */
    fun rebuilt() {
        val uri = uri ?: return
        load(uri, wanted, position(), contextUri)
    }

    /**
     * Where the song is now, as heard. The engine's own word is of what it has
     * decoded, half a second or more before the ear.
     */
    fun position(): Long {
        val ear = ear ?: return reckoned()
        val uri = uri ?: return positionMs
        return ear.place(uri, since) ?: positionMs
    }

    private fun reckoned(): Long =
        if (playing) positionMs + ((now() - positionAt).coerceAtLeast(0) * rate()).toLong() else positionMs

    /** The engine's word, from its own thread. */
    fun onEngine(type: String, about: String, positionMs: Long) = post { word(type, about, positionMs) }

    private fun word(type: String, about: String, positionMs: Long) {
        if (about.isEmpty() || about != uri) return
        when (type) {
            "playing" -> {
                playing = true
                place(positionMs)
            }
            "paused" -> {
                playing = false
                place(positionMs)
            }
            // Said with no place of its own: where the song had got to.
            "stopped" -> {
                place(position())
                playing = false
            }
            "position", "seeked", "position_correction" -> if (ear == null) place(positionMs)
            "end_of_track" -> {
                ending = playing
                playing = false
                heard(Turns.Event.FileEnded(about))
            }
            "unavailable" -> failed(about)
            else -> return
        }
        changed()
    }

    private fun failed(about: String) {
        playing = false
        heard(Turns.Event.FileFailed(about))
    }

    private fun place(at: Long) {
        positionMs = at.coerceAtLeast(0)
        positionAt = now()
    }

    private fun send(what: String, failed: () -> Unit = {}, command: () -> Unit) {
        line.execute {
            runCatching(command).onFailure {
                android.util.Log.w("FileVoice", "$what did not reach the engine: ${it.message}")
                post(failed)
            }
        }
    }

    companion object {
        /** What the engine says about playing, all of it this voice's while there is one. */
        val WORDS = setOf(
            "playing", "paused", "position", "seeked", "position_correction",
            "end_of_track", "unavailable", "loading", "stopped", "progress",
        )

        /** The voice in use: the engine has one listener, and it passes these on. */
        @Volatile
        var current: FileVoice? = null
    }
}

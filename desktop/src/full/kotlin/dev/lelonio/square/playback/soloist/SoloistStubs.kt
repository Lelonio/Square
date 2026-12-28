package dev.lelonio.square.playback.soloist

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Soloist is a program Spotify builds for Android's processors; the desktop plays
// through librespot, so here it is never available.

object SoloistRuntime {
    fun isSupported(context: Context) = false
    fun binary(context: Context) = java.io.File(context.filesDir, "soloist")
    fun key(context: Context) = ""
    fun setKey(context: Context, key: String) = Unit
}

object SoloistDownload {
    sealed interface Progress {
        data object Idle : Progress
        data class Running(val fraction: Float?) : Progress
        data class Failed(val message: String) : Progress
        data object Done : Progress
    }

    val progress: StateFlow<Progress> = MutableStateFlow(Progress.Idle)
    suspend fun fetch(context: Context, force: Boolean = false) = false
}

object SoloistEngine {
    data class Song(val uri: String)
    data class QueueEntry(val song: Song)
    data class Anchor(val positionMs: Long) {
        fun now(): Long = positionMs
    }

    data class State(
        val running: Boolean = false,
        val loggedIn: Boolean = false,
        val active: Boolean = false,
        val uri: String? = null,
        val contextUri: String? = null,
        val anchor: Anchor? = null,
        val song: Song? = null,
        val upcoming: List<QueueEntry> = emptyList(),
        val playing: Boolean = false,
    )
    data class Setup(
        val account: String? = null,
        val expiresInDays: Int? = null,
        val error: String? = null,
        val launchFailed: Boolean = false,
    )

    val state: StateFlow<State> = MutableStateFlow(State())
    val setup: StateFlow<Setup> = MutableStateFlow(Setup())
    val failed: StateFlow<String?> = MutableStateFlow(null)
    val deviceId: String? = null
    var listSource: String? = null

    private val off = MutableStateFlow<Boolean?>(false)
    fun enabled(context: Context): StateFlow<Boolean?> = off
    fun wanted(context: Context): StateFlow<Boolean?> = off
    fun isEnabled(context: Context) = false
    fun setEnabled(context: Context, enabled: Boolean) = Unit
    fun signedInAccount(context: Context): String? = null
    fun quality(context: Context) = 5
    fun setQuality(context: Context, level: Int) = Unit
    fun setNormalisation(context: Context, db: Int) = Unit
    fun start(context: Context) = Unit
    fun seek(positionMs: Long) = Unit
    fun stop() = Unit
    fun restart(context: Context) = Unit
    fun dropHandQueueSoon() = Unit
    fun wantShuffle(context: Context, on: Boolean) = Unit
    fun writeDissolves(context: Context) = Unit
    fun playListOn(device: String, uris: List<String>, index: Int, positionMs: Long, source: String? = null) = false
}

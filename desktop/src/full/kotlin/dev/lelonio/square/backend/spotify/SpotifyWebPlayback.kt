package dev.lelonio.square.backend.spotify

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Playback through Spotify's web player, for accounts librespot cannot unlock; Android only. */
object SpotifyWebPlayback {
    val accountRefused: SharedFlow<Unit> = MutableSharedFlow()
    fun reportAccountRefused() = Unit
    fun needed(context: android.content.Context) = false
}

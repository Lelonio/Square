package dev.lelonio.square.playback

import androidx.media3.common.MediaMetadata

// The Android service that owns the player, and the car's view of it. The
// desktop window makes its player itself, so there is nothing to connect to.

object PlaybackService {
    fun connect(context: android.content.Context) = Unit
}

class CarArtworkPlayer {
    fun showLine(line: String?) = Unit
}

fun artistOf(metadata: MediaMetadata): String =
    metadata.extras?.getString("artist") ?: metadata.artist?.toString().orEmpty()

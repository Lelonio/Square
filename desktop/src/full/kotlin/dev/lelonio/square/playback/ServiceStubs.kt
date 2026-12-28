package dev.lelonio.square.playback

import androidx.media3.common.MediaMetadata

// The car's view of the player, and a helper that sits beside it on the phone.

class CarArtworkPlayer {
    fun showLine(line: String?) = Unit
}

fun artistOf(metadata: MediaMetadata): String =
    metadata.extras?.getString("artist") ?: metadata.artist?.toString().orEmpty()

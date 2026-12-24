package dev.lelonio.square.playback

import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player

/**
 * Where the song is, straight from the player that knows, for the screens of
 * this same app; see docs/playback-clock.md.
 *
 * What a media controller says between two words of the session's is worked out
 * by the clock from the last of them, seconds old: good enough for a bar, and
 * not for words lit up as they are sung.
 */
object HeardPosition {
    /** The service's player, while there is a service. Main thread only, as the player is. */
    var player: (() -> Player?)? = null

    /** Null while nothing plays on this phone: whoever asks goes by what the controller says. */
    fun now(): Long? {
        val player = player?.invoke() ?: return null
        if (!player.isPlaying || player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) return null
        return player.currentPosition
    }
}

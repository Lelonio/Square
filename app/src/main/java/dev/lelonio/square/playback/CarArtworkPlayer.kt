package dev.lelonio.square.playback

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ForwardingTimeline

/**
 * The player as the media session sees it: the same player, with every cover
 * a [CarArtwork] address instead of a web one (#137).
 *
 * Rewritten here rather than where the songs are made: five players set covers
 * in a dozen places, and this is the one door they all go out through. Covers
 * coming back in (a queue a controller sends) are turned back into web
 * addresses, so the players never hold anything but what they made.
 *
 * Each rewrite is remembered for the object it was made from: the session asks
 * for the same metadata and timeline many times a second, and answering from
 * memory keeps that as cheap as it was.
 */
@UnstableApi
class CarArtworkPlayer(player: Player) : ForwardingPlayer(player) {

    private val items = IdentityMemo<MediaItem, MediaItem>(ITEMS)
    private val metadatas = IdentityMemo<MediaMetadata, MediaMetadata>(METADATAS)
    private val timelines = IdentityMemo<Timeline, Timeline>(TIMELINES)
    private val listeners = java.util.IdentityHashMap<Player.Listener, Player.Listener>()

    // ------------------------------------------------------------- going out

    private fun out(metadata: MediaMetadata): MediaMetadata {
        val uri = metadata.artworkUri ?: return metadata
        if (uri.scheme != "http" && uri.scheme != "https") return metadata
        return metadatas.get(metadata) {
            metadata.buildUpon().setArtworkUri(CarArtwork.toCar(uri)).build()
        }
    }

    private fun out(item: MediaItem?): MediaItem? {
        item ?: return null
        val metadata = out(item.mediaMetadata)
        if (metadata === item.mediaMetadata) return item
        return items.get(item) { item.buildUpon().setMediaMetadata(metadata).build() }
    }

    private fun out(timeline: Timeline): Timeline {
        if (timeline.isEmpty) return timeline
        return timelines.get(timeline) { CarTimeline(timeline) }
    }

    private inner class CarTimeline(timeline: Timeline) : ForwardingTimeline(timeline) {
        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs)
            window.mediaItem = out(window.mediaItem) ?: window.mediaItem
            return window
        }
    }

    override fun getMediaMetadata(): MediaMetadata {
        val playing = super.getMediaMetadata()
        CarArtwork.ahead(playing.artworkUri)
        return lined(out(playing))
    }

    // ------------------------------------------------------- the line sung

    /** The line being sung, shown where the artist is; see LyricLineTicker. */
    @Volatile private var line: String? = null
    private var linedFrom: MediaMetadata? = null
    private var linedWith: String? = null
    private var linedTo: MediaMetadata? = null

    /**
     * [metadata] with the line being sung in place of the artist, who is kept
     * in its extras for the app's own screens (see [artistOf]). The system's
     * media controls, the lock screen and the car show title and artist and
     * nothing else, so that is where a line can go.
     */
    private fun lined(metadata: MediaMetadata): MediaMetadata {
        val now = line ?: return metadata
        synchronized(this) {
            if (linedFrom === metadata && linedWith == now) return linedTo!!
            val extras = android.os.Bundle(metadata.extras ?: android.os.Bundle.EMPTY)
            extras.putString(EXTRA_ARTIST, metadata.artist?.toString())
            val made = metadata.buildUpon().setArtist(now).setExtras(extras).build()
            linedFrom = metadata
            linedWith = now
            linedTo = made
            return made
        }
    }

    /** Shows [text] in place of the artist, or the artist again for null. Main thread. */
    fun showLine(text: String?) {
        if (text == line) return
        line = text
        val metadata = super.getMediaMetadata()
        val events = Player.Events(
            androidx.media3.common.FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).build(),
        )
        val heard = synchronized(listeners) { listeners.values.toList() }
        heard.forEach { it.onMediaMetadataChanged(metadata) }
        heard.forEach { it.onEvents(this, events) }
    }

    override fun getCurrentMediaItem(): MediaItem? = out(super.getCurrentMediaItem())

    override fun getMediaItemAt(index: Int): MediaItem = out(super.getMediaItemAt(index)) ?: super.getMediaItemAt(index)

    override fun getCurrentTimeline(): Timeline = out(super.getCurrentTimeline())

    /**
     * What the session hears from the player, rewritten the same way: it
     * keeps the metadata, song and timeline these callbacks carry, not what
     * the getters above answer.
     */
    //
    // Every callback is passed on by hand. Player.Listener's methods are all
    // Java defaults, and Kotlin's `by` delegation does not forward those: the
    // session heard the three rewritten here and nothing else, so the app's
    // player stayed on pause over music that was playing.
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private inner class CarListener(private val inner: Player.Listener) : Player.Listener {
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            CarArtwork.ahead(mediaMetadata.artworkUri)
            inner.onMediaMetadataChanged(lined(out(mediaMetadata)))
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) =
            inner.onMediaItemTransition(out(mediaItem), reason)

        override fun onTimelineChanged(timeline: Timeline, reason: Int) =
            inner.onTimelineChanged(out(timeline), reason)

        override fun onEvents(player: Player, events: Player.Events) = inner.onEvents(player, events)
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = inner.onTracksChanged(tracks)
        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) =
            inner.onPlaylistMetadataChanged(mediaMetadata)
        override fun onIsLoadingChanged(isLoading: Boolean) = inner.onIsLoadingChanged(isLoading)
        override fun onLoadingChanged(isLoading: Boolean) = inner.onLoadingChanged(isLoading)
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) =
            inner.onAvailableCommandsChanged(availableCommands)
        override fun onTrackSelectionParametersChanged(parameters: androidx.media3.common.TrackSelectionParameters) =
            inner.onTrackSelectionParametersChanged(parameters)
        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) =
            inner.onPlayerStateChanged(playWhenReady, playbackState)
        override fun onPlaybackStateChanged(playbackState: Int) = inner.onPlaybackStateChanged(playbackState)
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
            inner.onPlayWhenReadyChanged(playWhenReady, reason)
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
            inner.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)
        override fun onIsPlayingChanged(isPlaying: Boolean) = inner.onIsPlayingChanged(isPlaying)
        override fun onRepeatModeChanged(repeatMode: Int) = inner.onRepeatModeChanged(repeatMode)
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) =
            inner.onShuffleModeEnabledChanged(shuffleModeEnabled)
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) = inner.onPlayerError(error)
        override fun onPlayerErrorChanged(error: androidx.media3.common.PlaybackException?) =
            inner.onPlayerErrorChanged(error)
        override fun onPositionDiscontinuity(reason: Int) = inner.onPositionDiscontinuity(reason)
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = inner.onPositionDiscontinuity(oldPosition, newPosition, reason)
        override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) =
            inner.onPlaybackParametersChanged(playbackParameters)
        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) =
            inner.onSeekBackIncrementChanged(seekBackIncrementMs)
        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
            inner.onSeekForwardIncrementChanged(seekForwardIncrementMs)
        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) =
            inner.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)
        override fun onAudioSessionIdChanged(audioSessionId: Int) = inner.onAudioSessionIdChanged(audioSessionId)
        override fun onAudioAttributesChanged(audioAttributes: androidx.media3.common.AudioAttributes) =
            inner.onAudioAttributesChanged(audioAttributes)
        override fun onVolumeChanged(volume: Float) = inner.onVolumeChanged(volume)
        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
            inner.onSkipSilenceEnabledChanged(skipSilenceEnabled)
        override fun onDeviceInfoChanged(deviceInfo: androidx.media3.common.DeviceInfo) =
            inner.onDeviceInfoChanged(deviceInfo)
        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) = inner.onDeviceVolumeChanged(volume, muted)
        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) = inner.onVideoSizeChanged(videoSize)
        override fun onSurfaceSizeChanged(width: Int, height: Int) = inner.onSurfaceSizeChanged(width, height)
        override fun onRenderedFirstFrame() = inner.onRenderedFirstFrame()
        override fun onCues(cues: List<androidx.media3.common.text.Cue>) = inner.onCues(cues)
        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) = inner.onCues(cueGroup)
        override fun onMetadata(metadata: androidx.media3.common.Metadata) = inner.onMetadata(metadata)
    }

    override fun addListener(listener: Player.Listener) {
        val wrapped = synchronized(listeners) { listeners.getOrPut(listener) { CarListener(listener) } }
        super.addListener(wrapped)
    }

    override fun removeListener(listener: Player.Listener) {
        val wrapped = synchronized(listeners) { listeners.remove(listener) } ?: return
        super.removeListener(wrapped)
    }

    // ------------------------------------------------------------- coming in

    private fun back(item: MediaItem): MediaItem {
        val uri = item.mediaMetadata.artworkUri ?: return item
        val web = CarArtwork.toWeb(uri)
        if (web === uri) return item
        return item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(web).build())
            .build()
    }

    private fun back(items: List<MediaItem>): List<MediaItem> = items.map(::back)

    override fun setMediaItem(mediaItem: MediaItem) = super.setMediaItem(back(mediaItem))
    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) =
        super.setMediaItem(back(mediaItem), startPositionMs)
    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) =
        super.setMediaItem(back(mediaItem), resetPosition)
    override fun setMediaItems(mediaItems: List<MediaItem>) = super.setMediaItems(back(mediaItems))
    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) =
        super.setMediaItems(back(mediaItems), resetPosition)
    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) =
        super.setMediaItems(back(mediaItems), startIndex, startPositionMs)
    override fun addMediaItem(mediaItem: MediaItem) = super.addMediaItem(back(mediaItem))
    override fun addMediaItem(index: Int, mediaItem: MediaItem) = super.addMediaItem(index, back(mediaItem))
    override fun addMediaItems(mediaItems: List<MediaItem>) = super.addMediaItems(back(mediaItems))
    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) =
        super.addMediaItems(index, back(mediaItems))
    override fun replaceMediaItem(index: Int, mediaItem: MediaItem) =
        super.replaceMediaItem(index, back(mediaItem))
    override fun replaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>) =
        super.replaceMediaItems(fromIndex, toIndex, back(mediaItems))

    /** A small most-recently-used memory, by the very object rather than its value. */
    private class IdentityMemo<K : Any, V : Any>(private val capacity: Int) {
        private class Key(val of: Any) {
            override fun equals(other: Any?) = other is Key && other.of === of
            override fun hashCode() = System.identityHashCode(of)
        }

        private val map = object : LinkedHashMap<Key, V>(capacity, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, V>?) = size > capacity
        }

        fun get(of: K, make: () -> V): V = synchronized(map) {
            map.getOrPut(Key(of), make)
        }
    }

    private companion object {
        /** A queue's worth of songs, as a timeline hands them out one by one. */
        const val ITEMS = 512
        const val METADATAS = 512
        const val TIMELINES = 4
    }
}

/** Where [CarArtworkPlayer] keeps the artist while a line of the song stands in for them. */
const val EXTRA_ARTIST = "dev.lelonio.square.ARTIST"

/** The artist of [metadata], the real one while a sung line stands in their place. */
fun artistOf(metadata: MediaMetadata): String =
    metadata.extras?.getString(EXTRA_ARTIST) ?: metadata.artist?.toString().orEmpty()

/** The player behind the session's, for code that needs to know which one it is. */
@get:androidx.annotation.OptIn(UnstableApi::class)
val Player.unwrapped: Player get() = (this as? CarArtworkPlayer)?.wrappedPlayer ?: this

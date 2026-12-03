package dev.lelonio.square.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Action to take on a media volume change. */
internal enum class ZeroVolumeAction { NONE, PAUSE, RESUME }

/**
 * Tracks media volume transitions and reports when playback should pause at
 * zero volume or automatically resume when volume is raised back up.
 *
 * Pure state machine separated from Android's [AudioManager] so edge cases
 * (duplicate broadcast + content observer notifications, starting while muted,
 * manual pause before lowering volume, raising back up) can be unit tested.
 */
internal class ZeroVolumePauseTracker(initialVolume: Int) {
    private var lastVolume: Int = initialVolume.coerceAtLeast(0)
    private var pausedAtZero: Boolean = lastVolume == 0
    private var autoPaused: Boolean = false

    fun onVolume(
        current: Int,
        reportedPrevious: Int = -1,
        isPlaying: Boolean,
        enabled: Boolean = true,
    ): ZeroVolumeAction {
        val clamped = current.coerceAtLeast(0)
        val wasAboveZero = lastVolume > 0 || reportedPrevious > 0
        lastVolume = clamped
        if (clamped > 0) {
            pausedAtZero = false
            if (autoPaused) {
                autoPaused = false
                if (enabled && !isPlaying) return ZeroVolumeAction.RESUME
            }
            return ZeroVolumeAction.NONE
        }
        if (!pausedAtZero && wasAboveZero) {
            pausedAtZero = true
            if (enabled && isPlaying) {
                autoPaused = true
                return ZeroVolumeAction.PAUSE
            }
        }
        return ZeroVolumeAction.NONE
    }
}

/**
 * Pauses playback when the media volume is lowered all the way to zero, and
 * automatically resumes it when the volume is turned back up.
 *
 * Watches both the system volume/mute broadcasts and [Settings.System] because
 * different Android OEMs and Bluetooth absolute-volume paths differ in which
 * signal they emit first. Runs on the main thread alongside the player.
 */
class ZeroVolumePauseController(
    context: Context,
    private val onPause: () -> Unit,
    private val onResume: () -> Unit,
    private val isPlaying: () -> Boolean,
    private val enabled: () -> Boolean = { true },
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tracker = ZeroVolumePauseTracker(currentMusicVolume())
    private var released = false

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (released) return
            when (intent?.action) {
                VOLUME_CHANGED_ACTION -> {
                    val stream = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
                    if (stream != AudioManager.STREAM_MUSIC) return
                    val current = intent.getIntExtra(EXTRA_VOLUME_STREAM_VALUE, currentMusicVolume())
                    val previous = intent.getIntExtra(EXTRA_PREV_VOLUME_STREAM_VALUE, -1)
                    handleVolume(current, previous)
                }
                STREAM_MUTE_CHANGED_ACTION -> {
                    val stream = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
                    if (stream != AudioManager.STREAM_MUSIC) return
                    handleVolume(currentMusicVolume())
                }
            }
        }
    }

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (released) return
            handleVolume(currentMusicVolume())
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(VOLUME_CHANGED_ACTION)
            addAction(STREAM_MUTE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(
            appContext,
            volumeReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        runCatching {
            appContext.contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                settingsObserver,
            )
        }
    }

    private fun currentMusicVolume(): Int {
        val manager = audioManager ?: return 1
        if (manager.isStreamMute(AudioManager.STREAM_MUSIC)) return 0
        return manager.getStreamVolume(AudioManager.STREAM_MUSIC)
    }

    private fun handleVolume(current: Int, reportedPrevious: Int = -1) {
        when (
            tracker.onVolume(
                current = current,
                reportedPrevious = reportedPrevious,
                isPlaying = isPlaying(),
                enabled = enabled(),
            )
        ) {
            ZeroVolumeAction.PAUSE -> {
                android.util.Log.i(TAG, "media volume lowered to 0: paused")
                onPause()
            }
            ZeroVolumeAction.RESUME -> {
                android.util.Log.i(TAG, "media volume raised above 0: resumed")
                onResume()
            }
            ZeroVolumeAction.NONE -> Unit
        }
    }

    /** Call from the service's onDestroy. */
    fun release() {
        if (released) return
        released = true
        runCatching { appContext.unregisterReceiver(volumeReceiver) }
        runCatching { appContext.contentResolver.unregisterContentObserver(settingsObserver) }
    }

    private companion object {
        const val TAG = "SquareVolume"
        const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
        const val STREAM_MUTE_CHANGED_ACTION = "android.media.STREAM_MUTE_CHANGED_ACTION"
        const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val EXTRA_VOLUME_STREAM_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
        const val EXTRA_PREV_VOLUME_STREAM_VALUE = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE"
    }
}

package dev.lelonio.square.data

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.lelonio.square.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * What an import is doing, in the shade, and what lets it finish with the app
 * out of sight: without a service in the foreground the process is frozen soon
 * after, half way through a file. The work itself is [SpotifyUploads]'.
 */
class UploadService : android.app.Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        // May be refused, as for the downloads; the import goes on for as long
        // as the app is in sight, and the bubble says how.
        val started = runCatching {
            ServiceCompat.startForeground(
                this,
                RUNNING_ID,
                running(SpotifyUploads.progress.value),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        }
        if (started.isFailure) {
            android.util.Log.w(TAG, "not allowed in the foreground: ${started.exceptionOrNull()}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!watching) {
            watching = true
            scope.launch {
                SpotifyUploads.progress.collectLatest { progress ->
                    when {
                        progress == null -> stop()
                        progress.over -> {
                            if (!inSight()) post(OVER_ID, over(progress))
                            stop()
                        }
                        else -> post(RUNNING_ID, running(progress))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun stop() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** The day's allowance for work in the background is used up (Android 15): out within seconds, or it is a crash. */
    override fun onTimeout(startId: Int, fgsType: Int) = stop()

    override fun onDestroy() {
        scope.cancel()
        manager()?.cancel(RUNNING_ID)
        super.onDestroy()
    }

    /** Whether the app is on screen, where the bubble has said it already. */
    private fun inSight(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun post(id: Int, notification: Notification) {
        // Without the permission there is no notification, and the import is none the worse for it.
        runCatching { manager()?.notify(id, notification) }
    }

    private fun running(progress: SpotifyUploads.Progress?): Notification = base()
        .setContentTitle(progress?.title?.takeIf { it.isNotBlank() } ?: getString(R.string.upload_channel))
        .setContentText(progress?.says(this) ?: getString(R.string.upload_stage_prepare))
        .setProgress(100, ((progress?.sent ?: 0f) * 100).toInt(), progress?.sent == null)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .build()

    private fun over(progress: SpotifyUploads.Progress): Notification = base()
        .setContentTitle(getString(R.string.upload_channel))
        .setContentText(progress.says(this))
        .setAutoCancel(true)
        .build()

    private fun base() = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setSilent(true)
        .setContentIntent(
            packageManager.getLaunchIntentForPackage(packageName)?.let {
                PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
            },
        )

    private fun manager() = getSystemService(NotificationManager::class.java)

    private fun createChannel() {
        manager()?.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.upload_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
    }

    companion object {
        private const val TAG = "SpotifyUploads"
        private const val CHANNEL = "uploads"
        private const val RUNNING_ID = 46
        private const val OVER_ID = 47

        fun start(context: Context) {
            runCatching { androidx.core.content.ContextCompat.startForegroundService(context, Intent(context, UploadService::class.java)) }
                .onFailure { android.util.Log.w(TAG, "no service for the import: $it") }
        }
    }
}

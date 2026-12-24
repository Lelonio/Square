package dev.lelonio.square.download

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
import dev.lelonio.square.SquareApplication
import dev.lelonio.square.playback.PlaybackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps the download queue alive and says what it is doing.
 *
 * Separate from [PlaybackService] because the two have different lifetimes: a
 * playlist can be downloading with nothing playing, and music can play with
 * nothing left to download. Sharing one service would have meant either
 * notification saying the wrong thing, and a queue that died whenever the
 * listener stopped the music.
 *
 * It does need the engine, though — the audio comes down a librespot session —
 * so starting this also asks [PlaybackService] to connect. The engine belongs
 * to the process rather than to either service, so whichever asks first gets it
 * and the other simply finds it there.
 */
class DownloadService : android.app.Service() {

    private val container get() = application as SquareApplication
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            container.downloadQueue.stop()
            stop()
            return START_NOT_STICKY
        }

        // Up front and unconditionally: Android gives a service started into
        // the foreground a few seconds to say so, and the queue's first answer
        // may take longer than that if it has to wait for a session.
        //
        // Allowed to be refused. Android 15 gives downloads six hours a day in
        // the background, and a service brought back by START_STICKY after
        // that was refused the foreground and took the app down with it
        // (#110). Refused, it stops; the queue picks up from the store when
        // the app is next opened.
        val started = runCatching { goForeground(container.downloadQueue.status.value) }
        if (started.isFailure) {
            android.util.Log.w(TAG, "not allowed in the foreground: ${started.exceptionOrNull()}")
            foreground = false
            stopSelf()
            return START_NOT_STICKY
        }

        // The audio comes down the librespot session, so there has to be one.
        // Harmless when there already is: the service guards its own repeated
        // connects.
        PlaybackService.connect(this)

        container.downloadQueue.wake()
        watch()
        // Re-created after a kill, the queue works out what it still owes from
        // the store; there is nothing in the intent worth keeping.
        return START_STICKY
    }

    private fun watch() {
        if (watcher?.isActive == true) return
        watcher = scope.launch {
            container.downloadQueue.status.collectLatest { status ->
                if (!status.running) {
                    if (container.downloadQueue.stoppedForAccount) notifyRefused()
                    stop()
                    return@collectLatest
                }
                notify(status)
            }
        }
    }

    private fun stop() {
        watcher?.cancel()
        watcher = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foreground = false
        stopSelf()
    }

    /**
     * The day's allowance for background downloads is used up (Android 15).
     *
     * Stopped here, as Android asks: a service still in the foreground a few
     * seconds after this is treated as a crash.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        android.util.Log.w(TAG, "background time used up: stopping")
        container.downloadQueue.stop()
        stop()
    }

    override fun onDestroy() {
        scope.cancel()
        // The progress one goes with the service, whatever ended it: one left
        // behind sat in the shade for good, "Finishing covers and lyrics" over
        // a queue that was no longer running.
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    // --------------------------------------------------------- the notification

    private fun goForeground(status: DownloadQueue.Status) {
        if (foreground) return
        foreground = true
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            build(status),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    private fun notify(status: DownloadQueue.Status) {
        // Out of the foreground the service is on its way out, and a post now
        // would outlive it.
        if (!foreground) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        // Posting is allowed to fail: without the notification permission there
        // is no notification, and the download is none the worse for it.
        runCatching { manager.notify(NOTIFICATION_ID, build(status)) }
    }

    /**
     * Why the downloads stopped, left in the shade after the progress one goes.
     *
     * Spotify refuses this account the keys a download needs (see
     * DownloadQueue.stoppedForAccount). Without this the queue simply ended, and
     * the songs sat at 0% with nothing saying why.
     */
    private fun notifyRefused() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val text = getString(R.string.download_refused_account)
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.download_refused_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSilent(true)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .build()
        runCatching { manager.notify(REFUSED_NOTIFICATION_ID, notification) }
    }

    private fun build(status: DownloadQueue.Status): Notification {
        val percent = if (status.total > 0) {
            ((status.done.toFloat() / status.total) * 100).toInt().coerceIn(0, 100)
        } else 0
        val countText = getString(R.string.download_progress_count, status.done, status.total)
        val progressText = "$countText ($percent%)"

        val text = when {
            status.waiting == DownloadQueue.Waiting.WIFI ->
                getString(R.string.download_waiting_wifi)
            status.waiting == DownloadQueue.Waiting.NETWORK ->
                getString(R.string.download_waiting_network)
            status.waiting == DownloadQueue.Waiting.ENGINE ->
                getString(R.string.download_waiting_engine)
            // The music is all here; what is left is what goes beside it.
            status.extras -> getString(R.string.download_extras)
            !status.currentTitle.isNullOrBlank() -> "${status.currentTitle} · $progressText"
            else -> progressText
        }

        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, DownloadService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.downloading))
            .setContentText(text)
            // Indeterminate while waiting: a bar frozen at 30% reads as a stuck
            // download, and the reason is in the text right beside it.
            .setProgress(
                status.total.coerceAtLeast(1),
                status.done,
                status.waiting != null || status.extras || status.total == 0,
            )
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(0, getString(android.R.string.cancel), stop)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        // Again where it is there already: that is how it gets its name in
        // another language.
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.downloads),
                // Low: this is a progress bar, not news. It should be findable
                // in the shade and never interrupt anything.
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            },
        )
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 42
        private const val REFUSED_NOTIFICATION_ID = 43
        private const val ACTION_STOP = "dev.lelonio.square.action.STOP_DOWNLOADS"
        private const val TAG = "SquareDownloads"

        /**
         * Starts working through whatever the store says is owed.
         *
         * Safe to call whenever that might have changed — adding a playlist,
         * removing one, the app starting. A service already running simply
         * wakes its queue, which was going to ask the store again anyway.
         */
        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }
}

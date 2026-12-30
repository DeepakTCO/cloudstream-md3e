package com.lagradost.cloudstream3.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.player.PlayerSessionCache

/**
 * Lightweight foreground `mediaPlayback` service that elevates CloudStream's process priority
 * while a video player session is open (even when paused in the background with many other apps
 * running). Stops automatically when the user explicitly closes the player, taps Close in the
 * notification, or swipes the app away from Recents.
 */
class PlayerKeepAliveService : Service() {
    companion object {
        private const val CHANNEL_ID = "cloudstream3.player.keepalive"
        private const val CHANNEL_NAME = "Active player"
        private const val NOTIFICATION_ID = 7349

        private const val ACTION_UPDATE = "com.lagradost.cloudstream3.PLAYER_KEEPALIVE_UPDATE"
        private const val ACTION_CLOSE = "com.lagradost.cloudstream3.PLAYER_KEEPALIVE_CLOSE"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_IS_PLAYING = "extra_is_playing"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var onCloseRequested: (() -> Unit)? = null

        fun startOrUpdate(context: Context, title: String, isPlaying: Boolean) {
            try {
                val appContext = context.applicationContext
                val intent = Intent(appContext, PlayerKeepAliveService::class.java).apply {
                    action = ACTION_UPDATE
                    putExtra(EXTRA_TITLE, title.ifBlank { appContext.getString(R.string.app_name) })
                    putExtra(EXTRA_IS_PLAYING, isPlaying)
                }
                if (isRunning) {
                    appContext.startService(intent)
                } else {
                    ContextCompat.startForegroundService(appContext, intent)
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }

        fun stop(context: Context) {
            try {
                if (!isRunning) return
                val appContext = context.applicationContext
                appContext.stopService(Intent(appContext, PlayerKeepAliveService::class.java))
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) {
            val callback = onCloseRequested
            if (callback != null) {
                callback.invoke()
            } else {
                PlayerSessionCache.clear(this)
            }
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
            .ifBlank { getString(R.string.app_name) }
        val isPlaying = intent?.getBooleanExtra(EXTRA_IS_PLAYING, false) ?: false

        try {
            val notification = buildNotification(title, isPlaying)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            logError(t)
            stopSelf()
            return START_NOT_STICKY
        }

        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopForegroundAndSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    private fun stopForegroundAndSelf() {
        isRunning = false
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (t: Throwable) {
            logError(t)
        }
        stopSelf()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps the active video player cached in memory while in the background."
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, isPlaying: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPending = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val closeIntent = Intent(this, PlayerKeepAliveService::class.java).apply {
            action = ACTION_CLOSE
        }
        val closePending = PendingIntent.getService(this, 1, closeIntent, piFlags)

        val status = if (isPlaying) "Playing" else "Paused • Tap to return"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.np_ic_play)
            .setContentTitle(title)
            .setContentText(status)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, "Close", closePending)
            .build()
    }
}

package com.example.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging

/**
 * Centralized native Android notification channels, preferences, FCM topic
 * control, and real download progress/completion/failure notifications.
 * Never contains Firebase Admin / server sending credentials.
 */
object CineVaultNotifications {
    private const val PREFS_NAME = "cinevault_notifications"
    private const val KEY_ANNOUNCEMENTS = "notif_announcements"
    private const val KEY_MOVIEBOX = "notif_moviebox"
    private const val KEY_DOWNLOADS = "notif_downloads"
    private const val KEY_PLAYBACK = "notif_playback"

    const val TOPIC_ANNOUNCEMENTS = "cinevault_announcements"

    const val CHANNEL_ANNOUNCEMENTS = "cinevault_announcements"
    const val CHANNEL_MOVIEBOX = "cinevault_moviebox"
    const val CHANNEL_DOWNLOADS = "cinevault_downloads"
    const val CHANNEL_PLAYBACK = "cinevault_playback"

    private const val ANNOUNCEMENT_NOTIF_BASE = 7100
    private const val MOVIEBOX_NOTIF_ID = 7201
    private const val DOWNLOAD_NOTIF_BASE = 40000

    private var prefs: SharedPreferences? = null

    var announcementsEnabled by mutableStateOf(true)
        private set
    var movieBoxEnabled by mutableStateOf(false)
        private set
    var downloadsEnabled by mutableStateOf(true)
        private set
    var playbackEnabled by mutableStateOf(true)
        private set

    fun initialize(context: Context) {
        val appCtx = context.applicationContext
        val p = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        announcementsEnabled = p.getBoolean(KEY_ANNOUNCEMENTS, true)
        movieBoxEnabled = p.getBoolean(KEY_MOVIEBOX, false)
        downloadsEnabled = p.getBoolean(KEY_DOWNLOADS, true)
        playbackEnabled = p.getBoolean(KEY_PLAYBACK, true)

        ensureChannels(appCtx)
        syncAnnouncementSubscription(appCtx, announcementsEnabled)
        if (movieBoxEnabled) {
            MovieBoxNotificationWorker.schedule(appCtx)
        } else {
            MovieBoxNotificationWorker.cancel(appCtx)
        }
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channels = listOf(
            NotificationChannel(
                CHANNEL_ANNOUNCEMENTS,
                "AniKuroi Announcements",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Developer announcements, updates, maintenance notices and seasonal greetings"
            },
            NotificationChannel(
                CHANNEL_MOVIEBOX,
                "MovieBox Releases",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Optional release notifications from MovieBox"
            },
            NotificationChannel(
                CHANNEL_DOWNLOADS,
                "Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Download progress, completion and failure updates"
            },
            NotificationChannel(
                CHANNEL_PLAYBACK,
                "Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Media playback controls and casting status"
            }
        )
        channels.forEach { manager.createNotificationChannel(it) }
    }

    fun hasPostPermission(context: Context): Boolean {
        val appEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (!appEnabled) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun openAppNotificationSettings(context: Context) {
        runCatching {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
            }.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun isFirebaseConfigured(context: Context): Boolean =
        runCatching { FirebaseApp.getApps(context.applicationContext).isNotEmpty() }.getOrDefault(false)

    fun updateAnnouncementsEnabled(context: Context, enabled: Boolean) {
        announcementsEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_ANNOUNCEMENTS, enabled)?.apply()
        syncAnnouncementSubscription(context.applicationContext, enabled)
    }

    fun updateMovieBoxEnabled(context: Context, enabled: Boolean) {
        movieBoxEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_MOVIEBOX, enabled)?.apply()
        if (enabled) MovieBoxNotificationWorker.schedule(context.applicationContext)
        else MovieBoxNotificationWorker.cancel(context.applicationContext)
    }

    fun updateDownloadsEnabled(enabled: Boolean) {
        downloadsEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_DOWNLOADS, enabled)?.apply()
    }

    fun updatePlaybackEnabled(enabled: Boolean) {
        playbackEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_PLAYBACK, enabled)?.apply()
    }

    private fun syncAnnouncementSubscription(context: Context, enabled: Boolean) {
        if (!isFirebaseConfigured(context)) return
        runCatching {
            val messaging = FirebaseMessaging.getInstance()
            if (enabled) messaging.subscribeToTopic(TOPIC_ANNOUNCEMENTS)
            else messaging.unsubscribeFromTopic(TOPIC_ANNOUNCEMENTS)
        }
    }

    private fun openAppPendingIntent(context: Context, requestCode: Int, targetTab: String? = null): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (targetTab != null) putExtra("open_tab", targetTab)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun showAnnouncement(context: Context, title: String, body: String) {
        if (!announcementsEnabled || !hasPostPermission(context)) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ANNOUNCEMENTS)
            .setSmallIcon(R.drawable.ic_cv_monochrome)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent(context, ANNOUNCEMENT_NOTIF_BASE))
            .build()
        runCatching {
            NotificationManagerCompat.from(context)
                .notify((System.currentTimeMillis() and 0x7FFF).toInt() + ANNOUNCEMENT_NOTIF_BASE, notification)
        }
    }

    fun showMovieBoxRelease(context: Context, title: String, message: String) {
        if (!movieBoxEnabled || !hasPostPermission(context)) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_MOVIEBOX)
            .setSmallIcon(R.drawable.ic_cv_monochrome)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent(context, MOVIEBOX_NOTIF_ID))
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(MOVIEBOX_NOTIF_ID, notification)
        }
    }

    fun showDownloadProgress(
        context: Context,
        jobId: Int,
        title: String,
        percent: Int,
        detail: String = "Downloading"
    ) {
        if (!downloadsEnabled || !hasPostPermission(context)) return
        ensureChannels(context)
        val indeterminate = percent !in 0..100
        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_cv_monochrome)
            .setContentTitle(title)
            .setContentText(if (indeterminate) detail else "$detail · $percent%")
            .setProgress(100, percent.coerceIn(0, 100), indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent(context, DOWNLOAD_NOTIF_BASE + jobId, "download"))
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(DOWNLOAD_NOTIF_BASE + jobId, notification)
        }
    }

    fun showDownloadCompleted(context: Context, jobId: Int, title: String, detail: String = "Saved for offline playback") {
        if (!downloadsEnabled || !hasPostPermission(context)) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_cv_monochrome)
            .setContentTitle(title)
            .setContentText(detail)
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(openAppPendingIntent(context, DOWNLOAD_NOTIF_BASE + jobId, "download"))
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(DOWNLOAD_NOTIF_BASE + jobId, notification)
        }
    }

    fun showDownloadFailed(context: Context, jobId: Int, title: String, error: String) {
        if (!downloadsEnabled || !hasPostPermission(context)) return
        ensureChannels(context)
        val message = error.ifBlank { "Download failed" }
        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_cv_monochrome)
            .setContentTitle("Failed: $title")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(openAppPendingIntent(context, DOWNLOAD_NOTIF_BASE + jobId, "download"))
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(DOWNLOAD_NOTIF_BASE + jobId, notification)
        }
    }

    fun cancelDownloadNotification(context: Context, jobId: Int) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(DOWNLOAD_NOTIF_BASE + jobId)
        }
    }

    // --- One unified ongoing notification for the whole music download batch (§0.13 / A38) ---

    const val ACTION_MUSIC_DL_PAUSE_ALL = "com.example.cinevault.action.MUSIC_DL_PAUSE_ALL"
    const val ACTION_MUSIC_DL_RESUME_ALL = "com.example.cinevault.action.MUSIC_DL_RESUME_ALL"
    const val ACTION_MUSIC_DL_RETRY_FAILED = "com.example.cinevault.action.MUSIC_DL_RETRY_FAILED"
    private const val MUSIC_BATCH_NOTIF_ID = 52000

    private fun musicActionPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            Intent(context, MainActivity::class.java).apply {
                this.action = action
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun showMusicBatchProgress(
        context: Context,
        active: Int,
        queued: Int,
        paused: Int,
        completed: Int,
        failed: Int,
        percent: Int
    ) {
        if (!downloadsEnabled || !hasPostPermission(context)) return
        ensureChannels(context)
        val parts = buildList {
            if (active > 0) add("$active downloading")
            if (queued > 0 && queued != active) add("$queued queued")
            if (paused > 0) add("$paused paused")
            if (completed > 0) add("$completed done")
            if (failed > 0) add("$failed failed")
        }
        val indeterminate = percent !in 0..100
        val builder = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_cv_monochrome)
            .setContentTitle("CineMusic downloads")
            .setContentText(parts.joinToString(" · " ).ifBlank { "Preparing downloads" })
            .setProgress(100, percent.coerceIn(0, 100), indeterminate || active == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppPendingIntent(context, MUSIC_BATCH_NOTIF_ID, "download"))
        if (active > 0) {
            builder.addAction(0, "Pause all", musicActionPendingIntent(context, ACTION_MUSIC_DL_PAUSE_ALL, 52001))
        } else if (paused > 0) {
            builder.addAction(0, "Resume all", musicActionPendingIntent(context, ACTION_MUSIC_DL_RESUME_ALL, 52002))
        }
        runCatching {
            NotificationManagerCompat.from(context).notify(MUSIC_BATCH_NOTIF_ID, builder.build())
        }
    }

    fun showMusicBatchComplete(context: Context, count: Int) {
        if (!downloadsEnabled || !hasPostPermission(context)) return
        ensureChannels(context)
        val plural = if (count == 1) "song" else "songs"
        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_cv_monochrome)
            .setContentTitle("Music downloads complete")
            .setContentText("$count $plural saved offline")
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(openAppPendingIntent(context, MUSIC_BATCH_NOTIF_ID, "download"))
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(MUSIC_BATCH_NOTIF_ID, notification)
        }
    }

    fun showMusicBatchFailed(context: Context, failedCount: Int) {
        if (!downloadsEnabled || !hasPostPermission(context)) return
        ensureChannels(context)
        val plural = if (failedCount == 1) "download" else "downloads"
        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_cv_monochrome)
            .setContentTitle("$failedCount music $plural failed")
            .setContentText("Tap Retry failed to try again")
            .setAutoCancel(true)
            .setOngoing(false)
            .addAction(0, "Retry failed", musicActionPendingIntent(context, ACTION_MUSIC_DL_RETRY_FAILED, 52003))
            .setContentIntent(openAppPendingIntent(context, MUSIC_BATCH_NOTIF_ID, "download"))
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(MUSIC_BATCH_NOTIF_ID, notification)
        }
    }

    fun cancelMusicBatch(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(MUSIC_BATCH_NOTIF_ID)
        }
    }
}

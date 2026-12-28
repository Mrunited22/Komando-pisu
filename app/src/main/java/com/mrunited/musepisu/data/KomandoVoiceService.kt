package com.mrunited.musepisu.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.mrunited.musepisu.KomandoActivity
import com.mrunited.musepisu.R

/**
 * Mode headset/background: layanan foreground + notifikasi tetap +
 * MediaSession supaya tombol headset bisa toggle mikrofon.
 * Mikrofon TIDAK pernah menyala sendiri: hanya sesudah bos menekan
 * tombol headset/notifikasi/widget/tombol besar di aplikasi.
 */
class KomandoVoiceService : Service() {
    private var mediaSession: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // NotificationChannel API 26+, minSdk 24: wajib dijaga
        // (lint NewApi + crash di Android 7).
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL, "KomandoPisu Headset",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        mediaSession = MediaSession(this, "KomandoPisu").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val event = if (Build.VERSION.SDK_INT >= 33) {
                        mediaButtonIntent.getParcelableExtra(
                            Intent.EXTRA_KEY_EVENT, KeyEvent::class.java
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (event?.action == KeyEvent.ACTION_DOWN &&
                        (event.keyCode == KeyEvent.KEYCODE_HEADSETHOOK ||
                            event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    ) {
                        toggleMic()
                        return true
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            })
            setPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .setActions(PlaybackState.ACTION_PLAY_PAUSE)
                    .build()
            )
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val openIntent = PendingIntent.getActivity(
            this, 1,
            Intent(this, KomandoActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val micIntent = PendingIntent.getActivity(
            this, 2,
            Intent(this, KomandoActivity::class.java)
                .putExtra(KomandoActivity.EXTRA_TOGGLE_MIC, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 3,
            Intent(this, KomandoVoiceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("KomandoPisu siap perintah")
            .setContentText("Tekan tombol headset atau Perintah untuk ngomong")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_btn_speak_now, "Perintah", micIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Matikan", stopIntent)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIF_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
        return START_STICKY
    }

    private fun toggleMic() {
        sendBroadcast(Intent(ACTION_TOGGLE_MIC).setPackage(packageName))
        // Jika activity belum hidup, buka supaya perintah tetap diterima.
        startActivity(
            Intent(this, KomandoActivity::class.java)
                .putExtra(KomandoActivity.EXTRA_TOGGLE_MIC, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }

    override fun onDestroy() {
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "komandopisu_headset"
        private const val NOTIF_ID = 5501
        const val ACTION_TOGGLE_MIC = "com.mrunited.komandopisu.TOGGLE_MIC"
        private const val ACTION_STOP = "com.mrunited.komandopisu.STOP_SERVICE"

        fun start(context: Context) {
            val intent = Intent(context, KomandoVoiceService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, KomandoVoiceService::class.java))
        }
    }
}

class KomandoWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        manager: AppWidgetManager,
        ids: IntArray
    ) {
        ids.forEach { id ->
            val views = RemoteViews(context.packageName, R.layout.komando_widget)
            val intent = PendingIntent.getActivity(
                context, id,
                Intent(context, KomandoActivity::class.java)
                    .putExtra(KomandoActivity.EXTRA_TOGGLE_MIC, true)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    ),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_mic, intent)
            manager.updateAppWidget(id, views)
        }
    }
}

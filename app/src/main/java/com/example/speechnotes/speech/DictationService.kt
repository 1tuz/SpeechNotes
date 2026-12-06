package com.example.speechnotes.speech

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.app.Service
import androidx.core.app.ServiceCompat
import com.example.speechnotes.R

/**
 * Keeps the process alive while a dictation runs, so the recording continues with the app in the
 * background (Android stops microphone capture of a background app that has no microphone
 * foreground service). The engine itself stays owned by the activity; this service only holds the
 * ongoing notification ([DictationNotifications] builds it from system templates) and forwards
 * its two standard actions to the live recording through [DictationControls].
 */
class DictationService : Service() {
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            DictationNotifications.ACTION_PAUSE -> main.post { DictationControls.onPause?.invoke() }
            DictationNotifications.ACTION_RESUME -> main.post { DictationControls.onResume?.invoke() }
            DictationNotifications.ACTION_SAVE -> main.post { DictationControls.onSaveStop?.invoke() }
        }
        val notification = DictationNotifications.build(this)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else 0
        ServiceCompat.startForeground(this, DictationNotifications.NOTIFICATION_ID, notification, type)
        return START_NOT_STICKY
    }

    companion object {
        fun start(context: Context) {
            context.startForegroundService(Intent(context, DictationService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DictationService::class.java))
        }
    }
}

/**
 * The notification actions run while the app is backgrounded, and the engine is owned by the
 * still-alive activity; it registers these callbacks when the recording starts and clears them
 * when the note is saved or discarded.
 */
object DictationControls {
    @Volatile var onPause: (() -> Unit)? = null
    @Volatile var onResume: (() -> Unit)? = null
    @Volatile var onSaveStop: (() -> Unit)? = null

    fun clear() {
        onPause = null
        onResume = null
        onSaveStop = null
    }
}

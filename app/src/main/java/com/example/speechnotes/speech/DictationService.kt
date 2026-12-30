package com.example.speechnotes.speech

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.app.Service
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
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
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var projectionSession = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            DictationNotifications.ACTION_PAUSE -> main.post { DictationControls.onPause?.invoke() }
            DictationNotifications.ACTION_RESUME -> main.post { DictationControls.onResume?.invoke() }
            DictationNotifications.ACTION_SAVE -> main.post { DictationControls.onSaveStop?.invoke() }
        }
        val notification = DictationNotifications.build(this)
        if (intent?.action == ACTION_PLAYBACK) projectionSession = true
        val type = when {
            projectionSession && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, DictationNotifications.NOTIFICATION_ID, notification, type)
            if (intent?.action == ACTION_PLAYBACK) {
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
                val manager = getSystemService(MediaProjectionManager::class.java)
                val session = data?.let { manager.getMediaProjection(intent.getIntExtra(EXTRA_RESULT, 0), it) }
                    ?: error("Media projection unavailable")
                val callback = object : MediaProjection.Callback() {
                    override fun onStop() {
                        projection = null
                        projectionCallback = null
                        DictationControls.onProjectionStopped?.invoke()
                        stopSelf()
                    }
                }
                session.registerCallback(callback, main)
                projection = session
                projectionCallback = callback
                val ready = onProjectionReady
                onProjectionReady = null
                onProjectionError = null
                if (ready != null) ready(session) else stopSelf()
            }
        } catch (error: Exception) {
            val failed = onProjectionError
            onProjectionReady = null
            onProjectionError = null
            failed?.invoke()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        projection?.let { session ->
            projectionCallback?.let { session.unregisterCallback(it) }
            session.stop()
        }
        projection = null
        projectionCallback = null
        onProjectionReady = null
        onProjectionError = null
        super.onDestroy()
    }

    companion object {
        private const val ACTION_PLAYBACK = "com.example.speechnotes.PLAYBACK_CAPTURE"
        private const val EXTRA_DATA = "projection_data"
        private const val EXTRA_RESULT = "projection_result"
        private var onProjectionReady: ((MediaProjection) -> Unit)? = null
        private var onProjectionError: (() -> Unit)? = null

        fun startPlayback(context: Context, resultCode: Int, data: Intent, ready: (MediaProjection) -> Unit, error: () -> Unit) {
            onProjectionReady = ready
            onProjectionError = error
            try {
                context.startForegroundService(Intent(context, DictationService::class.java)
                    .setAction(ACTION_PLAYBACK).putExtra(EXTRA_RESULT, resultCode).putExtra(EXTRA_DATA, data))
            } catch (failure: Exception) {
                onProjectionReady = null
                onProjectionError = null
                error()
            }
        }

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
    @Volatile var onProjectionStopped: (() -> Unit)? = null

    fun clear() {
        onPause = null
        onResume = null
        onSaveStop = null
        onProjectionStopped = null
    }
}

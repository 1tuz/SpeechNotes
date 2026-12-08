package com.example.speechnotes.speech

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.speechnotes.MainActivity
import com.example.speechnotes.R
import com.example.speechnotes.speech.languages.RecognitionLanguages
import com.example.speechnotes.speech.languages.SpeechLanguageStatus

/**
 * The dictation foreground-service notification, built only from standard system templates:
 * the compact view shows the microphone icon and the running timer (system chronometer), the
 * expanded view is BigTextStyle with the recording status, the detected language and the last
 * finalized sentences. Transcript content stays private on the lock screen, updates are silent,
 * and no RemoteViews, custom buttons or media-player styling are involved.
 *
 * On Android 16+ (Live Updates, rendered by Samsung One UI as the status chip) a promoted
 * ongoing notification is requested only while the app is minimized during a live recording;
 * older releases fall back to the regular ongoing notification.
 */
object DictationNotifications {
    const val CHANNEL_ID = "dictation"
    const val NOTIFICATION_ID = 41

    // Service intents: state pushes carry no action, control intents carry one of these.
    const val ACTION_PAUSE = "com.example.speechnotes.action.DICTATION_PAUSE"
    const val ACTION_RESUME = "com.example.speechnotes.action.DICTATION_RESUME"
    const val ACTION_SAVE = "com.example.speechnotes.action.DICTATION_SAVE"

    /** How much of the finalized transcript the expanded notification shows. */
    private const val TAIL_CHARS = 400

    // Latest state, written by the activity right before [refresh]; read on every rebuild.
    @Volatile var liveUpdateRequested = false
        private set
    @Volatile var paused = false
        private set
    @Volatile var languageStatus: SpeechLanguageStatus? = null
        private set
    @Volatile private var chronometerBaseMillis = 0L
    @Volatile private var transcriptTail = ""

    /** Clears per-recording state before a new session starts. */
    fun reset() {
        liveUpdateRequested = false
        paused = false
        languageStatus = null
        chronometerBaseMillis = 0L
        transcriptTail = ""
    }

    /** Records the speech-language verdict shown next to the recording status; resolved per locale. */
    fun setLanguageStatus(status: SpeechLanguageStatus) {
        languageStatus = status
    }

    /**
     * Chronometer base: the wall-clock moment the timer reads zero, shifted forward by every
     * paused stretch, so it matches the timer on the recording screen.
     */
    fun setRecordingClock(startedAtWallMillis: Long, pausedTotalMillis: Long, isPaused: Boolean) {
        paused = isPaused
        chronometerBaseMillis = startedAtWallMillis + pausedTotalMillis
    }

    fun setTranscriptTail(committedText: String, partialText: String = "") {
        transcriptTail = transcriptTailFor(committedText, partialText, TAIL_CHARS)
    }

    fun setLiveUpdateRequested(context: Context, requested: Boolean) {
        if (liveUpdateRequested == requested) return
        liveUpdateRequested = requested
        refresh(context)
    }

    /** Rebuilds and posts the notification; silent because the channel and flags never alert. */
    fun refresh(context: Context) {
        ensureChannel(context)
        context.getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, build(context))
    }

    /**
     * Ends the notification cycle with the recording: state reset (so a later onStart never
     * re-posts it) and the record removed from the shade even if the service is already gone.
     */
    fun clear(context: Context) {
        reset()
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    fun build(context: Context): Notification {
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        fun control(action: String, requestCode: Int) = PendingIntent.getService(
            context,
            requestCode,
            Intent(context, DictationService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val language = languageStatus?.let { status ->
            when (status) {
                SpeechLanguageStatus.WaitingForSpeech -> context.getString(R.string.lang_waiting)
                SpeechLanguageStatus.Detecting -> context.getString(R.string.lang_detecting)
                SpeechLanguageStatus.Auto -> context.getString(R.string.lang_auto)
                is SpeechLanguageStatus.Detected -> RecognitionLanguages.nativeName(status.tag)
            }
        }
        val status = context.getString(if (paused) R.string.notif_status_paused else R.string.notif_status_dictating)
        val bigText = buildString {
            append(language ?: context.getString(R.string.lang_waiting))
            if (transcriptTail.isNotBlank()) {
                append("\n\n")
                append(transcriptTail)
            }
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shortcut_dictation)
            .setContentTitle(status)
            .setContentText(language ?: context.getString(R.string.notif_status_speech))
            .setContentIntent(open)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            // The transcript is private: the lock screen shows that a notification exists, not its text.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        // Two standard actions: pause/resume (one flipping control) and stop-and-save.
        if (paused) {
            builder.addAction(
                R.drawable.ic_play_24,
                context.getString(R.string.common_continue),
                control(ACTION_RESUME, 3),
            )
        } else {
            builder.addAction(
                R.drawable.ic_pause_24,
                context.getString(R.string.dict_button_pause),
                control(ACTION_PAUSE, 1),
            )
        }
        builder.addAction(
            R.drawable.ic_stop_24,
            context.getString(R.string.common_save),
            control(ACTION_SAVE, 2),
        )
        if (!paused) {
            // The running timer is the system chronometer: no polling, no flicker on updates.
            builder.setUsesChronometer(true).setWhen(chronometerBaseMillis)
        }
        val notification = builder.build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && liveUpdateRequested) {
            // Live Updates on Android 16+ (Samsung One UI renders the promoted ongoing chip).
            // The compat builder resolved on this project predates the API, so the request
            // constant is written directly; it is inlined at compile time and never touched
            // on releases below API 36, which use the regular ongoing notification.
            notification.extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
        }
        return notification
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.notif_channel_dictation), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    description = context.getString(R.string.notif_channel_desc)
                },
            )
        }
    }
}

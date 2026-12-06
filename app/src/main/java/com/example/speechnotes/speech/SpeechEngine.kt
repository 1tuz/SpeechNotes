package com.example.speechnotes.speech

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.example.speechnotes.speech.languages.SpeechLanguageStatus
import com.example.speechnotes.speech.languages.SpeechLanguageTracker
import java.util.Locale
import kotlin.math.max
import kotlin.math.pow

/**
 * Streaming adapter around Android's SpeechRecognizer. It keeps a recognition session alive by
 * starting a new utterance after each final result. All callbacks are delivered on the main thread.
 * The host must request RECORD_AUDIO permission before calling start().
 */
class SpeechEngine(
    context: Context,
    private val listener: Listener,
    private val allowedLanguageTags: List<String> = emptyList(),
) {
    interface Listener {
        /** Interim transcript for the current utterance; it may be replaced by the next callback. */
        fun onPartialResult(text: String)
        /** Final transcript for the completed utterance. */
        fun onFinalResult(text: String)
        /**
         * Stabilized language state of the session. [SpeechLanguageStatus.Detected] arrives only
         * with evidence the engine trusts; Android's unknown-confidence detections never confirm
         * on their own and the neutral auto state covers unsupported recognizers.
         */
        fun onLanguageStatusChanged(status: SpeechLanguageStatus) {}
        /** Called when only the device's configured recognition language can be used. */
        fun onLanguageFallback(languageTag: String) {}
        /** Voice activity state. Recognition service callbacks are primary; RMS is a fallback. */
        fun onVoiceActivityChanged(isSpeech: Boolean) {}
        /** Normalized microphone level from the recognizer, in the range 0..1. */
        fun onAudioLevelChanged(level: Float) {}
        /** Fired when the recognizer reports that it is ready to receive speech. */
        fun onRecordingStarted() {}
        fun onError(errorCode: Int, message: String) {}
    }

    private val appContext = context.applicationContext
    private val logTag = "SpeechNotesSpeech"
    private val main = Handler(Looper.getMainLooper())
    // Recognition callbacks all arrive on the main thread, so the tracker needs no locking.
    private val languageTracker = SpeechLanguageTracker()
    private var postedLanguageStatus: SpeechLanguageStatus? = null
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var released = false
    private var restartDelayMs = 250L
    private var preferOnDevice = true
    private var languageFeaturesEnabled = true
    private var languageFallbackAttempted = false
    private var transientRetryCount = 0
    private var rmsAverage = 0f

    private companion object {
        const val MAX_TRANSIENT_RETRIES = 4
    }
    private var rmsSpeech = false
    private var rmsSilenceCount = 0
    private var paused = false

    private val restartRunnable = Runnable { startUtterance() }

    /** Start or resume continuous dictation. Safe to call repeatedly. */
    fun start() = onMain {
        if (released || active) return@onMain
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            listener.onError(SpeechRecognizer.ERROR_CLIENT, "No speech recognition service is available")
            return@onMain
        }
        active = true
        paused = false
        restartDelayMs = 250L
        preferOnDevice = true
        languageFeaturesEnabled = true
        languageFallbackAttempted = false
        transientRetryCount = 0
        languageTracker.reset()
        postedLanguageStatus = null
        reportLanguageStatus()
        startUtterance()
    }

    /** Stop dictation and discard the current unfinished utterance. */
    fun stop() = onMain {
        active = false
        main.removeCallbacks(restartRunnable)
        recognizer?.cancel()
        resetVoiceActivity()
    }

    /**
     * Drop microphone input until [resume] while the dictation session stays active. The utterance
     * being spoken is finalized first, so its text is not lost.
     */
    fun pause() = onMain {
        if (!active) return@onMain
        paused = true
        main.removeCallbacks(restartRunnable)
        resetVoiceActivity()
        try {
            recognizer?.stopListening()
        } catch (_: RuntimeException) {
            // The service already ended this utterance.
        }
    }

    fun resume() = onMain {
        if (!active || !paused) return@onMain
        paused = false
        startUtterance()
    }

    /** Permanently release this engine. Construct a new instance to use it again. */
    fun release() = onMain {
        if (released) return@onMain
        active = false
        released = true
        main.removeCallbacks(restartRunnable)
        recognizer?.destroy()
        recognizer = null
        resetVoiceActivity()
    }

    private fun ensureRecognizer() {
        if (recognizer != null) return
        val useOnDevice = preferOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        recognizer = if (useOnDevice) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        } else {
            SpeechRecognizer.createSpeechRecognizer(appContext)
        }.also { it.setRecognitionListener(recognitionListener) }
    }

    private fun startUtterance() {
        if (!active || released || paused) return
        try {
            ensureRecognizer()
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                if (Build.VERSION.SDK_INT >= 34) {
                    if (languageFeaturesEnabled) {
                        putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                        putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH,
                            RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                        if (allowedLanguageTags.isNotEmpty()) {
                            putStringArrayListExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES,
                                ArrayList(allowedLanguageTags),
                            )
                        }
                    }
                } else {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                }
                if (!languageFeaturesEnabled) {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                }
            }
            resetVoiceActivity()
            Log.d(logTag, "startListening onDevice=$preferOnDevice languageFeatures=$languageFeaturesEnabled")
            recognizer?.startListening(intent)
        } catch (e: SecurityException) {
            active = false
            listener.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                e.message ?: "RECORD_AUDIO permission is required")
        } catch (e: RuntimeException) {
            active = false
            recognizer?.destroy()
            recognizer = null
            resetVoiceActivity()
            listener.onError(SpeechRecognizer.ERROR_CLIENT, e.message ?: "Unable to start recognition")
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            Log.d(logTag, "readyForSpeech")
            if (active && !paused) {
                resetVoiceActivity()
                listener.onRecordingStarted()
            }
        }
        override fun onBeginningOfSpeech() {
            Log.d(logTag, "beginningOfSpeech")
            if (active && !paused) setVoiceActivity(true)
        }
        override fun onEndOfSpeech() {
            if (active && !paused) setVoiceActivity(false)
        }
        override fun onRmsChanged(rmsdB: Float) {
            if (!active || paused) return
            // The wave measures linear RMS: the reported decibels are treated as dB re a very
            // quiet room, so 0 dB is full scale and softer input is proportionally lower.
            listener.onAudioLevelChanged(10f.pow((rmsdB - 20f) / 20f))
            // Some services omit begin/end callbacks. Smoothed RMS gives a best-effort VAD signal.
            rmsAverage = if (rmsAverage == 0f) rmsdB else rmsAverage * 0.75f + rmsdB * 0.25f
            if (!rmsSpeech && rmsAverage > 5.5f) {
                rmsSilenceCount = 0
                setVoiceActivity(true)
            } else if (rmsSpeech && rmsAverage < 2.0f) {
                rmsSilenceCount++
                if (rmsSilenceCount >= 5) setVoiceActivity(false)
            } else if (rmsSpeech) {
                rmsSilenceCount = 0
            }
        }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
        override fun onPartialResults(partialResults: Bundle?) {
            Log.d(logTag, "partial length=${bestText(partialResults)?.length ?: 0}")
            if (active && !paused) bestText(partialResults)?.let(listener::onPartialResult)
        }
        override fun onResults(results: Bundle?) {
            Log.d(logTag, "final length=${bestText(results)?.length ?: 0}")
            if (!active || paused) return
            bestText(results)?.let(listener::onFinalResult)
            resetVoiceActivity()
            restartDelayMs = 250L
            transientRetryCount = 0
            scheduleRestart()
        }
        override fun onError(error: Int) {
            Log.d(logTag, "error=$error")
            if (!active || paused) return
            resetVoiceActivity()
            val retryable = error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                error == SpeechRecognizer.ERROR_NETWORK ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED) ||
                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                error == SpeechRecognizer.ERROR_SERVER
            if (retryable) scheduleRestart(error, errorMessage(error))
            else if (error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
            ) {
                fallbackAfterLanguageError(error)
            } else {
                active = false
                val reportedCode = if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    error
                } else {
                    SpeechRecognizer.ERROR_CLIENT
                }
                listener.onError(reportedCode, errorMessage(error))
            }
        }
        override fun onLanguageDetection(results: Bundle) {
            if (!active || paused || Build.VERSION.SDK_INT < 34) return
            val tag = results.getString(SpeechRecognizer.DETECTED_LANGUAGE) ?: return
            val confidence = results.getInt(
                SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL,
                SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_UNKNOWN,
            )
            when (confidence) {
                SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_HIGHLY_CONFIDENT -> languageTracker.lidVerdict(tag, 100)
                SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_CONFIDENT -> languageTracker.lidVerdict(tag, 80)
                else -> languageTracker.unverifiedLanguage(tag)
            }
            reportLanguageStatus()
        }
    }

    private fun bestText(bundle: Bundle?): String? = bundle
        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        ?.firstOrNull()?.trim()?.takeIf(String::isNotEmpty)

    private fun fallbackAfterLanguageError(errorCode: Int) {
        if (!active || released || paused) return
        if (languageFallbackAttempted) {
            active = false
            listener.onError(SpeechRecognizer.ERROR_CLIENT, errorMessage(errorCode))
            return
        }

        // The on-device service or requested language-switch models may be unavailable. Retry once
        // through the system default recognizer without detection/switch constraints.
        languageFallbackAttempted = true
        preferOnDevice = false
        languageFeaturesEnabled = false
        languageTracker.evidenceUnavailable()
        reportLanguageStatus()
        listener.onLanguageFallback(Locale.getDefault().toLanguageTag())
        recognizer?.destroy()
        recognizer = null
        restartDelayMs = 250L
        main.removeCallbacks(restartRunnable)
        main.postDelayed(restartRunnable, restartDelayMs)
    }

    private fun scheduleRestart(errorCode: Int? = null, message: String? = null) {
        if (!active || released || paused) return

        val boundedRetry = errorCode == SpeechRecognizer.ERROR_NETWORK ||
            errorCode == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
            errorCode == SpeechRecognizer.ERROR_SERVER ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && errorCode == SpeechRecognizer.ERROR_SERVER_DISCONNECTED) ||
            errorCode == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
        if (boundedRetry && ++transientRetryCount > MAX_TRANSIENT_RETRIES) {
            active = false
            listener.onError(SpeechRecognizer.ERROR_CLIENT, message ?: errorMessage(errorCode!!))
            return
        }
        if (errorCode != null && message != null) listener.onError(errorCode, message)
        main.removeCallbacks(restartRunnable)
        main.postDelayed(restartRunnable, restartDelayMs)
        restartDelayMs = max(250L, (restartDelayMs * 2).coerceAtMost(4000L))
    }

    private fun setVoiceActivity(isSpeech: Boolean) {
        if (rmsSpeech == isSpeech) return
        rmsSpeech = isSpeech
        if (isSpeech) {
            // One allowed language locks the recognizer: the shown language is then fact, not a
            // guess — but only while that language governs the session. After the language
            // fallback the recognizer runs in the device locale, so nothing is confirmed.
            languageTracker.speechStarted(allowedLanguageTags.singleOrNull()?.takeIf { languageFeaturesEnabled })
            reportLanguageStatus()
        }
        listener.onVoiceActivityChanged(isSpeech)
    }

    /** Applies the tracker's current state; duplicates are suppressed so recomposition stays cheap. */
    private fun reportLanguageStatus() {
        val status = languageTracker.status
        if (status != postedLanguageStatus) {
            postedLanguageStatus = status
            listener.onLanguageStatusChanged(status)
        }
    }

    private fun resetVoiceActivity() {
        rmsAverage = 0f
        rmsSilenceCount = 0
        setVoiceActivity(false)
    }

    private fun errorMessage(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH -> "No speech was recognized"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech service network timeout"
        SpeechRecognizer.ERROR_NETWORK -> "Speech service network error"
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "Speech service disconnected"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech service is busy"
        SpeechRecognizer.ERROR_SERVER -> "Speech service error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "RECORD_AUDIO permission is required"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Recognition language model is unavailable"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "Recognition language is not supported"
        else -> "Speech recognition error ($code)"
    }

    private inline fun onMain(crossinline action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post { action() }
    }
}

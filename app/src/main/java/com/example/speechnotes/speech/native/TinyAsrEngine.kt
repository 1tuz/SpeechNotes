package com.example.speechnotes.speech.native

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioPlaybackCaptureConfiguration
import android.media.projection.MediaProjection
import android.os.Build
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.util.Log
import com.example.speechnotes.speech.TranscriptParagraphs
import com.example.speechnotes.speech.diarization.PcmAudioArchive
import com.example.speechnotes.speech.diarization.AsrAudioTimeline
import com.example.speechnotes.speech.dictionary.DictionaryRule
import com.example.speechnotes.speech.dictionary.RecognitionCorrector
import com.example.speechnotes.speech.languages.SpeechLanguageStatus
import com.example.speechnotes.speech.languages.SpeechLanguageTracker
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Optional, on-device tinyasr streaming engine. Models are read from the verified app-private
 * download installed by [ModelDownloadManager]; inference and microphone reads run on one worker.
 *
 * tinyasr and its en/ru/uk model are GPL-3.0-or-later. This class is enabled only in builds made
 * with -PenableTinyAsr=true; the default APK has no tinyasr library or model assets.
 */
class TinyAsrEngine(
    context: Context,
    private val listener: Listener,
    /** Languages the decoder may output; read when the next session is created. */
    @Volatile var languages: List<String> = listOf("en", "ru", "uk"),
    @Volatile var startLanguage: String? =
        languages.firstOrNull { languageBase(it).equals(Locale.getDefault().language, ignoreCase = true) }
            ?: languages.firstOrNull(),
    /**
     * Beam width of the full-context passes. With [lowCpu] the mid-sentence refreshes stay
     * greedy (streaming partials), while sentence-end and finish passes decode at this beam.
     */
    private val beam: Int = 4,
    private val lowCpu: Boolean = true,
    /** Applied to every finalized segment before it is journaled; see [updateCorrectionRules]. */
    correctionRules: List<DictionaryRule> = emptyList(),
    // Interpreter turns must never replace or resume the user's dictation draft.
    private val journalDictation: Boolean = true,
) {
    /** Capture PCM only for the optional local speaker feature. Read on the next start. */
    @Volatile var archiveAudio: Boolean = false
    @Volatile var playbackProjection: MediaProjection? = null
    val initialLanguageTag: String? get() = startLanguage

    @Volatile private var correctionRules: List<DictionaryRule> = correctionRules.toList()

    private val logTag = "SpeechNotesTiny"
    interface Listener {
        fun onPartialResult(text: String)
        fun onFinalResult(text: String)
        fun onReplaceResult(text: String) { onFinalResult(text) }
        /** Called before microphone capture, with the stable note ID and any recovered transcript. */
        fun onDictationSessionReady(snapshot: DictationRecoverySnapshot) {
            if (snapshot.transcript.isNotBlank()) onReplaceResult(snapshot.transcript)
        }

        /**
         * Stabilized language state of the session. [SpeechLanguageStatus.Detected] arrives only
         * with actual recognition evidence (tinylid verdict, decoder segment language or a switch
         * that held across segments) — never as the configured start language or the whitelist.
         */
        fun onLanguageStatusChanged(status: SpeechLanguageStatus) {}
        fun onVoiceActivityChanged(isSpeech: Boolean) {}
        /** Linear RMS of a 20 ms microphone window, 0..1. */
        fun onAudioLevelChanged(level: Float) {}
        /** Fired after AudioRecord has entered the recording state. */
        fun onRecordingStarted() {}
        /** The WAV is finalized before stop callbacks save the note. */
        fun onAudioArchiveReady(noteId: Long, file: File) {}
        /**
         * Raw captured PCM before recognition; called on the audio worker, never on UI. Every
         * non-paused block arrives here, so consumers keep a continuous capture-timeline position
         * even when the optional audio archive is disabled.
         */
        fun onCapturedPcm(samples: ShortArray, count: Int) {}
        fun onError(errorCode: Int, message: String) {}
    }

    companion object {
        private const val SAMPLE_RATE = 16_000

        /** One 20 ms microphone window (320 samples) per level update for the live waveform. */
        private const val LEVEL_WINDOW_SAMPLES = SAMPLE_RATE / 50

        /** Silence fed to the recognizer when dictation is paused, so it closes the open segment. */
        private const val PAUSE_SILENCE_MILLIS = 700L
        private const val LID_SPEECH_SAMPLES = SAMPLE_RATE * 2
        private const val LID_CAPTURE_TIMEOUT_MILLIS = 5_000L
        private const val VOICE_RMS_THRESHOLD = 0.012

        /** Whether this APK contains the optional JNI library. */
        @JvmStatic
        fun isAvailable(): Boolean =
            com.example.speechnotes.BuildConfig.TINYASR_ENABLED && TinyAsrNative.isAvailable()
    }

    private val appContext = context.applicationContext
    private val modelDownloadManager = ModelDownloadManager(appContext)
    private val recoveryJournal = DictationRecoveryJournal(appContext)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "tinyasr-audio").apply { priority = Thread.NORM_PRIORITY }
    }
    private val stateLock = Any()
    private var workerRunId: Long? = null
    private val stopCallbacks = mutableMapOf<Long, MutableList<() -> Unit>>()

    @Volatile private var generation = 0L
    @Volatile private var active = false
    @Volatile private var paused = false
    @Volatile private var released = false
    @Volatile private var recorder: AudioRecord? = null
    @Volatile var activeSessionId: Long? = null
        private set
    private var activeJournalRunId: String? = null
    private var finalizedEventSequence = 0L
    /** End of the last journaled word of this run (worker thread only); drives paragraph breaks. */
    private var lastWordEndSeconds: Double? = null
    private var voiceActivity = false
    // Language evidence is collected on the worker thread; [postedLanguageStatus] dedups UI callbacks.
    private val languageTracker = SpeechLanguageTracker()
    private var postedLanguageStatus: SpeechLanguageStatus? = null
    private var lastParseHadCommit = false
    private val asrAudioTimeline = AsrAudioTimeline(SAMPLE_RATE)
    private var lidAvailable = false

    /** Start a new streaming recognition session. Model loading happens off the UI thread. */
    fun start() {
        if (!isAvailable()) {
            main.post {
                if (!released) listener.onError(
                    SpeechRecognizer.ERROR_CLIENT,
                    "Local tinyasr is not enabled in this build",
                )
            }
            return
        }
        val runId: Long
        synchronized(stateLock) {
            if (released || active) return
            active = true
            paused = false
            generation += 1
            runId = generation
            workerRunId = runId
        }
        try {
            worker.execute { runSession(runId) }
        } catch (_: RejectedExecutionException) {
            val callbacks = synchronized(stateLock) {
                if (generation == runId) active = false
                if (workerRunId == runId) workerRunId = null
                stopCallbacks.remove(runId).orEmpty()
            }
            post(runId) { listener.onError(SpeechRecognizer.ERROR_CLIENT, "Local tinyasr engine has been released") }
            callbacks.forEach { callback -> main.post { callback() } }
        }
    }

    /**
     * Read a pending session without changing it. The caller should run this on a worker thread
     * and offer recovery or acknowledge/discard it before creating another note.
     */
    fun recoverySnapshot(): DictationRecoverySnapshot? = recoveryJournal.read()

    /** Clear recovery only after the note with this exact ID has been durably saved. */
    fun acknowledgeSaved(noteId: Long): Boolean {
        val cleared = recoveryJournal.acknowledgeSaved(noteId)
        if (cleared && activeSessionId == noteId) activeSessionId = null
        return cleared
    }

    /** Explicit user cancellation/discard. The journal is retained until this call succeeds. */
    fun discardSession(noteId: Long): Boolean {
        val discarded = recoveryJournal.discard(noteId)
        if (discarded && activeSessionId == noteId) activeSessionId = null
        return discarded
    }

    /**
     * Stop and discard the unfinished tail. [onStopped] runs on the main thread after the worker
     * has closed the recorder and every already-produced final commit callback has been delivered.
     */
    fun stop(onStopped: (() -> Unit)? = null) {
        val current: AudioRecord?
        val runId: Long?
        val completionWithoutWorker: Boolean
        val callbackGeneration: Long
        synchronized(stateLock) {
            runId = workerRunId
            if (runId != null && onStopped != null) {
                stopCallbacks.getOrPut(runId) { mutableListOf() }.add(onStopped)
            }
            completionWithoutWorker = runId == null && onStopped != null
            if (active) {
                active = false
                generation += 1
            }
            callbackGeneration = generation
            current = recorder
        }
        try {
            if (current?.recordingState == AudioRecord.RECORDSTATE_RECORDING) current.stop()
        } catch (_: IllegalStateException) {
            // The worker is already closing the recorder.
        }
        setVoiceActivity(false, callbackGeneration)
        if (completionWithoutWorker) main.post { onStopped?.invoke() }
    }

    /**
     * Drop microphone input until [resume] while the session and its committed text stay alive. The
     * worker feeds one short silence first, so the recognizer closes the segment being spoken.
     */
    fun pause() {
        paused = true
        setVoiceActivity(false, generation)
    }

    fun resume() {
        paused = false
    }

    /**
     * Replaces the dictionary used for finalized segments. The next commit is corrected with it;
     * text that was already journaled or shown is left alone.
     */
    fun updateCorrectionRules(rules: List<DictionaryRule>) {
        correctionRules = rules.toList()
    }

    /**
     * Reports the language codes named by the installed model, in its order, or an empty list when
     * the model cannot be loaded for the check. [callback] runs on the main thread.
     */
    fun probeLanguages(callback: (List<String>) -> Unit) {
        try {
            worker.execute {
                val reported = runCatching {
                    val errorBuffer = ByteArray(512)
                    val models = TinyAsrNative.nativeCreate(
                        modelDownloadManager.asrFile().absolutePath,
                        modelDownloadManager.vadFile().absolutePath,
                        errorBuffer,
                    )
                    if (models == 0L) emptyList() else try {
                        TinyAsrNative.nativeLanguages(models).orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)
                    } finally {
                        TinyAsrNative.nativeDestroy(models)
                    }
                }.getOrDefault(emptyList())
                main.post { if (!released) callback(reported) }
            }
        } catch (_: RejectedExecutionException) {
            // The engine is released: nothing is listening for the answer.
        }
    }

    /** Stop the current session and permanently release this engine. */
    fun release() {
        synchronized(stateLock) {
            if (released) return
            released = true
        }
        stop()
        worker.shutdown()
    }

    private fun runSession(runId: Long) {
        var models = 0L
        var session = 0L
        var lid: TinylidClassifier? = null
        var audio: AudioRecord? = null
        var archive: PcmAudioArchive? = null
        var archiveNoteId: Long? = null
        try {
            if (!isCurrent(runId)) return

            if (journalDictation) {
                val (recovery, journalRunId) = recoveryJournal.beginRun()
                activeSessionId = recovery.noteId
                if (archiveAudio) {
                    archive = runCatching {
                        PcmAudioArchive(appContext.filesDir).apply { open(recovery.noteId.toString(), journalRunId) }
                    }.onFailure { Log.w(logTag, "Could not open optional audio archive", it) }.getOrNull()
                    archiveNoteId = recovery.noteId
                }
                activeJournalRunId = journalRunId
                post(runId) { listener.onDictationSessionReady(recovery) }
            }
            finalizedEventSequence = 0L
            lastWordEndSeconds = null
            languageTracker.reset()
            postedLanguageStatus = null
            lastParseHadCommit = false
            asrAudioTimeline.reset()
            lidAvailable = false
            if (!isCurrent(runId)) return
            val asrFile = modelDownloadManager.asrFile()
            val vadFile = modelDownloadManager.vadFile()
            Log.d(logTag, "models ready asr=${asrFile.length()} vad=${vadFile.length()}")
            if (!isCurrent(runId)) return

            val errorBuffer = ByteArray(512)
            models = TinyAsrNative.nativeCreate(asrFile.absolutePath, vadFile.absolutePath, errorBuffer)
            if (models == 0L) {
                throw IllegalStateException(errorBuffer.decodeToString().trimEnd('\u0000').ifEmpty {
                    "Unable to load tinyasr models"
                })
            }
            val chunkMs = TinyAsrNative.nativeChunkMs(models)
            if (chunkMs <= 0) throw IllegalStateException("tinyasr returned an invalid chunk size")
            val lidFile = runCatching { modelDownloadManager.tinylidFile() }.getOrNull()
            if (lidFile == null) {
                modelDownloadManager.downloadTinylidInBackground { result ->
                    result.onFailure { Log.w(logTag, "tinylid download failed; dictation kept its configured language", it) }
                }
            } else {
                lid = runCatching { TinylidClassifier(lidFile) }
                    .onFailure { Log.w(logTag, "Unable to load tinylid model; using configured start language", it) }
                    .getOrNull()
            }
            lidAvailable = lid != null
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) throw IllegalStateException("16 kHz microphone capture is unavailable")
            val chunkSamples = max(1, chunkMs * SAMPLE_RATE / 1000)
            val projection = playbackProjection
            audio = if (projection != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val format = AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                AudioRecord.Builder().setAudioFormat(format)
                    .setBufferSizeInBytes(max(minBuffer, chunkSamples * 2 * 4))
                    .setAudioPlaybackCaptureConfig(capture).build()
            } else {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, max(minBuffer, chunkSamples * 2 * 4),
                )
            }
            if (audio.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("Unable to initialize the microphone")
            }
            recorder = audio
            audio.startRecording()
            Log.d(logTag, "AudioRecord started state=${audio.recordingState} chunkMs=$chunkMs")
            if (audio.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("Unable to start microphone capture")
            }
            post(runId) { listener.onRecordingStarted() }

            val readBuffer = ShortArray(LEVEL_WINDOW_SAMPLES)
            val chunk = ShortArray(chunkSamples)
            val initialPcm = ArrayList<Short>(SAMPLE_RATE * 5)
            val voicedSamples = ArrayList<Float>(LID_SPEECH_SAMPLES)
            val lidStartedAt = SystemClock.elapsedRealtime()
            fun createRecognizerSession(startLanguageTag: String?) {
                val allowed = languages
                val sessionLanguages = allowed.takeIf(List<String>::isNotEmpty)?.joinToString(",")
                session = TinyAsrNative.nativeCreateSession(
                    models,
                    sessionLanguages,
                    startLanguageTag?.takeIf { allowed.isEmpty() || it in allowed },
                    beam.coerceAtLeast(1),
                    lowCpu,
                )
                if (session == 0L) throw IllegalStateException("Unable to create tinyasr session")
                Log.d(logTag, "session created langs=$sessionLanguages start=$startLanguageTag")
            }
            fun replayInitialAudio() {
                var replayOffset = 0
                while (replayOffset < initialPcm.size) {
                    val end = minOf(replayOffset + chunkSamples, initialPcm.size)
                    val replay = ShortArray(end - replayOffset) { index -> initialPcm[replayOffset + index] }
                    pushChunk(session, replay, runId)
                    replayOffset = end
                }
                initialPcm.clear()
            }
            // Network/model failure must preserve offline dictation without an added capture delay.
            if (lid == null) createRecognizerSession(startLanguage)
            // Capture a short speech window before creating the ASR session so its initial
            // language can come from tinylid. The captured PCM is replayed exactly once below.
            while (session == 0L && isCurrent(runId)) {
                val read = audio.read(readBuffer, 0, readBuffer.size, AudioRecord.READ_BLOCKING)
                if (!isCurrent(runId)) break
                if (read < 0) throw IllegalStateException("Microphone read failed ($read)")
                if (read == 0 || paused) continue
                // Always reported: live speaker separation may join the session mid-recording and
                // needs every block to keep its own timeline position. The archive is optional.
                listener.onCapturedPcm(readBuffer, read)
                archive?.let { writer ->
                    runCatching { writer.append(readBuffer, read) }.onFailure {
                        Log.w(logTag, "Could not archive microphone PCM", it)
                        runCatching { writer.cancel() }
                        archive = null
                    }
                }
                var offset = 0
                while (offset < read) {
                    val end = minOf(offset + LEVEL_WINDOW_SAMPLES, read)
                    var energy = 0.0
                    for (i in offset until end) {
                        val sample = readBuffer[i] / 32768.0
                        energy += sample * sample
                    }
                    val rms = sqrt(energy / (end - offset)).toFloat()
                    post(runId) { listener.onAudioLevelChanged(rms) }
                    if (rms > VOICE_RMS_THRESHOLD) {
                        setVoiceActivity(true, runId)
                        for (i in offset until end) {
                            if (voicedSamples.size == LID_SPEECH_SAMPLES) break
                            voicedSamples += readBuffer[i] / 32768.0f
                        }
                    }
                    for (i in offset until end) initialPcm += readBuffer[i]
                    offset = end
                }
                if (voicedSamples.size >= LID_SPEECH_SAMPLES ||
                    SystemClock.elapsedRealtime() - lidStartedAt >= LID_CAPTURE_TIMEOUT_MILLIS
                ) {
                    val allowed = languages
                    val prediction = if (voicedSamples.size >= SAMPLE_RATE) {
                        lid?.predict(voicedSamples.toFloatArray(), allowed)
                    } else null
                    val start = prediction?.tag
                        ?: startLanguage?.takeIf { it in allowed }
                        ?: allowed.firstOrNull()
                    createRecognizerSession(start)
                    if (prediction != null) {
                        updateLanguageStatus(runId) { languageTracker.lidVerdict(prediction.tag, prediction.confidence) }
                    }
                    replayInitialAudio()
                    voicedSamples.clear()
                }
            }
            // A normal stop can arrive before the LID window is complete. Flush that short tail
            // through the configured ASR language so brief dictations are not silently lost.
            if (session == 0L && TinyAsrStartupPolicy.shouldFlushOnStop(initialPcm.size, released)) {
                createRecognizerSession(startLanguage)
                replayInitialAudio()
            }
            // Never digital zero: recognizers take log of the signal energy.
            val roomSilence = ShortArray(chunkSamples) { kotlin.random.Random.nextInt(-24, 25).toShort() }
            var chunkOffset = 0
            var quietChunks = 0
            var pauseSilenceFed = false
            while (isCurrent(runId)) {
                val read = audio.read(readBuffer, 0, readBuffer.size, AudioRecord.READ_BLOCKING)
                if (!isCurrent(runId)) break
                if (read < 0) throw IllegalStateException("Microphone read failed ($read)")
                if (paused) {
                    // The microphone is only drained: nothing reaches the recognizer or the waveform.
                    if (!pauseSilenceFed) {
                        if (chunkOffset > 0) {
                            pushChunk(session, chunk.copyOf(chunkOffset), runId)
                            chunkOffset = 0
                        }
                        pauseSilenceFed = true
                        val count = (PAUSE_SILENCE_MILLIS / chunkMs).toInt().coerceAtLeast(1)
                        asrAudioTimeline.syntheticPausePushed(count * roomSilence.size)
                        repeat(count) { pushChunk(session, roomSilence, runId, synthetic = true) }
                    }
                    continue
                }
                pauseSilenceFed = false
                if (read == 0) continue
                listener.onCapturedPcm(readBuffer, read)
                archive?.let { writer ->
                    runCatching { writer.append(readBuffer, read) }.onFailure {
                        Log.w(logTag, "Could not archive microphone PCM", it)
                        runCatching { writer.cancel() }
                        archive = null
                    }
                }
                // Drive the waveform from short PCM windows, independently of native inference output.
                var levelOffset = 0
                while (levelOffset < read) {
                    val end = minOf(levelOffset + LEVEL_WINDOW_SAMPLES, read)
                    var energy = 0.0
                    for (i in levelOffset until end) {
                        val sample = readBuffer[i] / 32768.0
                        energy += sample * sample
                    }
                    val rms = sqrt(energy / (end - levelOffset)).toFloat()
                    post(runId) { listener.onAudioLevelChanged(rms) }
                    levelOffset = end
                }
                var inputOffset = 0
                while (inputOffset < read) {
                    val copied = minOf(chunkSamples - chunkOffset, read - inputOffset)
                    readBuffer.copyInto(chunk, chunkOffset, inputOffset, inputOffset + copied)
                    chunkOffset += copied
                    inputOffset += copied
                    if (chunkOffset == chunkSamples) {
                        val rms = pushChunk(session, chunk, runId)
                        if (rms > 0.012f) {
                            quietChunks = 0
                            setVoiceActivity(true, runId)
                        } else if (rms < 0.008f) {
                            quietChunks++
                            if (quietChunks >= 8) setVoiceActivity(false, runId)
                        } else {
                            quietChunks = 0
                        }
                        chunkOffset = 0
                    }
                }
            }
            if (session != 0L && chunkOffset > 0) pushChunk(session, chunk.copyOf(chunkOffset), runId)
        } catch (error: SecurityException) {
            reportError(runId, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                error.message ?: "RECORD_AUDIO permission is required")
        } catch (error: Exception) {
            if (isCurrent(runId)) {
                reportError(runId, SpeechRecognizer.ERROR_CLIENT,
                    error.message ?: "Local tinyasr recognition failed")
            }
        } finally {
            archive?.let { writer ->
                runCatching { writer.finish(checkNotNull(archiveNoteId).toString()) }
                    .onSuccess { file -> main.post { listener.onAudioArchiveReady(checkNotNull(archiveNoteId), file) } }
                    .onFailure { Log.w(logTag, "Could not finalize optional audio archive", it) }
            }
            if (audio != null) {
                try {
                    if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop()
                } catch (_: IllegalStateException) {
                    // Best effort cleanup after permission loss or platform teardown.
                }
                audio.release()
            }
            recorder = null
            if (session != 0L) {
                try {
                    // The last utterance may remain uncommitted until tinyasr receives EOF.
                    TinyAsrNative.nativeFinish(session)?.let { parseEvents(it, runId) }
                    if (lastParseHadCommit) reportSegmentLanguage(session, runId)
                } catch (error: Exception) {
                    Log.w(logTag, "Unable to finish tinyasr session", error)
                } finally {
                    TinyAsrNative.nativeDestroySession(session)
                }
            }
            if (models != 0L) TinyAsrNative.nativeDestroy(models)
            runCatching { lid?.close() }
            setVoiceActivity(false, runId)
            val callbacks = synchronized(stateLock) {
                if (generation == runId) active = false
                if (workerRunId == runId) workerRunId = null
                stopCallbacks.remove(runId).orEmpty()
            }
            // Same Handler + same worker preserves FIFO: committed text posted during parsing is
            // applied before stop callbacks save the note.
            callbacks.forEach { callback -> main.post { callback() } }
        }
    }

    private fun pushChunk(session: Long, pcm: ShortArray, runId: Long, synthetic: Boolean = false): Float {
        val floats = FloatArray(pcm.size)
        var energy = 0.0
        for (i in pcm.indices) {
            val sample = pcm[i] / 32768.0f
            floats[i] = sample
            energy += sample * sample
        }
        if (!synthetic) asrAudioTimeline.audioPushed(pcm.size)
        TinyAsrNative.nativePush(session, floats)?.let { parseEvents(it, runId) }
        if (lastParseHadCommit) reportSegmentLanguage(session, runId)
        return sqrt(energy / pcm.size).toFloat()
    }

    /**
     * Applies language evidence on the worker thread and reports every UI-visible status change
     * exactly once.
     */
    private fun updateLanguageStatus(runId: Long, evidence: () -> Unit) {
        evidence()
        val status = languageTracker.status
        if (status != postedLanguageStatus) {
            postedLanguageStatus = status
            Log.d(logTag, "language status: $status")
            post(runId) { listener.onLanguageStatusChanged(status) }
        }
    }

    /**
     * Reads the language the decoder actually used for the finalized segment (tinyasr_session_lang)
     * and feeds it to the tracker. This is factual evidence, unlike hypothesis-switch events.
     */
    private fun reportSegmentLanguage(session: Long, runId: Long) {
        val code = runCatching { TinyAsrNative.nativeSessionLang(session) }.getOrNull()
        if (code == null) {
            // Without the poll and without tinylid there is no reliable source at all.
            if (!lidAvailable) updateLanguageStatus(runId) { languageTracker.evidenceUnavailable() }
            return
        }
        updateLanguageStatus(runId) { languageTracker.segmentDecoded(code) }
    }

    private fun parseEvents(json: String, runId: Long) {
        lastParseHadCommit = false
        val events = JSONArray(json)
        for (index in 0 until events.length()) {
            val event = events.optJSONObject(index) ?: continue
            when (event.optString("type")) {
                "commit" -> {
                    lastParseHadCommit = true
                    val words = timedWordText(event.optJSONArray("words"))
                    if (words.text.isNotBlank()) persistCommit(runId, words)
                }
                "partial" -> {
                    val text = wordText(event.optJSONArray("open"), event.optJSONArray("tail"))
                    post(runId) { listener.onPartialResult(text) }
                }
                "replace" -> {
                    lastParseHadCommit = true
                    val words = timedWordText(event.optJSONArray("words"))
                    persistReplacement(runId, words)
                }
                "language" -> {
                    // A recognizer hypothesis switch: the tracker only nominates it, and the UI
                    // moves when the decoder's segment language or repetition backs it up.
                    val code = event.optString("lang").takeIf(String::isNotBlank) ?: continue
                    updateLanguageStatus(runId) { languageTracker.decoderLanguageEvent(code) }
                }
                "eou" -> setVoiceActivity(false, runId)
            }
        }
    }

    private fun persistCommit(runId: Long, words: TimedWordText) {
        // Corrected and split into paragraphs before it is journaled, so a recovered dictation
        // reads exactly like the one the user watched.
        val text = RecognitionCorrector.apply(
            TranscriptParagraphs.markStart(words.text, lastWordEndSeconds, words.startSeconds),
            correctionRules,
        )
        lastWordEndSeconds = words.endSeconds ?: lastWordEndSeconds
        if (!journalDictation) {
            postCommitted { listener.onFinalResult(text) }
            return
        }
        val noteId = activeSessionId ?: throw IllegalStateException("Dictation journal session is not ready.")
        val journalRunId = activeJournalRunId ?: throw IllegalStateException("Dictation journal run is not ready.")
        val eventId = journalRunId + ":commit:" + finalizedEventSequence++
        try {
            recoveryJournal.appendCommit(
                noteId = noteId,
                runId = journalRunId,
                eventId = eventId,
                text = text,
                startSeconds = words.startSeconds,
                endSeconds = words.endSeconds,
            )
        } catch (error: Exception) {
            // The current segment remains available for an immediate note save, but the explicit
            // error tells the host that it was not made crash-durable and recording must stop.
            reportError(runId, SpeechRecognizer.ERROR_CLIENT,
                "Не удалось сохранить сегмент диктовки для восстановления: " + error.message.orEmpty())
        }
        postCommitted { listener.onFinalResult(text) }
    }

    private fun persistReplacement(runId: Long, words: TimedWordText) {
        val text = RecognitionCorrector.apply(words.text, correctionRules)
        if (!journalDictation) {
            postCommitted { listener.onReplaceResult(text) }
            return
        }
        val noteId = activeSessionId ?: throw IllegalStateException("Dictation journal session is not ready.")
        val journalRunId = activeJournalRunId ?: throw IllegalStateException("Dictation journal run is not ready.")
        val eventId = journalRunId + ":replace"
        try {
            val snapshot = recoveryJournal.replaceRun(
                noteId = noteId,
                runId = journalRunId,
                eventId = eventId,
                text = text,
                startSeconds = words.startSeconds,
                endSeconds = words.endSeconds,
            )
            postCommitted { listener.onReplaceResult(snapshot.transcript) }
        } catch (error: Exception) {
            reportError(runId, SpeechRecognizer.ERROR_CLIENT,
                "Не удалось сохранить замену сегментов диктовки для восстановления: " + error.message.orEmpty())
            postCommitted { listener.onReplaceResult(text) }
        }
    }

    private data class TimedWordText(
        val text: String,
        val startSeconds: Double?,
        val endSeconds: Double?,
    )

    /** Text and time span of one finalized event; a long pause between two of its words starts a paragraph. */
    private fun timedWordText(words: JSONArray?): TimedWordText {
        if (words == null) return TimedWordText("", null, null)
        val text = StringBuilder()
        var start: Double? = null
        var end: Double? = null
        var previousEnd: Double? = null
        for (index in 0 until words.length()) {
            val word = words.optJSONObject(index) ?: continue
            val token = word.optString("text").trim()
            if (token.isEmpty()) continue
            val wordStart = word.optDouble("start", Double.NaN).takeIf { it.isFinite() && it >= 0 }
                ?.let { asrAudioTimeline.audioMillis(it) / 1_000.0 }
            val wordEnd = word.optDouble("end", Double.NaN).takeIf { it.isFinite() && it >= 0 }
                ?.let { asrAudioTimeline.audioMillis(it) / 1_000.0 }
            if (text.isNotEmpty()) {
                if (TranscriptParagraphs.startsParagraph(previousEnd, wordStart)) {
                    text.append(TranscriptParagraphs.SEPARATOR)
                } else if (!word.optBoolean("join", false)) {
                    // tinyasr marks scripts/tokens that must touch the preceding word with join=true.
                    text.append(' ')
                }
            }
            text.append(token)
            if (start == null) start = wordStart
            if (wordEnd != null) end = wordEnd
            previousEnd = wordEnd ?: previousEnd
        }
        return TimedWordText(text.toString(), start, end)
    }

    private fun wordText(vararg arrays: JSONArray?): String = buildString {
        arrays.forEach { array ->
            if (array == null) return@forEach
            for (index in 0 until array.length()) {
                val value = array.opt(index)
                val word = value as? JSONObject
                val text = (word?.optString("text") ?: value?.toString().orEmpty()).trim()
                if (text.isEmpty()) continue
                // tinyasr marks scripts/tokens that must touch the preceding word with join=true.
                if (isNotEmpty() && word?.optBoolean("join", false) != true) append(' ')
                append(text)
            }
        }
    }

    private fun isCurrent(runId: Long): Boolean = !released && active && generation == runId

    private fun reportError(runId: Long, code: Int, message: String) =
        post(runId) { listener.onError(code, message) }

    private fun setVoiceActivity(speech: Boolean, runId: Long) {
        synchronized(stateLock) {
            if (voiceActivity == speech) return
            voiceActivity = speech
        }
        if (speech) {
            // First voice onset moves the line from "waiting" to "detecting"; a single allowed
            // language locks the decoder, so that fact alone confirms the language.
            updateLanguageStatus(runId) { languageTracker.speechStarted(languages.singleOrNull()) }
        }
        post(runId) { listener.onVoiceActivityChanged(speech) }
    }

    private fun post(runId: Long, block: () -> Unit) {
        main.post {
            if (!released && generation == runId) block()
        }
    }

    /** Final commits are already durable transcript data; stopping invalidates partials, not commits. */
    private fun postCommitted(block: () -> Unit) {
        main.post {
            if (!released) block()
        }
    }
}

private fun languageBase(code: String): String = code.substringBefore('_').substringBefore('-')

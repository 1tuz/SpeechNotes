package com.example.speechnotes.speech.native

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import com.example.speechnotes.speech.dictionary.DictionaryRule
import com.example.speechnotes.speech.dictionary.RecognitionCorrector
import com.example.speechnotes.speech.languages.SpeechLanguageStatus
import com.example.speechnotes.speech.languages.SpeechLanguageTracker
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Runs local tinyasr over a decoded audio document. Callbacks are posted on the main thread. */
class AudioFileTranscriber(context: Context) {
    private companion object {
        const val SAMPLE_RATE = 16_000
        const val VOICE_FRAME_SAMPLES = SAMPLE_RATE / 50
        const val LID_SPEECH_SAMPLES = 3 * SAMPLE_RATE
        const val MAX_PREBUFFER_SAMPLES = 10 * SAMPLE_RATE
        const val VOICE_RMS_THRESHOLD = 0.012
    }

    interface Listener {
        fun onProgress(message: String) {}
        fun onDecodeProgress(currentMs: Long, totalMs: Long?) {}
        fun onPartial(text: String) {}
        /** Stabilized spoken-language state, same rules as live dictation. */
        fun onLanguageStatus(status: SpeechLanguageStatus) {}
        fun onCancelled(text: String) {}
        fun onSuccess(text: String)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "tinyasr-file-audio") }
    private val models = ModelDownloadManager(appContext)
    private val running = AtomicBoolean(false)
    @Volatile private var cancelled = false
    private val languageTracker = SpeechLanguageTracker()
    @Volatile private var activeListener: Listener? = null
    @Volatile private var postedLanguageStatus: SpeechLanguageStatus? = null

    /** Starts decoding/transcription. The file picker should grant the URI read permission. */
    fun transcribe(
        uri: Uri,
        languages: List<String>,
        startLanguage: String?,
        correctionRules: List<DictionaryRule> = emptyList(),
        listener: Listener,
    ) {
        if (!running.compareAndSet(false, true)) {
                main.post { listener.onError("Транскрибация уже выполняется") }
            return
        }
        cancelled = false
        activeListener = listener
        languageTracker.reset()
        postedLanguageStatus = null
        worker.execute {
            var model = 0L
            var session = 0L
            var lid: TinylidClassifier? = null
            val transcript = StringBuilder()
            var latestPartial = ""
            try {
                check(TinyAsrEngine.isAvailable()) { "Локальная tinyasr недоступна в этой сборке" }
                main.post { listener.onProgress("Подготовка локальной модели") }
                val lidFile = runCatching { models.tinylidFile() }.getOrNull()
                if (lidFile == null) {
                    models.downloadTinylidInBackground { result ->
                        result.onFailure { listener.onProgress("Языковая модель будет загружена позже") }
                    }
                } else {
                    lid = runCatching { TinylidClassifier(lidFile) }.getOrNull()
                }
                val error = ByteArray(512)
                model = TinyAsrNative.nativeCreate(models.asrFile().absolutePath, models.vadFile().absolutePath, error)
                check(model != 0L) { error.decodeToString().trimEnd('\u0000').ifBlank { "Не удалось загрузить tinyasr" } }
                val supported = TinyAsrNative.nativeLanguages(model).orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)
                val selected = languages.filter { it in supported }.distinct().ifEmpty { supported }
                check(selected.isNotEmpty()) { "В модели нет поддерживаемых языков распознавания" }
                // One allowed language locks the decoder; otherwise the line starts at detection.
                updateLanguageStatus { languageTracker.speechStarted(selected.singleOrNull()) }
                main.post { listener.onProgress("Декодирование и распознавание") }
                val bufferedPcm = mutableListOf<FloatArray>()
                val voicedPcm = ArrayList<Float>(LID_SPEECH_SAMPLES)
                var bufferedSamples = 0

                fun beginSessionAndReplay() {
                    if (session != 0L) return
                    val predicted = if (voicedPcm.size >= SAMPLE_RATE) {
                        lid?.predict(voicedPcm.toFloatArray(), selected)
                    } else null
                    val sessionStart = predicted?.tag
                        ?: startLanguage?.takeIf { it in selected }
                        ?: selected.first()
                    session = TinyAsrNative.nativeCreateSession(
                        model,
                        selected.joinToString(","),
                        sessionStart,
                        1,
                        true,
                    )
                    check(session != 0L) { "Не удалось начать транскрибацию" }
                    if (predicted != null) {
                        updateLanguageStatus { languageTracker.lidVerdict(predicted.tag, predicted.confidence) }
                    }
                    bufferedPcm.forEach { pending ->
                        val events = TinyAsrNative.nativePush(session, pending) ?: "[]"
                        if (consumeEvents(events, transcript, correctionRules) { partial ->
                            latestPartial = partial
                            val visible = listOf(
                                transcript.toString().trim(),
                                RecognitionCorrector.apply(partial, correctionRules),
                            ).filter(String::isNotBlank).joinToString(" ")
                            main.post { if (!cancelled) listener.onPartial(visible) }
                        }) pollSegmentLanguage(session)
                    }
                    bufferedPcm.clear()
                }

                // If downloading/loading tinylid failed, run the pre-existing offline ASR path
                // immediately with its configured start language.
                if (lid == null) beginSessionAndReplay()

                com.example.speechnotes.speech.audio.MediaCodecAudioDecoder(appContext).decode(
                    uri = uri,
                    onPcm = { pcm ->
                        check(!cancelled) { "Транскрибация отменена" }
                        if (session == 0L) {
                            bufferedPcm += pcm.copyOf()
                            bufferedSamples += pcm.size
                            var offset = 0
                            while (offset < pcm.size && voicedPcm.size < LID_SPEECH_SAMPLES) {
                                val end = minOf(offset + VOICE_FRAME_SAMPLES, pcm.size)
                                var energy = 0.0
                                for (index in offset until end) {
                                    val sample = pcm[index].toDouble()
                                    energy += sample * sample
                                }
                                if (kotlin.math.sqrt(energy / (end - offset)) > VOICE_RMS_THRESHOLD) {
                                    for (index in offset until end) {
                                        if (voicedPcm.size == LID_SPEECH_SAMPLES) break
                                        voicedPcm += pcm[index]
                                    }
                                }
                                offset = end
                            }
                            if (voicedPcm.size >= LID_SPEECH_SAMPLES || bufferedSamples >= MAX_PREBUFFER_SAMPLES) {
                                beginSessionAndReplay()
                            }
                            return@decode
                        }
                        val events = TinyAsrNative.nativePush(session, pcm) ?: "[]"
                        if (consumeEvents(events, transcript, correctionRules) { partial ->
                            latestPartial = partial
                            val visible = listOf(transcript.toString().trim(), RecognitionCorrector.apply(partial, correctionRules))
                                .filter(String::isNotBlank).joinToString(" ")
                            main.post { if (!cancelled) listener.onPartial(visible) }
                        }) pollSegmentLanguage(session)
                    },
                    onProgress = { current, total -> main.post { if (!cancelled) listener.onDecodeProgress(current, total) } },
                )
                check(!cancelled) { "Транскрибация отменена" }
                if (session == 0L) beginSessionAndReplay()
                TinyAsrNative.nativeFinish(session)?.let { events ->
                    if (consumeEvents(events, transcript, correctionRules) { partial -> latestPartial = partial }) {
                        pollSegmentLanguage(session)
                    }
                }
                // In some short inputs the final utterance is only present in the last partial.
                val finalTail = RecognitionCorrector.apply(latestPartial, correctionRules).trim()
                if (finalTail.isNotBlank() && !transcript.toString().trim().endsWith(finalTail)) {
                    appendText(transcript, finalTail)
                }
                check(transcript.isNotBlank()) { "Не удалось распознать речь в аудиофайле" }
                val result = transcript.toString().trim()
                main.post { if (!cancelled) listener.onSuccess(result) }
            } catch (failure: Exception) {
                val message = failure.message ?: "Не удалось обработать аудиофайл"
                if (cancelled) {
                    val retained = listOf(transcript.toString().trim(), RecognitionCorrector.apply(latestPartial, correctionRules).trim())
                        .filter(String::isNotBlank).joinToString(" ")
                    main.post { listener.onCancelled(retained) }
                } else main.post { listener.onError(message) }
            } finally {
                if (session != 0L) runCatching { TinyAsrNative.nativeDestroySession(session) }
                if (model != 0L) runCatching { TinyAsrNative.nativeDestroy(model) }
                runCatching { lid?.close() }
                running.set(false)
            }
        }
    }

    /** Cooperative cancellation; decoder and JNI resources close on the worker. */
    fun cancel() { cancelled = true }

    fun release() {
        cancel()
        worker.shutdown()
    }

    /**
     * Applies the recognizer events; returns true when a segment was finalized, so the caller can
     * poll the decoder's actual session language at that boundary.
     */
    private fun consumeEvents(
        json: String,
        transcript: StringBuilder,
        correctionRules: List<DictionaryRule>,
        onPartial: (String) -> Unit,
    ): Boolean {
        var finalized = false
        val events = JSONArray(json)
        for (index in 0 until events.length()) {
            val event = events.optJSONObject(index) ?: continue
            when (event.optString("type")) {
                "commit" -> {
                    finalized = true
                    appendWords(transcript, event.optJSONArray("words"), correctionRules)
                    onPartial("")
                }
                "replace" -> {
                    finalized = true
                    transcript.clear()
                    appendWords(transcript, event.optJSONArray("words"), correctionRules)
                }
                "partial" -> onPartial(words(event.optJSONArray("open"), event.optJSONArray("tail")))
                "language" -> {
                    // Hypothesis switch: only nominates a candidate in the tracker.
                    event.optString("lang").takeIf(String::isNotBlank)?.let { tag ->
                        updateLanguageStatus { languageTracker.decoderLanguageEvent(tag) }
                    }
                }
            }
        }
        return finalized
    }

    /** Reads the decoder's session language after a finalized segment; factual evidence. */
    private fun pollSegmentLanguage(session: Long) {
        val code = runCatching { TinyAsrNative.nativeSessionLang(session) }.getOrNull() ?: return
        updateLanguageStatus { languageTracker.segmentDecoded(code) }
    }

    /** Applies evidence on the worker thread and posts each UI-visible status change once. */
    private fun updateLanguageStatus(evidence: () -> Unit) {
        evidence()
        val status = languageTracker.status
        if (status != postedLanguageStatus) {
            postedLanguageStatus = status
            android.util.Log.d("SpeechNotesTiny", "file language status: $status")
            main.post { activeListener?.onLanguageStatus(status) }
        }
    }

    private fun appendWords(transcript: StringBuilder, wordArray: JSONArray?, correctionRules: List<DictionaryRule>) {
        val text = RecognitionCorrector.apply(words(wordArray), correctionRules)
        if (text.isBlank()) return
        appendText(transcript, text)
    }

    private fun appendText(transcript: StringBuilder, text: String) {
        if (text.isBlank()) return
        if (transcript.isNotEmpty()) transcript.append(' ')
        transcript.append(text)
    }

    private fun words(vararg arrays: JSONArray?): String = buildString {
        arrays.forEach { array ->
            if (array == null) return@forEach
            for (index in 0 until array.length()) {
                val value = array.opt(index)
                val word = value as? JSONObject
                val token = (word?.optString("text") ?: value?.toString().orEmpty()).trim()
                if (token.isEmpty()) continue
                if (isNotEmpty() && word?.optBoolean("join", false) != true) append(' ')
                append(token)
            }
        }
    }
}

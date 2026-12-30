package com.example.speechnotes.speech.native

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.example.speechnotes.speech.native.AiModelDownloadManager.Model
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale

enum class TranslationModel(val download: Model?, val label: String) {
    WREN(null, "SpeechNotes Translate · INT8"),
    FULL(Model.TRANSLATION, "Hy-MT3 1.8B · FP16"),
    COMPACT(Model.TRANSLATION_COMPACT, "HY-MT1.5 1.8B · Q4");

    companion object {
        fun available(wrenInstalled: Boolean, installed: Set<Model>) =
            entries.filter { if (it.download == null) wrenInstalled else it.download in installed }
    }
}

internal class Translator(context: Context, private val model: TranslationModel) {
    private val wrenDirectory = WrenPackage.directory(context.noBackupFilesDir)
    private val lock = Mutex()
    private var handle = 0L
    private var closed = false

    private external fun openWren(directory: String): Long
    private external fun translateWren(handle: Long, from: String, to: String, text: ByteArray): ByteArray?
    private external fun closeWren(handle: Long)

    fun close() {
        if (model != TranslationModel.WREN) return
        // A cancelled JNI call may still be running. Never wait for it on the UI thread.
        CoroutineScope(Dispatchers.Default).launch {
            lock.withLock {
                closed = true
                if (handle != 0L) closeWren(handle)
                handle = 0L
            }
        }
    }

    private suspend fun wren(text: String, from: String, to: String) = lock.withLock {
        check(!closed)
        if (handle == 0L) {
            System.loadLibrary("wren")
            handle = openWren(wrenDirectory.absolutePath)
            check(handle != 0L)
        }
        translateWren(handle, from, to, text.encodeToByteArray())
    }

    private val files = AiModelDownloadManager(context)
    // Verify once per screen, off the main thread. The file is mapped only during inference.
    private val path by lazy {
        System.loadLibrary("mtllama")
        files.modelFile(checkNotNull(model.download)).absolutePath
    }

    private external fun infer(file: String, prompt: ByteArray): ByteArray?

    suspend fun translate(text: String, source: String, target: String): String = withContext(Dispatchers.Default) {
        val language = Locale.forLanguageTag(target).getDisplayLanguage(Locale.ENGLISH)
        val output = mutableListOf<String>()
        for (part in translationChunks(text)) {
            ensureActive()
            val bytes = if (model == TranslationModel.WREN) {
                wren(part, source, target)
            } else {
                val prompt = if (model == TranslationModel.FULL) {
                    "Translate the following text into $language. Note that you should only output the translated result without any additional explanation:\n\n$part"
                } else {
                    "Translate the following segment into $language, without additional explanation.\n\n$part"
                }
                val file = path
                ensureActive()
                infer(file, prompt.encodeToByteArray())
            }
            val result = bytes?.decodeToString()?.trim().orEmpty()
            check(result.isNotEmpty())
            output.add(result)
        }
        output.joinToString(" ")
    }
}

// Bound even a whole-run ASR replacement. Prefer sentence breaks, then word boundaries.
internal fun translationChunks(text: String): Sequence<String> = sequence {
    var start = 0
    while (start < text.length) {
        var end = (start + 400).coerceAtMost(text.length)
        if (end < text.length) {
            val sentence = text.lastIndexOfAny(charArrayOf('.', '!', '?', '\n'), end - 1)
            val word = text.lastIndexOf(' ', end - 1)
            end = when {
                sentence >= start + 100 -> sentence + 1
                word > start -> word + 1
                text[end].isLowSurrogate() -> end - 1
                else -> end
            }
        }
        text.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let { yield(it) }
        start = end
    }
}

internal fun Model.translationLabel() = TranslationModel.entries.first { it.download == this }.label

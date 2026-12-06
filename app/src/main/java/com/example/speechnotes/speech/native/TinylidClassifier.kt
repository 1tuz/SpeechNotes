package com.example.speechnotes.speech.native

import com.example.speechnotes.speech.languages.TinylidLanguage
import com.example.speechnotes.speech.languages.TinylidLanguageSelector
import java.io.Closeable
import java.io.File

/** Small JNI owner for the separately downloaded tinylid model. Call predict from a worker thread. */
internal class TinylidClassifier(modelFile: File) : Closeable {
    private val handle: Long
    private val labels: List<String>

    init {
        val error = ByteArray(256)
        handle = TinyAsrNative.nativeLidCreate(modelFile.absolutePath, error)
        check(handle != 0L) { error.decodeToString().trimEnd('\u0000').ifBlank { "Unable to load tinylid model" } }
        labels = TinyAsrNative.nativeLidLanguages(handle)
            .orEmpty()
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
        check(labels.isNotEmpty()) {
            close()
            "tinylid model has no language labels"
        }
    }

    fun predict(samples: FloatArray, allowed: List<String>, sampleRate: Int = SAMPLE_RATE): TinylidLanguage? {
        if (samples.isEmpty()) return null
        val scores = TinyAsrNative.nativeLidPredict(handle, samples, sampleRate, false) ?: return null
        return TinylidLanguageSelector.select(allowed, labels, scores)
    }

    override fun close() {
        TinyAsrNative.nativeLidDestroy(handle)
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
    }
}

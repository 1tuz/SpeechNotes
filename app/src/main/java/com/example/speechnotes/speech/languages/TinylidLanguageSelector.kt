package com.example.speechnotes.speech.languages

/** Maps tinylid's ordered scores to a language the TinyASR session can actually decode. */
internal object TinylidLanguageSelector {
    private const val MIN_CONFIDENCE = 0.60f

    fun select(
        allowed: List<String>,
        labels: List<String>,
        probabilities: FloatArray,
    ): TinylidLanguage? {
        if (labels.isEmpty() || labels.size != probabilities.size) return null
        if (probabilities.any { !it.isFinite() || it !in 0f..1f }) return null
        val winnerIndex = probabilities.indices.maxByOrNull(probabilities::get) ?: return null
        val language = labels[winnerIndex]
        val confidence = probabilities[winnerIndex]
        if (language !in allowed || confidence < MIN_CONFIDENCE) return null
        return TinylidLanguage(language, (confidence * 100).toInt().coerceIn(0, 100))
    }
}

internal data class TinylidLanguage(val tag: String, val confidence: Int)

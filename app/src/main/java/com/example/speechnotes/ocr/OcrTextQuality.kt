package com.example.speechnotes.ocr

/** Conservative cleanup for obvious detector speckles that decode as long character noise. */
internal object OcrTextQuality {
    fun removeDetectorNoise(text: String): String {
        val lines = text.lines().map(::removeNoiseTokens)
        return lines.joinToString("\n")
            .replace(Regex("[\\t ]{2,}"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
    }

    private fun removeNoiseTokens(line: String): String = TOKEN.replace(line) { match ->
        if (isDetectorNoise(match.value)) "" else match.value
    }.trim()

    private fun isDetectorNoise(token: String): Boolean {
        if (token.length < MIN_NOISE_LENGTH || token.any(Char::isWhitespace)) return false
        if (!token.all(Char::isLetter)) return false

        val counts = token.groupingBy { it.lowercaseChar() }.eachCount()
        return counts.size <= MAX_NOISE_ALPHABET && counts.values.maxOrNull()!! >= token.length * DOMINANT_LETTER_SHARE
    }

    private const val MIN_NOISE_LENGTH = 24
    private const val MAX_NOISE_ALPHABET = 4
    private const val DOMINANT_LETTER_SHARE = 0.4
    private val TOKEN = Regex("\\S+")
}

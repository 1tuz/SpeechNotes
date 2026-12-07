package com.example.speechnotes.speech

/**
 * The transcript excerpt the dictation notification shows. Fresh partial words are included so
 * the shade text grows during continuous speech, not only at finalized segments (those arrive
 * only on pauses); the excerpt keeps the newest words, cut on a word boundary.
 */
internal fun transcriptTailFor(committed: String, partial: String, maxChars: Int = 400): String {
    val whole = listOf(committed.trim(), partial.trim())
        .filter(String::isNotEmpty)
        .joinToString(" ")
    if (whole.length <= maxChars) return whole
    val tail = whole.takeLast(maxChars)
    val cut = tail.indexOf(' ')
    val wordStart = if (cut in 0..maxChars - 2) cut + 1 else 0
    return "…" + tail.substring(wordStart)
}

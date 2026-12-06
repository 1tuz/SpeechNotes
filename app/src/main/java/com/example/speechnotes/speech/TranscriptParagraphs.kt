package com.example.speechnotes.speech

/**
 * Paragraph structure of a dictation. tinyasr reports word times but no paragraph breaks, so a
 * pause of [PAUSE_SECONDS] or longer between two finalized words is taken as one.
 */
internal object TranscriptParagraphs {
    const val PAUSE_SECONDS = 2.0

    /** Written into the recovery journal, so the break survives a crash like the words around it. */
    const val SEPARATOR = "\n\n"

    private val SEPARATOR_PATTERN = Regex("\\n\\s*\\n")

    /** True when the recognizer stayed silent long enough before [startSeconds] to start a paragraph. */
    fun startsParagraph(previousEndSeconds: Double?, startSeconds: Double?): Boolean {
        val previousEnd = previousEndSeconds ?: return false
        val start = startSeconds ?: return false
        return start - previousEnd >= PAUSE_SECONDS
    }

    /** The text of one finalized segment, marked as a new paragraph when it follows a long pause. */
    fun markStart(text: String, previousEndSeconds: Double?, startSeconds: Double?): String =
        if (startsParagraph(previousEndSeconds, startSeconds)) SEPARATOR + text else text

    /** Splits journaled text back into paragraphs; repeated separators add no empty ones. */
    fun paragraphs(text: String): List<String> =
        text.split(SEPARATOR_PATTERN).map(String::trim).filter(String::isNotEmpty)
}

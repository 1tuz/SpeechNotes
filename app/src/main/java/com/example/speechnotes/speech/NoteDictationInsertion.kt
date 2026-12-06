package com.example.speechnotes.speech

import com.example.speechnotes.Note

/** Immutable editor snapshot captured before a recording starts. */
data class NoteDictationTargetSnapshot(
    val noteId: Long,
    val title: String,
    val body: String,
    val selectionStart: Int,
    val selectionEnd: Int,
) {
    fun isValid(): Boolean = noteId > 0 && selectionStart in 0..body.length && selectionEnd in 0..body.length
}

/** A durable transcript note waiting to be inserted into its original editor snapshot. */
data class PendingNoteDictationInsertion(
    val token: Long,
    val temporaryNoteId: Long,
    val target: NoteDictationTargetSnapshot,
    val transcript: String,
)

data class DictationInsertionResult(val body: String, val cursor: Int)

/** Pure Markdown-safe text insertion and snapshot checks shared by the Activity/editor boundary. */
object NoteDictationInsertion {
    fun apply(target: NoteDictationTargetSnapshot, transcript: String): DictationInsertionResult? {
        if (!target.isValid()) return null
        val start = minOf(target.selectionStart, target.selectionEnd)
        val end = maxOf(target.selectionStart, target.selectionEnd)
        val spoken = transcript.trim()
        if (spoken.isEmpty()) return null

        val before = target.body.substring(0, start)
        val after = target.body.substring(end)
        val prefix = if (before.isNotEmpty() && !before.last().isWhitespace() && !spoken.first().isPunctuation()) " " else ""
        val suffix = if (after.isNotEmpty() && !after.first().isWhitespace() && !after.first().isPunctuation()) " " else ""
        val inserted = prefix + spoken + suffix
        val body = before + inserted + after
        return DictationInsertionResult(body, before.length + inserted.length)
    }

    fun targetMatches(note: Note?, target: NoteDictationTargetSnapshot): Boolean =
        note != null && note.id == target.noteId && note.title == target.title && note.text == target.body

    private fun Char.isPunctuation(): Boolean = !isLetterOrDigit() && !isWhitespace()
}

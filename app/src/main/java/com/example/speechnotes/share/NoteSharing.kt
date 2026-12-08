package com.example.speechnotes.share

import com.example.speechnotes.R
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.speechnotes.Note
import java.io.File

/** Plain text of one note: the title as a heading when there is one, then the body. */
internal fun notePlainText(note: Note): String =
    listOf(note.title, note.text).filter(String::isNotBlank).joinToString("\n\n")

/** Markdown export of one note; the title is kept as a level-one heading. */
internal fun noteMarkdown(context: Context, note: Note): String =
    "# ${note.title.ifBlank { context.getString(R.string.common_untitled) }}\n\n${note.text}\n"

internal fun safeFilename(context: Context, title: String): String = title
    .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
    .trim().trim('.').take(80).ifBlank { context.getString(R.string.share_subject_note) }

/**
 * Android Sharesheet and clipboard integration. Text goes as one plain message; Markdown goes as
 * one file per note through a FileProvider, so nothing needs storage permissions.
 */
object NoteSharing {
    const val MARKDOWN_MIME = "text/markdown"

    fun shareText(context: Context, notes: List<Note>) {
        if (notes.isEmpty()) return
        val content = notes.joinToString("\n\n———\n\n") { notePlainText(it) }
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, content)
            .putExtra(Intent.EXTRA_SUBJECT, notes.first().title.ifBlank { context.getString(R.string.share_subject_note) })
        context.startActivity(Intent.createChooser(intent, if (notes.size == 1) context.getString(R.string.share_title_one) else context.getString(R.string.share_title_many)))
    }

    /** Copies the plain text and returns it, so the caller can describe what was copied. */
    fun copy(context: Context, notes: List<Note>) {
        if (notes.isEmpty()) return
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.share_subject_note), notes.joinToString("\n\n———\n\n") { notePlainText(it) }))
    }

    fun shareMarkdown(context: Context, notes: List<Note>) {
        if (notes.isEmpty()) return
        val directory = File(context.cacheDir, "shared/${System.currentTimeMillis()}")
        check(directory.exists() || directory.mkdirs()) { context.getString(R.string.share_files_failed) }
        val authority = "${context.packageName}.fileprovider"
        val uris = ArrayList<Uri>(notes.size)
        notes.forEachIndexed { index, note ->
            val file = File(directory, exportFileName(context, notes, index, note))
            file.writeText(noteMarkdown(context, note))
            uris += FileProvider.getUriForFile(context, authority, file)
        }
        // The previous shares keep their files only until the next one needs the space.
        File(context.cacheDir, "shared").listFiles().orEmpty().filter { it != directory }.forEach { it.deleteRecursively() }
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        context.startActivity(
            Intent.createChooser(
                send.setType(MARKDOWN_MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                if (uris.size == 1) context.getString(R.string.share_send_markdown) else context.getString(R.string.share_send_markdown_files),
            ),
        )
    }

    /** Distinguishes same-named notes without extensions or counters on the single-note case. */
    private fun exportFileName(context: Context, notes: List<Note>, index: Int, note: Note): String {
        val base = safeFilename(context, note.title)
        val duplicates = notes.count { safeFilename(context, it.title) == base } > 1
        return if (duplicates) "$base (${index + 1}).md" else "$base.md"
    }

    /** Writes notes to the URIs the system document picker returned, in the same order. */
    fun exportTo(context: Context, targets: List<Uri>, notes: List<Note>) {
        targets.zip(notes).forEach { (uri, note) ->
            context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
                writer.write(noteMarkdown(context, note))
            } ?: error(context.getString(R.string.share_open_failed))
        }
    }
}

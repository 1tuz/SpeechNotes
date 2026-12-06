package com.example.speechnotes.share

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
internal fun noteMarkdown(note: Note): String =
    "# ${note.title.ifBlank { "Без названия" }}\n\n${note.text}\n"

internal fun safeFilename(title: String): String = title
    .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
    .trim().trim('.').take(80).ifBlank { "Заметка" }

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
            .putExtra(Intent.EXTRA_SUBJECT, notes.first().title.ifBlank { "Заметка" })
        context.startActivity(Intent.createChooser(intent, if (notes.size == 1) "Поделиться заметкой" else "Поделиться заметками"))
    }

    /** Copies the plain text and returns it, so the caller can describe what was copied. */
    fun copy(context: Context, notes: List<Note>) {
        if (notes.isEmpty()) return
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Заметка", notes.joinToString("\n\n———\n\n") { notePlainText(it) }))
    }

    fun shareMarkdown(context: Context, notes: List<Note>) {
        if (notes.isEmpty()) return
        val directory = File(context.cacheDir, "shared/${System.currentTimeMillis()}")
        check(directory.exists() || directory.mkdirs()) { "Не удалось подготовить файлы для отправки" }
        val authority = "${context.packageName}.fileprovider"
        val uris = ArrayList<Uri>(notes.size)
        notes.forEachIndexed { index, note ->
            val file = File(directory, exportFileName(notes, index, note))
            file.writeText(noteMarkdown(note))
            uris += FileProvider.getUriForFile(context, authority, file)
        }
        // The previous shares keep their files only until the next one needs the space.
        File(context.cacheDir, "shared").listFiles().orEmpty().filter { it != directory }.forEach { it.deleteRecursively() }
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        context.startActivity(
            Intent.createChooser(
                send.setType(MARKDOWN_MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                if (uris.size == 1) "Отправить Markdown" else "Отправить Markdown-файлы",
            ),
        )
    }

    /** Distinguishes same-named notes without extensions or counters on the single-note case. */
    private fun exportFileName(notes: List<Note>, index: Int, note: Note): String {
        val base = safeFilename(note.title)
        val duplicates = notes.count { safeFilename(it.title) == base } > 1
        return if (duplicates) "$base (${index + 1}).md" else "$base.md"
    }

    /** Writes notes to the URIs the system document picker returned, in the same order. */
    fun exportTo(context: Context, targets: List<Uri>, notes: List<Note>) {
        targets.zip(notes).forEach { (uri, note) ->
            context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
                writer.write(noteMarkdown(note))
            } ?: error("Не удалось открыть выбранный файл")
        }
    }
}

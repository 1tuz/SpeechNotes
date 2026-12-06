package com.example.speechnotes.ai

import android.content.Context
import com.example.speechnotes.Note
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class AiUndoSnapshot(val original: Note, val expectedAfter: Note)

/** App-private atomic storage for the single AI change that can currently be undone. */
class AiUndoSnapshotStore(context: Context) {
    private val file = File(context.applicationContext.filesDir, FILE_NAME)
    private val lock = Any()

    fun read(): AiUndoSnapshot? = synchronized(lock) {
        if (!file.exists()) return@synchronized null
        require(file.length() in HEADER_BYTES.toLong()..MAX_FILE_BYTES) { "Некорректный размер снимка отмены." }
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
            require(input.readInt() == MAGIC) { "Неизвестный формат снимка отмены." }
            // Snapshots written before pinning end after the timestamp of each note.
            val version = input.readInt()
            require(version == VERSION_1 || version == VERSION) { "Неизвестный формат снимка отмены." }
            val original = input.readNote(version >= VERSION)
            val expectedAfter = input.readNote(version >= VERSION)
            require(input.read() == -1) { "Лишние данные в снимке отмены." }
            require(original.id > 0 && original.id == expectedAfter.id) { "Идентификаторы снимка отмены не совпадают." }
            AiUndoSnapshot(original, expectedAfter)
        }
    }

    /** Writes the rollback data before the note mutation; the previous valid file survives a failed write. */
    fun write(snapshot: AiUndoSnapshot) = synchronized(lock) {
        require(snapshot.original.id > 0 && snapshot.original.id == snapshot.expectedAfter.id)
        file.parentFile?.let { check(it.exists() || it.mkdirs()) { "Не удалось создать каталог снимка отмены." } }
        val temporary = File(file.parentFile, "$FILE_NAME.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                DataOutputStream(BufferedOutputStream(output)).use { data ->
                    data.writeInt(MAGIC)
                    data.writeInt(VERSION)
                    data.writeNote(snapshot.original)
                    data.writeNote(snapshot.expectedAfter)
                    data.flush()
                    output.fd.sync()
                }
            }
            require(temporary.length() in HEADER_BYTES.toLong()..MAX_FILE_BYTES) {
                "Снимок отмены слишком велик для сохранения."
            }
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    fun clear() = synchronized(lock) {
        if (file.exists() && !file.delete()) error("Не удалось удалить снимок отмены.")
    }

    private fun DataOutputStream.writeNote(note: Note) {
        writeLong(note.id)
        writeString(note.title)
        writeString(note.text)
        writeLong(note.updatedAt)
        writeBoolean(note.pinned)
    }

    private fun DataInputStream.readNote(hasPinned: Boolean): Note {
        val id = readLong()
        val title = readString()
        val text = readString()
        val updatedAt = readLong()
        val pinned = if (hasPinned) readBoolean() else false
        require(id > 0 && updatedAt >= 0) { "Некорректная заметка в снимке отмены." }
        return Note(id, title, text, updatedAt, pinned)
    }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= MAX_FIELD_BYTES) { "Снимок отмены слишком велик." }
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readString(): String {
        val size = readInt()
        require(size in 0..MAX_FIELD_BYTES) { "Некорректное поле в снимке отмены." }
        val bytes = ByteArray(size)
        readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private companion object {
        const val FILE_NAME = "ai-undo-snapshot.bin"
        const val MAGIC = 0x534E5541
        const val VERSION_1 = 1
        const val VERSION = 2
        const val HEADER_BYTES = 8
        const val MAX_FIELD_BYTES = 16 * 1024 * 1024
        const val MAX_FILE_BYTES = 34L * 1024 * 1024
    }
}

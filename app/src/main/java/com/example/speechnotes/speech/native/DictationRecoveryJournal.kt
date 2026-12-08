package com.example.speechnotes.speech.native

import com.example.speechnotes.R
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.UUID

/** One durable finalized TinyASR event. Partial hypotheses are deliberately not journaled. */
data class DictationSegment(
    val eventId: String,
    val runId: String,
    val order: Long,
    val text: String,
    val startSeconds: Double?,
    val endSeconds: Double?,
    val capturedAtEpochMillis: Long,
)

/** One note's recoverable transcript, potentially spanning multiple recording runs. */
data class DictationRecoverySnapshot(
    val noteId: Long,
    val segments: List<DictationSegment>,
) {
    val transcript: String
        get() = segments.sortedBy(DictationSegment::order)
            .map(DictationSegment::text)
            .filter(String::isNotBlank)
            .joinToString(" ")
}

class DictationJournalCorruptedException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/**
 * Atomic, app-private write-ahead journal for finalized ASR events. Every mutator replaces the
 * complete snapshot atomically, so a process death yields either the old or the new valid state.
 */
class DictationRecoveryJournal internal constructor(private val file: File, private val errorContext: android.content.Context? = null) {
    private val lock = Any()

    constructor(context: android.content.Context) :
        this(File(context.applicationContext.filesDir, JOURNAL_FILENAME), context.applicationContext)

    /** Surfaced error text; null context (host-JVM tests) never reaches a user. */
    private fun errorMessage(resId: Int): String = errorContext?.getString(resId) ?: resId.toString()

    /** Returns the pending recovery snapshot without changing or deleting it. */
    fun read(): DictationRecoverySnapshot? = synchronized(lock) { readLocked() }

    /**
     * Resumes the current unacknowledged note journal, or creates one with a new stable note ID.
     * Call once per TinyASR run; each returned runId scopes a later TinyASR replace event.
     */
    fun beginRun(): Pair<DictationRecoverySnapshot, String> = synchronized(lock) {
        val snapshot = readLocked() ?: DictationRecoverySnapshot(newNoteId(), emptyList()).also(::writeLocked)
        snapshot to UUID.randomUUID().toString()
    }

    /** Appends once by eventId. Duplicate delivery of the same native event cannot duplicate text. */
    fun appendCommit(
        noteId: Long,
        runId: String,
        eventId: String,
        text: String,
        startSeconds: Double?,
        endSeconds: Double?,
        capturedAtEpochMillis: Long = System.currentTimeMillis(),
    ): DictationRecoverySnapshot = synchronized(lock) {
        require(text.isNotBlank()) { "A finalized dictation segment cannot be blank." }
        val current = requireCurrent(noteId)
        if (current.segments.any { it.eventId == eventId }) return@synchronized current
        val nextOrder = (current.segments.maxOfOrNull(DictationSegment::order) ?: -1L) + 1L
        val updated = current.copy(segments = current.segments + DictationSegment(
            eventId = eventId,
            runId = runId,
            order = nextOrder,
            text = text,
            startSeconds = startSeconds?.takeIf(Double::isFinite),
            endSeconds = endSeconds?.takeIf(Double::isFinite),
            capturedAtEpochMillis = capturedAtEpochMillis,
        ))
        writeLocked(updated)
        updated
    }

    /**
     * TinyASR replacement supersedes all commits from this native run, while retaining previously
     * recovered runs. The stable replacement event ID makes repeated delivery idempotent.
     */
    fun replaceRun(
        noteId: Long,
        runId: String,
        eventId: String,
        text: String,
        startSeconds: Double?,
        endSeconds: Double?,
        capturedAtEpochMillis: Long = System.currentTimeMillis(),
    ): DictationRecoverySnapshot = synchronized(lock) {
        val current = requireCurrent(noteId)
        val previousRun = current.segments.filter { it.runId == runId }
        val retained = current.segments.filterNot { it.runId == runId }
        val replacement = text.takeIf(String::isNotBlank)?.let {
            DictationSegment(
                eventId = eventId,
                runId = runId,
                order = previousRun.minOfOrNull(DictationSegment::order)
                    ?: ((retained.maxOfOrNull(DictationSegment::order) ?: -1L) + 1L),
                text = it,
                startSeconds = startSeconds?.takeIf(Double::isFinite),
                endSeconds = endSeconds?.takeIf(Double::isFinite),
                capturedAtEpochMillis = capturedAtEpochMillis,
            )
        }
        val updated = current.copy(segments = retained + listOfNotNull(replacement))
        writeLocked(updated)
        updated
    }

    /** Acknowledge only after the note with this ID is durably saved. */
    fun acknowledgeSaved(noteId: Long): Boolean = clear(noteId)

    /** Explicitly discard only the selected pending recording. */
    fun discard(noteId: Long): Boolean = clear(noteId)

    private fun clear(noteId: Long): Boolean = synchronized(lock) {
        val current = readLocked() ?: return@synchronized false
        require(current.noteId == noteId) { "Recovery journal note ID does not match." }
        if (file.exists() && !file.delete()) error(errorMessage(R.string.journal_clear_failed))
        true
    }

    private fun requireCurrent(noteId: Long): DictationRecoverySnapshot {
        val current = readLocked()
            ?: throw IllegalStateException(errorMessage(R.string.journal_missing))
        require(current.noteId == noteId) { "Recovery journal note ID does not match." }
        return current
    }

    private fun readLocked(): DictationRecoverySnapshot? {
        if (!file.exists()) return null
        return try {
            require(file.length() in 1..MAX_FILE_BYTES) { "Invalid recovery journal size." }
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                require(input.readInt() == MAGIC) { "Unknown recovery journal format." }
                require(input.readInt() == VERSION) { "Unsupported recovery journal version." }
                val noteId = input.readLong()
                require(noteId > 0) { "Invalid note ID in recovery journal." }
                val count = input.readInt()
                require(count in 0..MAX_SEGMENTS) { "Invalid segment count in recovery journal." }
                val segments = ArrayList<DictationSegment>(count)
                repeat(count) {
                    val segment = DictationSegment(
                        eventId = input.readString(),
                        runId = input.readString(),
                        order = input.readLong(),
                        text = input.readString(),
                        startSeconds = input.readNullableDouble(),
                        endSeconds = input.readNullableDouble(),
                        capturedAtEpochMillis = input.readLong(),
                    )
                    require(segment.eventId.isNotBlank() && segment.runId.isNotBlank())
                    require(segment.text.isNotBlank() && segment.order >= 0)
                    segments += segment
                }
                require(input.read() == -1) { "Trailing bytes in recovery journal." }
                require(segments.map(DictationSegment::eventId).distinct().size == segments.size) {
                    "Duplicate event IDs in recovery journal."
                }
                DictationRecoverySnapshot(noteId, segments.sortedBy(DictationSegment::order))
            }
        } catch (error: Exception) {
            throw DictationJournalCorruptedException(
                errorMessage(R.string.journal_corrupted),
                error,
            )
        }
    }

    private fun writeLocked(snapshot: DictationRecoverySnapshot) {
        require(snapshot.noteId > 0)
        require(snapshot.segments.size <= MAX_SEGMENTS)
        file.parentFile?.let { check(it.exists() || it.mkdirs()) { errorMessage(R.string.journal_dir_failed) } }
        val temporary = File(file.parentFile, "${file.name}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                DataOutputStream(BufferedOutputStream(output)).use { data ->
                    data.writeInt(MAGIC)
                    data.writeInt(VERSION)
                    data.writeLong(snapshot.noteId)
                    data.writeInt(snapshot.segments.size)
                    snapshot.segments.sortedBy(DictationSegment::order).forEach { segment ->
                        data.writeString(segment.eventId)
                        data.writeString(segment.runId)
                        data.writeLong(segment.order)
                        data.writeString(segment.text)
                        data.writeNullableDouble(segment.startSeconds)
                        data.writeNullableDouble(segment.endSeconds)
                        data.writeLong(segment.capturedAtEpochMillis)
                    }
                    data.flush()
                    output.fd.sync()
                }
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

    private fun newNoteId(): Long {
        var id: Long
        do {
            id = random.nextLong().ushr(1)
        } while (id == 0L)
        return id
    }

    private companion object {
        const val JOURNAL_FILENAME = "dictation-recovery.bin"
        const val MAGIC = 0x534E4A31
        const val VERSION = 1
        const val MAX_SEGMENTS = 100_000
        const val MAX_FILE_BYTES = 128L * 1024L * 1024L
        val random = SecureRandom()
    }
}

private fun DataOutputStream.writeString(value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    require(bytes.size <= MAX_STRING_BYTES) { "Dictation journal text segment is too large." }
    writeInt(bytes.size)
    write(bytes)
}

private fun DataInputStream.readString(): String {
    val size = readInt()
    require(size in 0..MAX_STRING_BYTES) { "Invalid string size in recovery journal." }
    val bytes = ByteArray(size)
    readFully(bytes)
    return bytes.toString(Charsets.UTF_8)
}

private fun DataOutputStream.writeNullableDouble(value: Double?) {
    writeBoolean(value != null)
    if (value != null) writeDouble(value)
}

private fun DataInputStream.readNullableDouble(): Double? =
    if (readBoolean()) readDouble().takeIf(Double::isFinite) ?: error("Invalid timestamp in recovery journal.")
    else null

private const val MAX_STRING_BYTES = 4 * 1024 * 1024

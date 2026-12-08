package com.example.speechnotes

import com.example.speechnotes.R
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Read diagnostics are returned separately so callers can show an error without crashing or hiding valid notes. */
data class NoteRepositoryLoadResult(
    val notes: List<Note>,
    val draft: Note?,
    val notesError: String? = null,
    val draftError: String? = null,
) {
    val canWrite: Boolean get() = notesError == null && draftError == null
    val errorMessage: String? get() = listOfNotNull(notesError, draftError).joinToString("\n").ifBlank { null }
}

/** A mutation was refused to preserve data that could not be decoded safely. */
class NoteRepositoryCorruptedException(message: String) : IllegalStateException(message)

/** Small local store; a voice note never needs an account or a network database. */
class NoteRepository(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = context.getSharedPreferences("notes", Context.MODE_PRIVATE)

    /**
     * Reads each entry independently, returning valid notes alongside explicit corruption status.
     * Invalid raw values remain untouched; all write APIs refuse to mutate while either key is corrupt.
     */
    fun loadWithStatus(): NoteRepositoryLoadResult = synchronized(preferences) {
        val values = runCatching { preferences.all }.getOrNull()
            ?: return@synchronized NoteRepositoryLoadResult(
                notes = emptyList(),
                draft = null,
                notesError = appContext.getString(R.string.storage_read_failed),
            )

        val itemsRead = readString(values, "items", "[]")
        val parsedNotes = itemsRead.value?.let(::parseNotes)
        val draftRead = readString(values, "draft", null)
        val parsedDraft = draftRead.value?.let(::parseDraft)

        NoteRepositoryLoadResult(
            notes = parsedNotes?.notes.orEmpty().sortedForDisplay(),
            draft = parsedDraft?.note,
            notesError = itemsRead.error ?: parsedNotes?.error,
            draftError = draftRead.error ?: parsedDraft?.error,
        )
    }

    /** Compatibility accessor. New callers should use [loadWithStatus] to surface read errors. */
    fun load(): List<Note> = loadWithStatus().notes

    /** Compatibility accessor. New callers should use [loadWithStatus] to surface read errors. */
    fun loadDraft(): Note? = loadWithStatus().draft

    fun save(notes: List<Note>) = mutateWhenReadable {
        check(preferences.edit().putString("items", notesJson(notes)).commit()) {
            appContext.getString(R.string.storage_write_failed)
        }
    }

    /** Atomically promotes a draft into the note list and removes its recovery copy. */
    fun saveAndClearDraft(notes: List<Note>) = mutateWhenReadable {
        check(preferences.edit().putString("items", notesJson(notes)).remove("draft").commit()) {
            appContext.getString(R.string.storage_draft_commit_failed)
        }
    }

    private fun notesJson(notes: List<Note>): String {
        val array = JSONArray()
        notes.forEach { note ->
            array.put(JSONObject().apply {
                put("id", note.id)
                put("title", note.title)
                put("text", note.text)
                put("updatedAt", note.updatedAt)
                // Absent means false, so notes written before pinning keep their exact bytes.
                if (note.pinned) put("pinned", true)
            })
        }
        return array.toString()
    }

    fun saveDraft(note: Note) {
        if (note.title.isBlank() && note.text.isBlank()) return
        val item = JSONObject().apply {
            put("id", note.id)
            put("title", note.title)
            put("text", note.text)
            put("updatedAt", note.updatedAt)
        }
        mutateWhenReadable {
            check(preferences.edit().putString("draft", item.toString()).commit()) {
                appContext.getString(R.string.storage_draft_write_failed)
            }
        }
    }

    fun clearDraft() = mutateWhenReadable {
        check(preferences.edit().remove("draft").commit()) { appContext.getString(R.string.storage_draft_commit_failed) }
    }

    private fun mutateWhenReadable(mutation: () -> Unit) = synchronized(preferences) {
        val status = loadWithStatus()
        val blockMessage = repositoryWriteBlockMessage(appContext.getString(R.string.storage_locked), status.notesError, status.draftError)
        if (blockMessage != null) throw NoteRepositoryCorruptedException(blockMessage)
        mutation()
    }

    private fun readString(values: Map<String, *>, key: String, default: String?): StringRead {
        if (!values.containsKey(key)) return StringRead(default, null)
        val value = values[key]
        return if (value is String) StringRead(value, null)
        else StringRead(null, appContext.getString(R.string.storage_field_read_failed, key))
    }

    private fun parseNotes(raw: String): NotesRead {
        val array = runCatching { JSONArray(raw) }.getOrElse {
            return NotesRead(emptyList(), appContext.getString(R.string.storage_list_read_failed))
        }
        val notes = mutableListOf<Note>()
        var error: String? = null
        for (index in 0 until array.length()) {
            val note = runCatching {
                val item = array.getJSONObject(index)
                Note(
                    id = item.getLong("id"),
                    title = item.optString("title"),
                    text = item.optString("text"),
                    updatedAt = item.getLong("updatedAt"),
                    pinned = item.optBoolean("pinned"),
                )
            }.getOrNull()
            if (note == null) {
                error = error ?: appContext.getString(R.string.storage_notes_read_failed)
            } else {
                notes += note
            }
        }
        return NotesRead(notes, error)
    }

    private fun parseDraft(raw: String): DraftRead {
        val draft = runCatching {
            val item = JSONObject(raw)
            Note(item.getLong("id"), item.optString("title"), item.optString("text"), item.getLong("updatedAt"))
                .takeIf { it.title.isNotBlank() || it.text.isNotBlank() }
        }.getOrElse {
            return DraftRead(null, appContext.getString(R.string.storage_draft_read_failed))
        }
        return DraftRead(draft, null)
    }

    private data class StringRead(val value: String?, val error: String?)
    private data class NotesRead(val notes: List<Note>, val error: String?)
    private data class DraftRead(val note: Note?, val error: String?)
}

/** Returns null only when both durable keys were read completely and are safe to rewrite. */
internal fun repositoryWriteBlockMessage(lockedMessage: String, notesError: String?, draftError: String?): String? {
    if (notesError == null && draftError == null) return null
    return buildList {
        add(lockedMessage)
        notesError?.let(::add)
        draftError?.let(::add)
    }.joinToString("\n")
}

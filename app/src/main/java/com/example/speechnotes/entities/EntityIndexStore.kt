package com.example.speechnotes.entities

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Cached recognition result per note, stored beside the note text (never inside it). Relative
 * phrases are frozen as absolute epoch values with the zone offset they were resolved in, so
 * re-opening a note never shifts "завтра" silently; the cache is only refreshed when the text
 * actually changes.
 */
class EntityIndexStore(context: Context) {

    private val directory = File(context.filesDir, "entity-index")

    fun load(noteId: Long): EntityCacheEntry? {
        val file = fileFor(noteId)
        if (!file.isFile) return null
        return runCatching { parse(file.readText()) }.getOrNull()
    }

    fun save(noteId: Long, entry: EntityCacheEntry) {
        runCatching {
            directory.mkdirs()
            fileFor(noteId).writeText(serialize(entry))
        }
    }

    fun delete(noteId: Long) {
        runCatching { fileFor(noteId).delete() }
    }

    private fun fileFor(noteId: Long) = File(directory, "$noteId.json")

    private fun serialize(entry: EntityCacheEntry): String {
        val entities = JSONArray()
        for (entity in entry.entities) {
            entities.put(JSONObject().apply {
                put("kind", entity.kind.name)
                put("start", entity.start)
                put("end", entity.end)
                put("text", entity.text)
                entity.epochMillis?.let { put("epoch", it) }
                entity.endEpochMillis?.let { put("endEpoch", it) }
                if (entity.relative) put("relative", true)
                if (entity.past) put("past", true)
                entity.title?.let { put("title", it) }
                entity.url?.let { put("url", it) }
                entity.serviceId?.let { put("serviceId", it) }
                entity.phone?.let { put("phone", it) }
                entity.email?.let { put("email", it) }
                entity.address?.let { put("address", it) }
                if (entity.eventStatus != EventStatus.SCHEDULED) put("eventStatus", entity.eventStatus.name)
            })
        }
        return JSONObject().apply {
            put("schema", SCHEMA_VERSION)
            put("textHash", entry.textHash)
            put("savedAt", entry.savedAtEpochMillis)
            put("zoneOffsetSeconds", entry.zoneOffsetSeconds)
            put("entities", entities)
        }.toString()
    }

    private fun parse(raw: String): EntityCacheEntry? {
        val root = JSONObject(raw)
        if (root.optInt("schema") != SCHEMA_VERSION) return null
        val entities = mutableListOf<DetectedEntity>()
        val array = root.optJSONArray("entities") ?: JSONArray()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val kind = runCatching { EntityKind.valueOf(item.getString("kind")) }.getOrNull() ?: continue
            entities += DetectedEntity(
                kind = kind,
                start = item.getInt("start"),
                end = item.getInt("end"),
                text = item.getString("text"),
                epochMillis = if (item.has("epoch")) item.getLong("epoch") else null,
                endEpochMillis = if (item.has("endEpoch")) item.getLong("endEpoch") else null,
                relative = item.optBoolean("relative"),
                past = item.optBoolean("past"),
                title = item.optString("title").ifEmpty { null },
                url = item.optString("url").ifEmpty { null },
                serviceId = item.optString("serviceId").ifEmpty { null },
                phone = item.optString("phone").ifEmpty { null },
                email = item.optString("email").ifEmpty { null },
                address = item.optString("address").ifEmpty { null },
                eventStatus = runCatching { EventStatus.valueOf(item.optString("eventStatus")) }
                    .getOrDefault(EventStatus.SCHEDULED),
            )
        }
        return EntityCacheEntry(
            textHash = root.getInt("textHash"),
            savedAtEpochMillis = root.getLong("savedAt"),
            zoneOffsetSeconds = root.getInt("zoneOffsetSeconds"),
            entities = entities,
        )
    }

    companion object {
        /** Bump when the entity model or the engine changes meaningfully; stale caches are dropped. */
        const val SCHEMA_VERSION = 1
    }
}

/** Persisted detection result for one note version. */
data class EntityCacheEntry(
    val textHash: Int,
    val savedAtEpochMillis: Long,
    val zoneOffsetSeconds: Int,
    val entities: List<DetectedEntity>,
) {
    fun matches(text: String): Boolean = textHash == text.hashCode()
}

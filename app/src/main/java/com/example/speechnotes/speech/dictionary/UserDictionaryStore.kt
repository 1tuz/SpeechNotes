package com.example.speechnotes.speech.dictionary

import android.content.Context
import com.example.speechnotes.R
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Counts of lines accepted, skipped as duplicates, and skipped as invalid during an import. */
data class DictionaryImportResult(val added: Int, val duplicates: Int, val invalid: Int)

/** Decoded dictionary text: usable rules plus lines that were not understood, kept verbatim. */
internal data class DictionaryParseResult(val rules: List<DictionaryRule>, val unparsed: List<String>)

/**
 * Text format shared by storage, import and export: one rule per line, "[x] source -> replacement"
 * or "[ ] source -> replacement"; '#' lines are comments. Pure Kotlin so it is unit-testable on the
 * host JVM, where org.json is not available.
 */
internal object DictionaryCodec {

    fun parse(lines: List<String>): DictionaryParseResult {
        val rules = mutableListOf<DictionaryRule>()
        val unparsed = mutableListOf<String>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith(COMMENT_PREFIX)) continue
            val rule = parseRule(line, rules.size + 1L)
            if (rule == null) unparsed += raw else rules += rule
        }
        return DictionaryParseResult(rules, unparsed)
    }

    fun format(rules: List<DictionaryRule>): String =
        rules.joinToString("\n") { line(it) }

    private fun line(rule: DictionaryRule): String {
        val marker = if (rule.enabled) ENABLED_MARKER else DISABLED_MARKER
        return "$marker ${rule.source} -> ${rule.replacement}"
    }

    private fun parseRule(line: String, id: Long): DictionaryRule? {
        if (line.length < 3 || line[0] != '[' || line[2] != ']') return null
        val enabled = when (line[1]) {
            'x', 'X' -> true
            ' ' -> false
            else -> return null
        }
        val body = line.substring(3).trimStart()
        // Canonical " -> " wins over the other separators, so a later "->" stays part of the data.
        val (separator, at) = SEPARATORS.firstNotNullOfOrNull { candidate ->
            body.indexOf(candidate).takeIf { it >= 0 }?.let { candidate to it }
        } ?: return null
        val source = normalizePhrase(body.substring(0, at)) ?: return null
        val replacement = normalizePhrase(body.substring(at + separator.length)) ?: return null
        return DictionaryRule(id, source, replacement, enabled)
    }

    private const val ENABLED_MARKER = "[x]"
    private const val DISABLED_MARKER = "[ ]"
    private const val COMMENT_PREFIX = "#"
    private val SEPARATORS = listOf(" -> ", "→", "\t")

    private fun normalizePhrase(value: String): String? = RecognitionCorrector.normalizePhrase(value)
}

/**
 * User dictionary of recognition fixes backed by a plain, easily editable text file. All decoding
 * and validation lives in pure Kotlin ([DictionaryCodec], [RecognitionCorrector]); this class is a
 * thin thread-safe wrapper with atomic writes, mirroring DictationRecoveryJournal.
 */
class UserDictionaryStore(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val file = File(context.applicationContext.filesDir, FILENAME)

    @Volatile private var current: List<DictionaryRule>? = null
    @Volatile private var unparsed: List<String> = emptyList()
    @Volatile private var unreadable = false

    /**
     * Immutable snapshot, safe to read from any thread. The same instance comes back until the
     * dictionary changes, which lets [RecognitionCorrector] reuse its compiled pattern.
     */
    fun rules(): List<DictionaryRule> = synchronized(lock) { loadLocked() }

    /** null + no change when validate(...) reports a problem; id = max existing id + 1. */
    fun add(source: String, replacement: String): DictionaryRule? = synchronized(lock) {
        val rules = loadLocked()
        if (RecognitionCorrector.validate(source, replacement, rules) != null) return@synchronized null
        val rule = DictionaryRule(
            id = nextId(rules),
            source = RecognitionCorrector.normalizePhrase(source)!!,
            replacement = RecognitionCorrector.normalizePhrase(replacement)!!,
        )
        writeLocked(rules + rule)
        rule
    }

    /** false when the rule is missing or the new pair is invalid (validating against all others). */
    fun update(id: Long, source: String, replacement: String): Boolean = synchronized(lock) {
        val rules = loadLocked()
        val index = rules.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized false
        if (RecognitionCorrector.validate(source, replacement, rules, id) != null) return@synchronized false
        val next = rules.toMutableList()
        next[index] = rules[index].copy(
            source = RecognitionCorrector.normalizePhrase(source)!!,
            replacement = RecognitionCorrector.normalizePhrase(replacement)!!,
        )
        writeLocked(next)
        true
    }

    fun remove(id: Long): Boolean = synchronized(lock) {
        val rules = loadLocked()
        val remaining = rules.filterNot { it.id == id }
        if (remaining.size == rules.size) return@synchronized false
        writeLocked(remaining)
        true
    }

    fun setEnabled(id: Long, enabled: Boolean): Boolean = synchronized(lock) {
        val rules = loadLocked()
        val index = rules.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized false
        if (rules[index].enabled == enabled) return@synchronized true
        val next = rules.toMutableList()
        next[index] = rules[index].copy(enabled = enabled)
        writeLocked(next)
        true
    }

    /**
     * merge=true keeps existing rules and appends only new sources (case-insensitive, normalized);
     * merge=false replaces the whole dictionary with the parsed rules. Invalid lines are counted
     * and skipped; the already stored unparsed lines stay preserved across both modes.
     */
    fun importText(text: String, merge: Boolean): DictionaryImportResult = synchronized(lock) {
        val parsed = DictionaryCodec.parse(text.lines())
        val rules = loadLocked()
        if (!merge) {
            writeLocked(parsed.rules)
            return@synchronized DictionaryImportResult(parsed.rules.size, 0, parsed.unparsed.size)
        }
        val seen = rules.mapTo(mutableSetOf()) { duplicateKey(it.source) }
        var nextIdValue = nextId(rules)
        val appended = mutableListOf<DictionaryRule>()
        var duplicates = 0
        for (rule in parsed.rules) {
            val key = duplicateKey(rule.source)
            if (key in seen) duplicates++ else {
                seen += key
                appended += rule.copy(id = nextIdValue++)
            }
        }
        if (appended.isNotEmpty()) writeLocked(rules + appended)
        DictionaryImportResult(appended.size, duplicates, parsed.unparsed.size)
    }

    fun exportText(): String = synchronized(lock) { DictionaryCodec.format(loadLocked()) }

    /**
     * Lazy read; an unreadable file yields an empty dictionary instead of throwing, and nothing is
     * written back until the first mutation.
     */
    private fun loadLocked(): List<DictionaryRule> {
        current?.let { return it }
        val parsed = if (!file.exists()) {
            DictionaryParseResult(emptyList(), emptyList())
        } else {
            runCatching { DictionaryCodec.parse(file.readLines()) }
                .onFailure { unreadable = true }
                .getOrDefault(DictionaryParseResult(emptyList(), emptyList()))
        }
        unparsed = parsed.unparsed
        val rules = parsed.rules
        current = rules
        return rules
    }

    /**
     * A file that could not be parsed is kept beside the dictionary before the first write replaces
     * it, so a damaged file is never silently lost.
     */
    private fun preserveUnreadable() {
        if (!unreadable) return
        unreadable = false
        if (file.exists()) {
            file.renameTo(File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}"))
        }
    }

    /** Atomic write via tmp file + fsync + ATOMIC_MOVE; the snapshot is swapped only on success. */
    private fun writeLocked(rules: List<DictionaryRule>) {
        file.parentFile?.let { parent ->
            check(parent.exists() || parent.mkdirs()) { appContext.getString(R.string.dict_store_dir_failed) }
        }
        preserveUnreadable()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8)).use { writer ->
                    if (rules.isNotEmpty()) {
                        writer.write(DictionaryCodec.format(rules))
                        writer.write("\n")
                    }
                    // Lines we could not parse stay at the end so no user data is silently dropped.
                    unparsed.forEach { line ->
                        writer.write(line)
                        writer.write("\n")
                    }
                    writer.flush()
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
            throw IllegalStateException(appContext.getString(R.string.dict_store_save_failed), error)
        }
        current = rules
    }

    private fun nextId(rules: List<DictionaryRule>): Long =
        (rules.maxOfOrNull(DictionaryRule::id) ?: 0L) + 1L

    private fun duplicateKey(source: String): String? =
        RecognitionCorrector.normalizePhrase(source)?.lowercase()

    private companion object {
        const val FILENAME = "user-dictionary.txt"
    }
}

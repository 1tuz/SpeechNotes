package com.example.speechnotes.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.speechnotes.Note
import org.json.JSONArray
import org.json.JSONObject
import com.example.speechnotes.speech.native.AiModelDownloadManager
import com.example.speechnotes.speech.native.NativeEngine
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/** A generated edit suggestion. The source text is always returned unchanged for review. */
data class CorrectionSuggestion(val originalText: String, val suggestedText: String)

/**
 * Local, review-only text operations. None of these operations writes to the note. Each instruction
 * is the whole prompt: a 0.8B model follows a plain Russian directive far better than an
 * analysis-style brief, which made it answer with commentary instead of the edited text.
 */
enum class NoteTextAction(val instruction: String) {
    PROOFREAD(
        "Исправь орфографические, грамматические и пунктуационные ошибки. Сохрани исходный язык, смысл, факты, имена, " +
            "числа, ссылки и Markdown. Не сокращай и не пересказывай текст. Верни только исправленный текст без анализа, " +
            "пояснений и служебных заголовков",
    ),
    STRUCTURE(
        "Оформи текст как аккуратную заметку в Markdown: заголовки разделов и списки там, где это уместно. " +
            "Сохрани исходный язык, смысл, факты, имена, числа и ссылки. Ничего не добавляй и не сокращай. " +
            "Верни только оформленный текст без пояснений",
    ),
    CHECKLIST(
        "Преврати перечисленные в тексте задачи и действия в Markdown чек-лист: по одной задаче в строке, " +
            "в виде «- [ ] задача». Сохрани исходный язык, факты, имена и числа. Существующие чекбоксы и их " +
            "состояние («[x]» — выполнено) сохраняй как есть. Не выдумывай задачи из обычных абзацев: если в " +
            "фрагменте нет явных задач, верни фрагмент без изменений. Верни только чек-лист без пояснений",
    ),
    SHORTEN(
        "Сократи текст, сохранив главные мысли, факты, имена, числа и исходный язык. " +
            "Верни только сокращённый текст без пояснений",
    ),
    TITLE("Придумай короткий заголовок из 3–7 слов на языке текста. Верни только заголовок без кавычек и точки"),
}

/** [modelLoading] is true between the start of a job and its first finished fragment. */
data class TextProcessingProgress(val completedChunks: Int, val totalChunks: Int, val modelLoading: Boolean = false)

/** [unchangedChunks] counts proofread fragments left as they were because every answer was rejected. */
data class TextProcessingSuggestion(
    val sourceSnapshot: String,
    val suggestedText: String,
    val jobId: String,
    val unchangedChunks: Int = 0,
)

/** RESUME reuses verified results (the default); RETRY discards them and runs every chunk again. */
enum class TextProcessingCheckpointMode { RESUME, RETRY }

/** Durable chunk result with enough metadata to reject stale, reordered, or damaged checkpoint data. */
internal data class SavedTextChunk(
    val index: Int,
    val sourceHash: String,
    val resultHash: String,
    val text: String,
)

/** Pure validation shared by checkpoint recovery and unit tests. Only a contiguous verified prefix resumes. */
internal object TextChunkCheckpointValidator {
    fun validPrefix(sourceChunks: List<String>, saved: List<SavedTextChunk>): List<String> {
        val prefix = mutableListOf<String>()
        for ((expectedIndex, record) in saved.withIndex()) {
            if (expectedIndex >= sourceChunks.size || record.index != expectedIndex || record.text.isBlank()) break
            if (record.sourceHash != sha256Hex(sourceChunks[expectedIndex])) break
            if (record.resultHash != sha256Hex(record.text)) break
            prefix += record.text
        }
        return prefix
    }
}

internal fun sha256Hex(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/** A note and its cosine-similarity score for a semantic search. */
data class NoteSearchResult(val noteId: Long, val score: Float, val matchedFragment: String? = null)

/**
 * Owns the optional on-device language and embedding engines. Loading and inference are serialized
 * on a worker thread; callbacks are posted back to the main thread. Nothing in this class writes to
 * a Note or replaces its text.
 */
class LocalAiRuntime(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val downloads = AiModelDownloadManager(appContext)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "local-ai-inference")
    }
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val jobPreferences = appContext.getSharedPreferences("local_ai_jobs", Context.MODE_PRIVATE)
    private val activeTextJobs = ConcurrentHashMap<String, TextJobControl>()

    @Volatile private var closed = false
    private var languageEngine: Engine? = null
    private var embeddingEngine: EmbeddingEngine? = null
    private var semanticIndex: MutableMap<Long, IndexedNote>? = null

    /** Generate a proposed correction while preserving the original for user review. */
    fun correctNoteText(
        originalText: String,
        onResult: (Result<CorrectionSuggestion>) -> Unit,
    ) {
        val jobId = "proofread-${fingerprint(originalText)}"
        processNoteText(originalText, NoteTextAction.PROOFREAD, jobId) { result ->
            onResult(result.map { CorrectionSuggestion(it.sourceSnapshot, it.suggestedText) })
        }
    }

    /** Process long notes in bounded sequential chunks and checkpoint each completed result.
     * The immutable source snapshot and operation are part of the checkpoint key, so a resumed
     * job can never silently apply results to edited note text. Results are returned for preview.
     */
    fun processNoteText(
        sourceSnapshot: String,
        action: NoteTextAction,
        jobId: String,
        checkpointMode: TextProcessingCheckpointMode = TextProcessingCheckpointMode.RESUME,
        onProgress: (TextProcessingProgress) -> Unit = {},
        onResult: (Result<TextProcessingSuggestion>) -> Unit,
    ) {
        if (jobId.isBlank()) {
            main.post { onResult(Result.failure(IllegalArgumentException("Не задан идентификатор обработки."))) }
            return
        }
        if (closed) {
            submit(onResult) { error("Local AI runtime is closed.") }
            return
        }
        // An existing Markdown structure converts into a checklist deterministically: the model
        // would only risk dropping or retelling items. Prose extraction still goes through Qwen.
        if (action == NoteTextAction.CHECKLIST) {
            MarkdownChecklistConverter.tryConvert(sourceSnapshot)?.let { converted ->
                main.post { onResult(Result.success(TextProcessingSuggestion(sourceSnapshot, converted, jobId))) }
                return
            }
        }
        val control = TextJobControl()
        if (activeTextJobs.putIfAbsent(jobId, control) != null) {
            main.post { onResult(Result.failure(IllegalStateException("Эта обработка уже выполняется."))) }
            return
        }
        submit(onResult, onFinished = { activeTextJobs.remove(jobId, control) }) {
            require(sourceSnapshot.isNotBlank()) { "В заметке нет текста для обработки." }
            ensureNotCancelled(control)
            // A title is decided by the opening of the note; longer texts would yield one title per fragment.
            val markdownChunks = if (action == NoteTextAction.TITLE) {
                listOf(MarkdownChunk(sourceSnapshot.take(TITLE_SOURCE_CHARS).trimEnd(), ""))
            } else {
                MarkdownChunker.splitWithSeparators(sourceSnapshot, TARGET_CHUNK_TOKENS)
            }
            val chunks = markdownChunks.map(MarkdownChunk::text)
            val checkpointKey = checkpointKey(jobId)
            val fingerprint = fingerprint(sourceSnapshot)
            val state = readCheckpoint(checkpointKey)
            val canResume = checkpointMode == TextProcessingCheckpointMode.RESUME &&
                state != null && state.optString("fingerprint") == fingerprint &&
                state.optString("action") == action.name &&
                state.optInt("total") == chunks.size &&
                state.optInt("pipelineVersion") == PROCESSING_PIPELINE_VERSION
            val saved = if (canResume) parseSavedChunks(state?.optJSONArray("results")) else emptyList()
            val results = TextChunkCheckpointValidator.validPrefix(chunks, saved).toMutableList()
            saveCheckpoint(checkpointKey, fingerprint, action, chunks, results)
            postProgress(onProgress, results.size, chunks.size)

            var unchangedChunks = 0
            // A completed checkpoint needs no model load. Retry is explicit and bypasses this path.
            if (results.size != chunks.size) {
                ensureNotCancelled(control)
                // Both runtimes are large; inference is serialized on the worker, so release the
                // other model before loading this one instead of retaining both in RAM.
                embeddingEngine?.close()
                embeddingEngine = null
                postProgress(onProgress, results.size, chunks.size, modelLoading = true)
                NativeEngine.LITERT.load(appContext.noBackupFilesDir)
                val engine = languageEngine ?: Engine(
                    EngineConfig(
                        modelPath = downloads.modelFile(AiModelDownloadManager.Model.QWEN_CORRECTION).absolutePath,
                        backend = Backend.CPU(),
                        cacheDir = FileCache.languageCache(appContext),
                    ),
                ).also { it.initialize(); languageEngine = it }

                try {
                    while (results.size < chunks.size) {
                        ensureNotCancelled(control)
                        val index = results.size
                        val chunk = chunks[index]
                        var accepted: String? = null
                        var rejection: String? = null
                        // A rejected answer gets exactly one reminder; proofreading then keeps the source.
                        for (attempt in 0 until MAX_ATTEMPTS_PER_CHUNK) {
                            ensureNotCancelled(control)
                            val prompt = TextProcessingPrompt.userMessage(chunk) +
                                if (attempt == 0) "" else TextProcessingPrompt.RETRY_REMINDER
                            val generated = generateText(engine, control, prompt, action)
                            rejection = AiOutputValidator.rejectionReason(action, chunk, generated)
                            if (rejection == null) {
                                accepted = when (action) {
                                    NoteTextAction.TITLE -> AiOutputValidator.cleanTitle(generated)?.replaceFirstChar(Char::titlecase) ?: generated
                                    NoteTextAction.CHECKLIST -> AiOutputValidator.normalizeChecklist(AiOutputValidator.cleanOutput(generated), chunk)
                                    else -> AiOutputValidator.cleanOutput(generated)
                                }
                                break
                            }
                            Log.d(LOG_TAG, "Fragment ${index + 1} rejected ($rejection): ${generated.take(160)}")
                        }
                        // Persist a complete result before observing cancellation. A cancel requested
                        // during inference therefore resumes at the next fragment, not this one.
                        results += when {
                            accepted != null -> accepted
                            action == NoteTextAction.PROOFREAD -> {
                                unchangedChunks++
                                chunk
                            }
                            else -> error("Не удалось обработать фрагмент ${index + 1}: $rejection")
                        }
                        saveCheckpoint(checkpointKey, fingerprint, action, chunks, results)
                        postProgress(onProgress, results.size, chunks.size)
                    }
                } finally {
                    control.conversation = null
                    // Nothing else is waiting: give the memory back instead of idling on half a gigabyte.
                    if (activeTextJobs.size <= 1) {
                        languageEngine?.close()
                        languageEngine = null
                    }
                }
            }
            ensureNotCancelled(control)
            val suggestion = joinProcessedChunks(results, markdownChunks)
            require(suggestion.isNotBlank()) { "Локальная модель не вернула текст." }
            TextProcessingSuggestion(sourceSnapshot, suggestion, jobId, unchangedChunks)
        }
    }

    private fun joinProcessedChunks(results: List<String>, chunks: List<MarkdownChunk>): String =
        buildString {
            results.forEachIndexed { index, result ->
                append(result)
                if (index < results.lastIndex) append(chunks[index].separatorAfter)
            }
        }

    /**
     * Aborts the running generation right away (LiteRT-LM 0.20.1 supports cancelling a conversation)
     * and stops the job before its next fragment. Finished fragments stay in the checkpoint.
     */
    fun cancelTextProcessing(jobId: String) {
        val control = activeTextJobs[jobId] ?: return
        control.cancelRequested.set(true)
        // The conversation may already be closed between two fragments; nothing to abort then.
        runCatching { control.conversation?.takeIf { it.isAlive }?.cancelProcess() }
    }

    fun clearTextProcessingCheckpoint(jobId: String) {
        jobPreferences.edit().remove(checkpointKey(jobId)).apply()
    }

    private fun ensureNotCancelled(control: TextJobControl) {
        if (control.cancelRequested.get()) {
            throw CancellationException("Обработка отменена. Завершённые фрагменты сохранены; можно продолжить.")
        }
    }

    private class TextJobControl {
        val cancelRequested = AtomicBoolean(false)
        /** The conversation that is generating right now, so a cancel can abort it in flight. */
        @Volatile var conversation: Conversation? = null
    }

    /**
     * Greedy decoding with thinking switched off in the chat template (the model's default is a
     * `<think>` block). Generation runs asynchronously on the engine while this worker waits, which
     * is what lets [cancelTextProcessing] interrupt it from the main thread.
     */
    private fun generateText(engine: Engine, control: TextJobControl, prompt: String, action: NoteTextAction): String {
        val conversation = engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(TextProcessingPrompt.systemMessage(action)),
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                maxOutputToken = if (action == NoteTextAction.TITLE) MAX_TITLE_OUTPUT_TOKENS else MAX_CHUNK_OUTPUT_TOKENS,
                thinkingConfig = ThinkingConfig(enableThinking = false),
            ),
        )
        control.conversation = conversation
        try {
            val finished = CountDownLatch(1)
            var failure: Throwable? = null
            // The callback streams token pieces, so every message has to be appended to get the answer.
            val text = StringBuilder()
            val channels = HashMap<String, StringBuilder>()
            conversation.sendMessageAsync(prompt, object : MessageCallback {
                override fun onMessage(message: Message) {
                    message.contents.contents.filterIsInstance<Content.Text>().forEach { text.append(it.text) }
                    message.channels.forEach { (name, value) -> channels.getOrPut(name) { StringBuilder() }.append(value) }
                }
                override fun onDone() {
                    finished.countDown()
                }
                override fun onError(error: Throwable) {
                    failure = error
                    finished.countDown()
                }
            })
            finished.await()
            failure?.let { throw it }
            return text.toString().trim().ifBlank { channels["final"]?.toString()?.trim().orEmpty() }
        } finally {
            control.conversation = null
            conversation.close()
        }
    }

    private fun postProgress(callback: (TextProcessingProgress) -> Unit, done: Int, total: Int, modelLoading: Boolean = false) {
        main.post { if (!closed) callback(TextProcessingProgress(done, total, modelLoading)) }
    }

    private fun checkpointKey(jobId: String) = "job_${fingerprint(jobId)}"
    private fun fingerprint(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun readCheckpoint(key: String): JSONObject? = runCatching {
        jobPreferences.getString(key, null)?.let(::JSONObject)
    }.getOrNull()
    private fun saveCheckpoint(
        key: String,
        fingerprint: String,
        action: NoteTextAction,
        sourceChunks: List<String>,
        results: List<String>,
    ) {
        val savedResults = JSONArray()
        results.forEachIndexed { index, text ->
            savedResults.put(JSONObject()
                .put("index", index)
                .put("sourceHash", sha256Hex(sourceChunks[index]))
                .put("resultHash", sha256Hex(text))
                .put("text", text))
        }
        check(jobPreferences.edit().putString(key, JSONObject().apply {
            put("fingerprint", fingerprint); put("action", action.name); put("total", sourceChunks.size)
            put("pipelineVersion", PROCESSING_PIPELINE_VERSION); put("results", savedResults)
        }.toString()).commit()) { "Could not save processing checkpoint." }
    }

    private fun parseSavedChunks(array: JSONArray?): List<SavedTextChunk> {
        if (array == null) return emptyList()
        val records = mutableListOf<SavedTextChunk>()
        for (index in 0 until array.length()) {
            val item = runCatching { array.getJSONObject(index) }.getOrNull() ?: break
            records += SavedTextChunk(
                index = item.optInt("index", -1),
                sourceHash = item.optString("sourceHash"),
                resultHash = item.optString("resultHash"),
                text = item.optString("text"),
            )
        }
        return records
    }

    /**
     * Embed a query and only changed note fragments with EmbeddingGemma's retrieval prompts.
     * Fragment vectors are stored locally so repeated searches do not re-embed the whole library.
     */
    fun semanticSearch(
        query: String,
        notes: List<Note>,
        onResult: (Result<List<NoteSearchResult>>) -> Unit,
    ) {
        // Snapshot mutable caller-owned lists before handing work to the executor.
        val noteSnapshot = notes.toList()
        submit(onResult) {
            require(query.isNotBlank()) { "Search query cannot be blank." }
            if (noteSnapshot.isEmpty()) return@submit emptyList()

            languageEngine?.close()
            languageEngine = null
            NativeEngine.LITERT.load(appContext.noBackupFilesDir)
            val engine = embeddingEngine ?: EmbeddingEngine(
                EmbeddingEngineConfig(
                    modelPath = downloads.modelFile(AiModelDownloadManager.Model.EMBEDDING_SEARCH).absolutePath,
                    backend = Backend.CPU(),
                    cacheDir = FileCache.embeddingCache(appContext),
                ),
            ).also { it.initialize(); embeddingEngine = it }

            val queryData = listOf(InputData.Text("task: search result | query: $query"))
            val options = EmbeddingOptions(normalize = true)
            val queryVector = mrlTruncate(engine.computeEmbedding(queryData, options).embedding)
            val fragments = updateSemanticIndex(engine, noteSnapshot, options)
            fragments.groupBy(IndexedFragment::noteId).mapNotNull { (noteId, noteFragments) ->
                val best = noteFragments.maxByOrNull { cosine(queryVector, it.embedding) } ?: return@mapNotNull null
                NoteSearchResult(noteId, cosine(queryVector, best.embedding), best.text)
            }.sortedByDescending(NoteSearchResult::score)
        }
    }

    /** Close both native engines and reject work submitted after closure. */
    override fun close() {
        if (closed) return
        closed = true
        activeTextJobs.values.forEach { it.cancelRequested.set(true) }
        worker.execute {
            synchronized(lock) {
                languageEngine?.let { runCatching { it.close() } }
                languageEngine = null
                embeddingEngine?.let { runCatching { it.close() } }
                embeddingEngine = null
                semanticIndex = null
            }
        }
        // Native teardown remains ordered after queued inference without blocking Activity teardown.
        worker.shutdown()
    }

    private fun <T> submit(
        callback: (Result<T>) -> Unit,
        onFinished: () -> Unit = {},
        operation: () -> T,
    ) {
        if (closed) {
            onFinished()
            main.post { callback(Result.failure(IllegalStateException("Локальный AI-модуль уже закрыт."))) }
            return
        }
        try {
            worker.execute {
                val result = runCatching {
                    check(!closed) { "Локальный AI-модуль уже закрыт." }
                    synchronized(lock) { operation() }
                }
                onFinished()
                main.post { if (!closed) callback(result) }
            }
        } catch (rejected: java.util.concurrent.RejectedExecutionException) {
            onFinished()
            main.post { callback(Result.failure(IllegalStateException("Локальный AI-модуль уже закрыт.", rejected))) }
        }
    }

    private fun cosine(left: FloatArray, right: FloatArray): Float {
        require(left.isNotEmpty() && left.size == right.size) {
            "The embedding model returned incompatible vectors."
        }
        var dot = 0.0
        var leftNorm = 0.0
        var rightNorm = 0.0
        for (index in left.indices) {
            val a = left[index].toDouble()
            val b = right[index].toDouble()
            dot += a * b
            leftNorm += a * a
            rightNorm += b * b
        }
        val denominator = sqrt(leftNorm * rightNorm)
        return if (denominator == 0.0) 0f else (dot / denominator).toFloat()
    }

    /**
     * Matryoshka truncation: keep the first [INDEX_DIMENSIONS] components of the full
     * [MODEL_OUTPUT_DIMENSIONS] vector and re-normalize, so stored and query vectors stay on the
     * same unit sphere and cosine stays meaningful.
     */
    private fun mrlTruncate(vector: FloatArray): FloatArray {
        require(vector.size >= INDEX_DIMENSIONS) { "Embedding model returned too few dimensions." }
        val truncated = FloatArray(INDEX_DIMENSIONS)
        var norm = 0.0
        for (index in 0 until INDEX_DIMENSIONS) {
            truncated[index] = vector[index]
            norm += vector[index].toDouble() * vector[index]
        }
        val scale = 1.0 / sqrt(norm).coerceAtLeast(1e-12)
        for (index in 0 until INDEX_DIMENSIONS) truncated[index] = (truncated[index] * scale).toFloat()
        return truncated
    }

    /** Drops the given notes' vectors right away instead of waiting for the next search rebuild. */
    fun dropNotesFromSemanticIndex(deletedNoteIds: Collection<Long>) {
        if (deletedNoteIds.isEmpty()) return
        val ids = deletedNoteIds.toSet()
        try {
            worker.execute {
                runCatching {
                    synchronized(lock) {
                        val index = semanticIndex ?: readSemanticIndex().also { semanticIndex = it }
                        if (ids.none(index::containsKey)) return@runCatching
                        val remaining = index.filterKeys { it !in ids }
                        semanticIndex = LinkedHashMap(remaining)
                        writeSemanticIndex(remaining)
                    }
                }.onFailure { Log.w(LOG_TAG, "Failed to purge deleted notes from the semantic index", it) }
            }
        } catch (rejected: java.util.concurrent.RejectedExecutionException) {
            // The runtime is closed; its index dies with the process anyway.
            Log.w(LOG_TAG, "Semantic index purge skipped: the AI runtime is closed", rejected)
        }
    }

    private fun updateSemanticIndex(
        engine: EmbeddingEngine,
        notes: List<Note>,
        options: EmbeddingOptions,
    ): List<IndexedFragment> {
        val index = semanticIndex ?: readSemanticIndex().also { semanticIndex = it }
        val updated = linkedMapOf<Long, IndexedNote>()
        val pending = mutableListOf<PendingFragment>()
        var changed = index.keys != notes.map(Note::id).toSet()

        notes.forEach { note ->
            val previous = index[note.id]
            val chunks = chunkText(note.text.ifBlank { note.title })
            val version = sha256("${note.title}\u0000${note.text}")
            val reusable = previous?.fragments.orEmpty().associateBy(IndexedFragment::contentHash)
            val fragments = chunks.mapIndexed { fragmentId, text ->
                val document = documentPrompt(note.title, text)
                val contentHash = sha256(document)
                val cached = reusable[contentHash]
                if (cached != null) cached.copy(fragmentId = fragmentId, version = version, text = text)
                else {
                    pending += PendingFragment(note.id, fragmentId, version, contentHash, text, document)
                    null
                }
            }
            updated[note.id] = IndexedNote(version, fragments.filterNotNull().toMutableList())
            if (previous?.version != version || fragments.any { it == null }) changed = true
        }

        // Keep batches bounded so a single search does not create one enormous inference batch.
        pending.chunked(INDEX_BATCH_SIZE).forEach { batch ->
            val vectors = engine.computeEmbeddingBatch(batch.map { listOf(InputData.Text(it.document)) }, options)
            require(vectors.size == batch.size) { "Embedding model returned an incomplete batch." }
            batch.forEachIndexed { indexInBatch, item ->
                require(vectors[indexInBatch].embedding.size == MODEL_OUTPUT_DIMENSIONS) {
                    "Embedding model returned an unexpected vector dimension."
                }
                updated[item.noteId]?.fragments?.add(
                    IndexedFragment(
                        noteId = item.noteId,
                        fragmentId = item.fragmentId,
                        version = item.version,
                        contentHash = item.contentHash,
                        text = item.text,
                        embedding = mrlTruncate(vectors[indexInBatch].embedding),
                    ),
                )
            }
        }

        if (changed || pending.isNotEmpty()) {
            semanticIndex = updated
            writeSemanticIndex(updated)
        }
        return updated.values.flatMap(IndexedNote::fragments)
    }

    private fun readSemanticIndex(): MutableMap<Long, IndexedNote> = runCatching {
        val file = semanticIndexFile(appContext)
        if (!file.isFile) return@runCatching linkedMapOf()
        val root = JSONObject(file.readText())
        if (root.optInt("schema") != INDEX_SCHEMA_VERSION || root.optString("model") != INDEX_MODEL_ID) return@runCatching linkedMapOf()
        val result = linkedMapOf<Long, IndexedNote>()
        val notes = root.optJSONArray("notes") ?: return@runCatching linkedMapOf()
        for (i in 0 until notes.length()) {
            val note = notes.getJSONObject(i)
            val id = note.getLong("id")
            val fragmentsJson = note.getJSONArray("fragments")
            val fragments = mutableListOf<IndexedFragment>()
            for (j in 0 until fragmentsJson.length()) {
                val item = fragmentsJson.getJSONObject(j)
                val vector = item.getJSONArray("embedding")
                require(vector.length() == INDEX_DIMENSIONS) { "Unexpected embedding dimensions" }
                fragments += IndexedFragment(
                    noteId = id,
                    fragmentId = item.getInt("fragmentId"),
                    version = note.getString("version"),
                    contentHash = item.getString("contentHash"),
                    text = item.getString("text"),
                    embedding = FloatArray(vector.length()) { vector.getDouble(it).toFloat() },
                )
            }
            result[id] = IndexedNote(note.getString("version"), fragments)
        }
        result
    }.getOrElse { error ->
        Log.w(LOG_TAG, "Ignoring unreadable semantic index; it will be rebuilt.", error)
        linkedMapOf()
    }

    private fun writeSemanticIndex(index: Map<Long, IndexedNote>) {
        val file = semanticIndexFile(appContext)
        val root = JSONObject().put("schema", INDEX_SCHEMA_VERSION).put("model", INDEX_MODEL_ID)
        val notes = JSONArray()
        index.forEach { (id, note) ->
            val fragments = JSONArray()
            note.fragments.sortedBy(IndexedFragment::fragmentId).forEach { fragment ->
                val vector = JSONArray()
                fragment.embedding.forEach(vector::put)
                fragments.put(JSONObject()
                    .put("fragmentId", fragment.fragmentId)
                    .put("contentHash", fragment.contentHash)
                    .put("text", fragment.text)
                    .put("embedding", vector))
            }
            notes.put(JSONObject().put("id", id).put("version", note.version).put("fragments", fragments))
        }
        root.put("notes", notes)
        val temporary = File(file.parentFile, "${file.name}.tmp")
        try {
            temporary.outputStream().use { stream ->
                stream.write(root.toString().toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            // POSIX rename replaces an old index atomically, so a process death cannot leave a gap.
            android.system.Os.rename(temporary.absolutePath, file.absolutePath)
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    private fun documentPrompt(title: String, text: String) =
        "title: ${title.trim().ifBlank { "none" }} | text: $text"

    /** Keeps fragments well below EmbeddingGemma's 2K-token input limit with context overlap. */
    private fun chunkText(source: String): List<String> {
        val text = source.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (text.isEmpty()) return emptyList()
        val chunks = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val limit = (start + MAX_FRAGMENT_CHARS).coerceAtMost(text.length)
            var end = limit
            if (limit < text.length) {
                val floor = start + MAX_FRAGMENT_CHARS / 2
                val paragraph = text.lastIndexOf("\n\n", limit).takeIf { it >= floor }?.plus(2)
                val line = text.lastIndexOf('\n', limit).takeIf { it >= floor }?.plus(1)
                val sentence = text.lastIndexOfAny(charArrayOf('.', '!', '?', '。', '！', '？'), limit - 1)
                    .takeIf { it >= floor && it + 1 < limit && text[it + 1].isWhitespace() }?.plus(1)
                end = listOfNotNull(paragraph, line, sentence).maxOrNull() ?: limit
            }
            val chunk = text.substring(start, end).trim()
            if (chunk.isNotEmpty()) chunks += chunk
            if (end == text.length) break
            var next = (end - FRAGMENT_OVERLAP_CHARS).coerceAtLeast(start + 1)
            while (next < end && !text[next].isWhitespace()) next++
            while (next < text.length && text[next].isWhitespace()) next++
            start = if (next > start) next else end
        }
        return chunks
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private data class IndexedNote(val version: String, val fragments: MutableList<IndexedFragment>)
    private data class IndexedFragment(
        val noteId: Long, val fragmentId: Int, val version: String,
        val contentHash: String, val text: String, val embedding: FloatArray,
    )
    private data class PendingFragment(
        val noteId: Long, val fragmentId: Int, val version: String,
        val contentHash: String, val text: String, val document: String,
    )

    private fun semanticIndexFile(context: Context) = File(context.filesDir, "semantic-embedding-index.json")

    private object FileCache {
        fun languageCache(context: Context) = java.io.File(context.cacheDir, "litertlm-qwen-cache").apply { mkdirs() }.absolutePath
        fun embeddingCache(context: Context) = java.io.File(context.cacheDir, "litertlm-embedding-cache").apply { mkdirs() }.absolutePath
    }

    private companion object {
        const val LOG_TAG = "LocalAiRuntime"
        const val MAX_CHUNK_OUTPUT_TOKENS = 1024
        const val MAX_TITLE_OUTPUT_TOKENS = 48
        const val TARGET_CHUNK_TOKENS = 450
        /** Fragments up to this size keep the model in "correct, do not retell" mode. */
        const val MAX_ATTEMPTS_PER_CHUNK = 2
        const val TITLE_SOURCE_CHARS = 1200
        const val PROCESSING_PIPELINE_VERSION = 8
        const val INDEX_SCHEMA_VERSION = 3
        const val INDEX_MODEL_ID = "embeddinggemma-2-text-270m-litertlm-8c9f652-mrl256"
        /** MRL truncation of the 768-dim output to the first 256 components, re-normalized. */
        const val INDEX_DIMENSIONS = 256
        /** Full model output before the MRL truncation; the index stores the 256-dim prefix. */
        const val MODEL_OUTPUT_DIMENSIONS = 768
        /** ~256-512 tokenizer tokens for Cyrillic and Latin text with a small overlap. */
        const val MAX_FRAGMENT_CHARS = 1200
        const val FRAGMENT_OVERLAP_CHARS = 180
        const val INDEX_BATCH_SIZE = 16
    }
}

/**
 * The chat is deliberately minimal: the operation is the system message and the fragment is the
 * plain user message. Marker tags and "fragment N of M" framing only taught the small model to
 * answer with an analysis of those markers.
 */
internal object TextProcessingPrompt {
    fun systemMessage(action: NoteTextAction): String = action.instruction

    fun userMessage(fragment: String): String = fragment

    /** Appended when the first answer was rejected for being commentary instead of text. */
    const val RETRY_REMINDER =
        "\n\nНапоминание: в ответе должен быть только текст для вставки в заметку, без анализа и пояснений."
}

/** Conservative byte-budget splitter. Prose lines prefer sentence boundaries, then word boundaries.
 * Fenced code blocks are kept intact; oversized blocks fail before inference.
 */
internal object MarkdownChunker {
    fun split(text: String, targetTokens: Int): List<String> =
        splitWithSeparators(text, targetTokens).map(MarkdownChunk::text)

    fun splitWithSeparators(text: String, targetTokens: Int): List<MarkdownChunk> {
        require(targetTokens > 0) { "Chunk token budget must be positive." }
        val maxBytes = targetTokens * 2
        val chunks = mutableListOf<MarkdownChunk>()
        val current = StringBuilder()
        var code = StringBuilder()
        var fence: String? = null
        var codeStartLine = 0
        var codeSeparatorBefore = ""

        fun appendUnit(unit: String, separatorBefore: String) {
            val unitBytes = unit.toByteArray(Charsets.UTF_8).size
            require(unitBytes <= maxBytes) {
                "Markdown code block beginning at line " + codeStartLine +
                    " exceeds the local AI chunk budget. Shorten or split that code block before processing."
            }
            val currentBytes = current.toString().toByteArray(Charsets.UTF_8).size
            val separatorBytes = separatorBefore.toByteArray(Charsets.UTF_8).size
            var flushed = false
            if (current.isNotEmpty() && currentBytes + separatorBytes + unitBytes > maxBytes) {
                val currentText = current.toString()
                val trimmedText = currentText.trimEnd()
                val boundary = currentText.substring(trimmedText.length) + separatorBefore
                if (trimmedText.isNotBlank()) chunks += MarkdownChunk(trimmedText, boundary)
                current.clear()
                flushed = true
            }
            if (current.isEmpty()) {
                if (!flushed && chunks.isNotEmpty()) {
                    // Whitespace-only units can land between a flushed chunk and the next text unit.
                    val previous = chunks.last()
                    chunks[chunks.lastIndex] = previous.copy(separatorAfter = previous.separatorAfter + separatorBefore)
                }
                if (unit.isNotEmpty()) current.append(unit)
            } else {
                current.append(separatorBefore).append(unit)
            }
        }

        val ticks = Char(96).toString().repeat(3)
        text.lines().forEachIndexed { index, line ->
            val separatorBeforeLine = if (index == 0) "" else "\n"
            val trimmed = line.trimStart()
            val marker = fenceMarker(trimmed, ticks)
            if (fence != null) {
                code.append('\n').append(line)
                if (marker != null && marker.first() == fence.first() && marker.length >= fence.length) {
                    appendCodeBlock(code.toString(), codeStartLine, maxBytes) {
                        appendUnit(it, codeSeparatorBefore)
                    }
                    fence = null
                    code = StringBuilder()
                }
            } else if (marker != null) {
                fence = marker
                codeStartLine = index + 1
                codeSeparatorBefore = separatorBeforeLine
                code.append(line)
            } else {
                splitLongLine(line, maxBytes).forEachIndexed { partIndex, part ->
                    appendUnit(part.text, if (partIndex == 0) separatorBeforeLine else part.separatorBefore)
                }
            }
        }
        if (fence != null) {
            appendCodeBlock(code.toString(), codeStartLine, maxBytes) {
                appendUnit(it, codeSeparatorBefore)
            }
        }
        if (current.isNotEmpty()) {
            val finalText = current.toString().trimEnd()
            if (finalText.isNotBlank()) chunks += MarkdownChunk(finalText, "")
        }
        return chunks.filter { it.text.isNotBlank() }.ifEmpty { listOf(MarkdownChunk(text, "")) }
    }

    private fun appendCodeBlock(block: String, startLine: Int, maxBytes: Int, append: (String) -> Unit) {
        val bytes = block.toByteArray(Charsets.UTF_8).size
        require(bytes <= maxBytes) {
            "Markdown code block beginning at line " + startLine + " is too large (" + bytes +
                " bytes; chunk budget is " + maxBytes + " bytes). Shorten or split the code block."
        }
        append(block)
    }

    private fun fenceMarker(line: String, ticks: String): String? {
        val char = line.firstOrNull()?.takeIf { it == ticks.first() || it == '~' } ?: return null
        val length = line.takeWhile { it == char }.length
        return if (length >= 3) char.toString().repeat(length) else null
    }

    private data class LongLinePart(val text: String, val separatorBefore: String)

    private fun splitLongLine(line: String, maxBytes: Int): List<LongLinePart> {
        if (line.toByteArray(Charsets.UTF_8).size <= maxBytes) return listOf(LongLinePart(line, ""))
        val chunks = mutableListOf<LongLinePart>()
        var remaining = line
        var separatorBefore = ""
        while (remaining.isNotEmpty()) {
            if (remaining.toByteArray(Charsets.UTF_8).size <= maxBytes) {
                chunks += LongLinePart(remaining, separatorBefore)
                break
            }
            val limit = charIndexAtByteBudget(remaining, maxBytes)
            val sentenceCut = (1..limit).lastOrNull { end ->
                end < remaining.length && remaining[end].isWhitespace() &&
                    remaining[end - 1] in charArrayOf('.', '!', '?', '…')
            }
            val wordCut = sentenceCut ?: (1..limit).lastOrNull { end ->
                end < remaining.length && remaining[end].isWhitespace()
            }
            if (wordCut == null) {
                // A hard cut inside a long token has no source whitespace separator.
                chunks += LongLinePart(remaining.substring(0, limit), separatorBefore)
                remaining = remaining.substring(limit)
                separatorBefore = ""
            } else {
                var separatorEnd = wordCut
                while (separatorEnd < remaining.length && remaining[separatorEnd].isWhitespace()) separatorEnd++
                var cut = wordCut
                while (cut > 0 && remaining[cut - 1].isWhitespace()) cut--
                chunks += LongLinePart(remaining.substring(0, cut), separatorBefore)
                separatorBefore = remaining.substring(cut, separatorEnd)
                remaining = remaining.substring(separatorEnd)
            }
        }
        return chunks.filter { it.text.isNotBlank() }
    }

    private fun charIndexAtByteBudget(text: String, maxBytes: Int): Int {
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            val chars = Character.charCount(point)
            val pointBytes = String(Character.toChars(point)).toByteArray(Charsets.UTF_8).size
            if (bytes + pointBytes > maxBytes) break
            bytes += pointBytes
            index += chars
        }
        return index.coerceAtLeast(1)
    }
}

/** Text sent to inference plus the original source delimiter that follows this chunk. */
internal data class MarkdownChunk(val text: String, val separatorAfter: String)

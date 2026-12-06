package com.example.speechnotes.diagnostics

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import com.example.speechnotes.ai.LocalAiRuntime
import com.example.speechnotes.ai.NoteTextAction
import com.example.speechnotes.ai.TextProcessingCheckpointMode
import com.example.speechnotes.ocr.OcrEngine
import com.example.speechnotes.speech.native.AiModelDownloadManager
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Debug builds only. `am start -n com.example.speechnotes/.MainActivity -a com.example.speechnotes.action.DIAG
 * --es diag <plan>` reads `cache/diag/<plan>.json` and writes `cache/diag/<plan>.report.txt`.
 */
object Diagnostics {
    private const val ACTION = "com.example.speechnotes.action.DIAG"

    fun maybeRun(context: Context, intent: Intent?): Boolean {
        if (intent?.action != ACTION) return false
        val name = intent.getStringExtra("diag")?.takeIf(String::isNotBlank) ?: return false
        val appContext = context.applicationContext
        Thread({
            Log.i(TAG, "run $name: start")
            try {
                val directory = File(appContext.cacheDir, "diag").apply { mkdirs() }
                val plan = JSONObject(File(directory, "$name.json").readText())
                val report = Report(directory, name)
                try {
                    when (plan.optString("kind", "ai")) {
                        "ai" -> AiProbe(appContext, plan, report).run()
                        "embed" -> EmbedProbe(appContext, plan, report).run()
                        "ocr" -> OcrProbe(appContext, plan, report).run()
                        else -> report.line("Unknown plan kind.")
                    }
                } finally {
                    report.close()
                }
                Log.i(TAG, "run $name: done")
            } catch (error: Throwable) {
                Log.e(TAG, "run $name failed", error)
            }
        }, "sn-diag").start()
        return true
    }
}

private const val TAG = "SnDiag"

/** Everything goes to the report file; logcat gets a short line per entry. */
private class Report(private val directory: File, private val name: String) : AutoCloseable {
    private val text = StringBuilder()
    private val file get() = File(directory, "$name.report.txt")

    fun line(value: String) {
        text.append(value).append('\n')
        file.writeText(text.toString())
        Log.i(TAG, value.take(300))
    }

    fun block(title: String, body: String) {
        line("===== $title")
        line(body)
    }

    override fun close() = file.writeText(text.toString())
}

@OptIn(ExperimentalApi::class)
private class AiProbe(private val context: Context, private val plan: JSONObject, private val report: Report) {
    private val downloads = AiModelDownloadManager(context)
    private val modelFile = downloads.modelFile(AiModelDownloadManager.Model.QWEN_CORRECTION)

    fun run() {
        report.block(
            "model info",
            runCatching {
                ModelInfo.from(modelFile.absolutePath).use { "maxContextTokens=${it.maxContextTokens()} minRuntime=${it.minRuntimeVersion()}" }
            }.getOrElse { "unavailable: $it" },
        )
        if (plan.optBoolean("pipeline")) {
            runPipeline()
            return
        }
        if (plan.optBoolean("streamProbe")) {
            streamProbe()
            return
        }
        val thinkingModes = plan.optJSONArray("thinking")?.let { array -> (0 until array.length()).map(array::getBoolean) } ?: listOf(false)
        val variants = plan.getJSONArray("variants")
        val samples = plan.getJSONArray("samples")
        val sharedEngine = if (plan.optString("engine", "shared") == "shared") openEngine() else null
        try {
            for (thinking in thinkingModes) {
                for (variantIndex in 0 until variants.length()) {
                    val variant = variants.getJSONObject(variantIndex)
                    for (sampleIndex in 0 until samples.length()) {
                        val freshEngine = sharedEngine ?: openEngine()
                        try {
                            runSample(freshEngine, thinking, variant, samples.getString(sampleIndex), variantIndex == 0 && sampleIndex == 0)
                        } finally {
                            if (sharedEngine == null) freshEngine.close()
                        }
                    }
                }
                if (plan.optBoolean("cancelTest") && sharedEngine != null) cancelTest(sharedEngine, thinking)
            }
        } finally {
            sharedEngine?.close()
        }
    }

    private fun openEngine(): Engine {
        val started = SystemClock.elapsedRealtime()
        val engine = Engine(
            EngineConfig(modelPath = modelFile.absolutePath, backend = Backend.CPU(), cacheDir = File(context.cacheDir, "diag-engine").apply { mkdirs() }.absolutePath),
        )
        engine.initialize()
        report.line("engine initialized in ${SystemClock.elapsedRealtime() - started} ms")
        return engine
    }

    private fun sampler() = SamplerConfig(
        topK = plan.optInt("topK", 1),
        topP = plan.optDouble("topP", 1.0),
        temperature = plan.optDouble("temperature", 0.0),
    )

    private fun config(thinking: Boolean, system: String, fewShot: List<Message>): ConversationConfig = ConversationConfig(
        systemInstruction = system.takeIf(String::isNotBlank)?.let(Contents::of),
        initialMessages = fewShot,
        samplerConfig = sampler(),
        maxOutputToken = plan.optInt("maxTokens", 600),
        thinkingConfig = ThinkingConfig(enableThinking = thinking),
    )

    private fun runSample(engine: Engine, thinking: Boolean, variant: JSONObject, sample: String, renderTemplate: Boolean) {
        val name = variant.optString("name", "variant")
        val userText = variant.optString("user", "{text}").replace("{text}", sample)
        val fewShot = mutableListOf<Message>()
        variant.optJSONArray("fewshot")?.let { turns ->
            for (index in 0 until turns.length()) {
                val turn = turns.getJSONObject(index)
                fewShot += Message.user(turn.getString("user"))
                fewShot += Message.model(turn.getString("model"))
            }
        }
        val started = SystemClock.elapsedRealtime()
        engine.createConversation(config(thinking, variant.optString("system"), fewShot)).use { conversation ->
            val created = SystemClock.elapsedRealtime()
            if (renderTemplate && plan.optBoolean("renderTemplate")) {
                report.block("template preface [$name thinking=$thinking]", conversation.renderPrefaceIntoString())
                report.block("template user [$name thinking=$thinking]", conversation.renderMessageIntoString(Message.user(userText), emptyMap()))
            }
            val response = conversation.sendMessage(userText)
            val finished = SystemClock.elapsedRealtime()
            val benchmark = benchmark(conversation)
            val output = response.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            report.block(
                "[$name thinking=$thinking] sample: $sample",
                "output (${finished - started} ms, conversation ${created - started} ms, $benchmark):\n$output\n--- channels: ${response.channels.mapValues { it.value.take(600) }}",
            )
        }
    }

    /** Read through reflection: the accessor is experimental and its Kotlin name is not stable across releases. */
    private fun benchmark(conversation: com.google.ai.edge.litertlm.Conversation): String = runCatching {
        val info = conversation.javaClass.getMethod("getBenchmarkInfo").invoke(conversation)
        val speed = info?.javaClass?.getMethod("getLastDecodeTokensPerSecond")?.invoke(info)
        val tokens = info?.javaClass?.getMethod("getLastDecodeTokenCount")?.invoke(info)
        "decode ${"%.1f".format((speed as? Double) ?: 0.0)} tok/s, $tokens tokens"
    }.getOrDefault("benchmark unavailable")

    private fun cancelTest(engine: Engine, thinking: Boolean) {
        engine.createConversation(config(thinking, "", emptyList())).use { conversation ->
            val latch = CountDownLatch(1)
            val outcome = AtomicReference<String>()
            val worker = Thread {
                try {
                    conversation.sendMessageAsync(
                        "Напиши подробный рассказ о море на пятьсот слов.",
                        object : MessageCallback {
                            override fun onMessage(message: Message) = Unit
                            override fun onDone() {
                                outcome.set("done")
                                latch.countDown()
                            }
                            override fun onError(error: Throwable) {
                                outcome.set("error: $error")
                                latch.countDown()
                            }
                        },
                    )
                } catch (error: Throwable) {
                    outcome.set("throw: $error")
                    latch.countDown()
                }
            }
            val started = SystemClock.elapsedRealtime()
            worker.start()
            Thread.sleep(400)
            conversation.cancelProcess()
            val returned = latch.await(60, TimeUnit.SECONDS)
            report.line("cancel test (thinking=$thinking): outcome=${outcome.get()} returned=$returned after ${SystemClock.elapsedRealtime() - started} ms")
            worker.join(5_000)
        }
    }

    /** Logs every partial message of the asynchronous API to learn whether it streams deltas or cumulative text. */
    private fun streamProbe() {
        openEngine().use { engine ->
            val variants = plan.getJSONArray("variants")
            val variant = variants.getJSONObject(0)
            val sample = plan.getJSONArray("samples").getString(0)
            engine.createConversation(config(false, variant.optString("system"), emptyList())).use { conversation ->
                val latch = CountDownLatch(1)
                val lines = mutableListOf<String>()
                conversation.sendMessageAsync(sample, object : MessageCallback {
                    override fun onMessage(message: Message) {
                        val text = message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                        lines += "delta len=${text.length} channels=${message.channels.keys} text=${text.replace("\n", "\\n")}"
                    }
                    override fun onDone() {
                        lines += "onDone"
                        latch.countDown()
                    }
                    override fun onError(error: Throwable) {
                        lines += "onError $error"
                        latch.countDown()
                    }
                })
                latch.await(120, TimeUnit.SECONDS)
                report.block("stream probe: $sample", lines.take(12).joinToString("\n") + "\n… total messages: ${lines.size - 1}")
            }
        }
    }

    /** The production chunked pipeline, as the editor calls it. */
    private fun runPipeline() {
        val action = NoteTextAction.valueOf(plan.optString("action", NoteTextAction.PROOFREAD.name))
        val runtime = LocalAiRuntime(context)
        val samples = plan.getJSONArray("samples")
        try {
            for (index in 0 until samples.length()) {
                val sample = samples.getString(index)
                val latch = CountDownLatch(1)
                val started = SystemClock.elapsedRealtime()
                var progress = ""
                runtime.processNoteText(
                    sample, action, "diag-$index-${sample.hashCode()}",
                    checkpointMode = TextProcessingCheckpointMode.RETRY,
                    onProgress = { progress = "${it.completedChunks}/${it.totalChunks}" },
                ) { result ->
                    result.onSuccess { suggestion ->
                        report.block("[pipeline ${action.name}] sample: $sample", "output (${SystemClock.elapsedRealtime() - started} ms, chunks $progress):\n${suggestion.suggestedText}")
                    }.onFailure { error ->
                        report.block("[pipeline ${action.name}] sample: $sample", "FAILED (${SystemClock.elapsedRealtime() - started} ms): $error")
                    }
                    latch.countDown()
                }
                if (!latch.await(20, TimeUnit.MINUTES)) report.line("pipeline sample $index timed out")
            }
        } finally {
            runtime.close()
        }
    }
}

/** Embedding sanity check: cosine similarity of query/document pairs in Russian and English. */
/**
 * Text recognition check. Every sample is either rendered from "lines" (a plain page whose text is
 * known) or read from "file" under cache/diag; optional "photo" effects (rotation, defocus) make a
 * rendered page look like a snapshot. The first recognition pays the model load, so each sample
 * is read twice and only the second time is reported.
 */
private class OcrProbe(private val context: Context, private val plan: JSONObject, private val report: Report) {
    fun run() {
        val samples = plan.optJSONArray("samples") ?: return
        val engine = OcrEngine(context, AiModelDownloadManager(context))
        report.line("supported=${engine.isSupported()} ready=${engine.isReady()}")
        val directory = File(context.cacheDir, "diag")
        for (index in 0 until samples.length()) {
            val sample = samples.getJSONObject(index)
            val name = sample.optString("name", "sample-$index")
            val bitmap = sample.optJSONObject("render")?.let { render(it) }
                ?: BitmapFactory.decodeFile(File(directory, sample.getString("file")).absolutePath)
            if (bitmap == null) {
                report.line("$name: cannot load image")
                continue
            }
            val photo = sample.optJSONObject("photo")
            val image = if (photo != null) asPhoto(bitmap, photo) else bitmap
            if (sample.optBoolean("save", true)) {
                File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            recognize(engine, image, name, image.width, image.height, index == 0)
            if (sample.optBoolean("boxes", true)) drawBoxes(engine, image, File(directory, "$name-boxes.png"))
            image.recycle()
            bitmap.recycle()
        }
        engine.release()
    }

    private fun recognize(engine: OcrEngine, image: Bitmap, name: String, width: Int, height: Int, first: Boolean) {
        if (first) {
            // Warms the model load so the reported time is the recognition alone.
            read(engine, image)
        }
        val started = SystemClock.elapsedRealtime()
        val outcome = read(engine, image)
        val millis = SystemClock.elapsedRealtime() - started
        report.block("$name (${width}x$height, $millis ms)", outcome)
    }

    /** Saves the image with every detected box and its text drawn, to see what the layout works with. */
    private fun drawBoxes(engine: OcrEngine, image: Bitmap, target: File) {
        val boxes = runCatching { engine.debugBoxes(image) }.getOrElse { "[]" }
        report.block("$target.name raw boxes", boxes)
        val copy = image.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(copy)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; textSize = 22f }
        JSONArray(boxes).let { array ->
            for (i in 0 until array.length()) {
                val box = array.getJSONObject(i)
                val cx = box.getDouble("cx").toFloat(); val cy = box.getDouble("cy").toFloat()
                val w = box.getDouble("w").toFloat(); val h = box.getDouble("h").toFloat()
                val angle = box.getDouble("angle").toDouble()
                paint.color = Color.rgb((i * 97) % 200 + 55, (i * 53) % 200 + 55, (i * 151) % 200 + 55)
                canvas.save()
                canvas.rotate(angle.toFloat(), cx, cy)
                canvas.drawRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, paint)
                canvas.restore()
                paint.style = Paint.Style.FILL
                canvas.drawText("#$i ${box.getString("text").take(24)}", 8f, 26f * (i % 40 + 1), paint)
                paint.style = Paint.Style.STROKE
            }
        }
        target.outputStream().use { copy.compress(Bitmap.CompressFormat.PNG, 100, it) }
        copy.recycle()
    }

    /** Runs on the diagnostic thread; the engine answers on the main thread. */
    private fun read(engine: OcrEngine, image: Bitmap): String {
        val latch = CountDownLatch(1)
        var outcome = ""
        engine.recognize(image) { result ->
            outcome = result.fold({ it.text }, { "ERROR: ${it.message}" })
            latch.countDown()
        }
        latch.await(120, TimeUnit.SECONDS)
        return outcome
    }

    /** A white page with the given lines; an empty line starts a new paragraph after a wider gap. */
    private fun render(spec: JSONObject): Bitmap {
        val width = spec.optInt("width", 1200)
        val textSize = spec.optDouble("textSize", 44.0).toFloat()
        val spacingAdd = spec.optDouble("lineSpacing", 10.0).toFloat()
        val paragraphGap = spec.optDouble("paragraphSpacing", 44.0).toFloat()
        val margin = spec.optInt("margin", 80)
        val lines: List<String> = spec.getJSONArray("lines").let { array -> (0 until array.length()).map(array::getString) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            this.textSize = textSize
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val textPaint = TextPaint(paint)
        val layouts = lines.map { line ->
            if (line.isEmpty()) null else StaticLayout.Builder.obtain(line, 0, line.length, textPaint, width - 2 * margin)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(spacingAdd, 1f).build()
        }
        val height = margin * 2 + layouts.sumOf { it?.height ?: paragraphGap.toInt() }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        var y = margin.toFloat()
        layouts.forEach { layout ->
            if (layout == null) y += paragraphGap else {
                canvas.save()
                canvas.translate(margin.toFloat(), y)
                layout.draw(canvas)
                canvas.restore()
                y += layout.height
            }
        }
        return bitmap
    }

    /** Rotation plus defocus (downscale, then up again) turn a clean page into something camera-like. */
    private fun asPhoto(source: Bitmap, spec: JSONObject): Bitmap {
        val degrees = spec.optDouble("rotate", 3.0).toFloat()
        val focus = spec.optDouble("focus", 2.0).toFloat()
        val rotated = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(rotated)
        canvas.drawColor(Color.rgb(236, 232, 224))
        val matrix = Matrix().apply {
            setRotate(degrees, source.width / 2f, source.height / 2f)
            postScale(0.94f, 0.94f, source.width / 2f, source.height / 2f)
        }
        canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        if (focus <= 1f) return rotated
        val small = Bitmap.createScaledBitmap(rotated, (rotated.width / focus).toInt(), (rotated.height / focus).toInt(), true)
        return Bitmap.createScaledBitmap(small, rotated.width, rotated.height, true)
    }
}

private class EmbedProbe(private val context: Context, private val plan: JSONObject, private val report: Report) {
    fun run() {
        val downloads = AiModelDownloadManager(context)
        val engine = com.google.ai.edge.litertlm.EmbeddingEngine(
            com.google.ai.edge.litertlm.EmbeddingEngineConfig(
                modelPath = downloads.modelFile(AiModelDownloadManager.Model.EMBEDDING_SEARCH).absolutePath,
                backend = Backend.CPU(),
                cacheDir = File(context.cacheDir, "diag-engine").absolutePath,
            ),
        )
        engine.initialize()
        val queries: List<String> = plan.optJSONArray("queries")?.let { array -> (0 until array.length()).map(array::getString) }.orEmpty()
        val documents: List<String> = plan.optJSONArray("documents")?.let { array -> (0 until array.length()).map(array::getString) }.orEmpty()
        val queryPrefix = plan.optString("queryPrefix", "task: search result | query: ")
        val documentPrefix = plan.optString("documentPrefix", "title: none | text: ")
        val started = SystemClock.elapsedRealtime()
        val queryVectors = engine.computeEmbeddingBatch(queries.map { listOf(com.google.ai.edge.litertlm.InputData.Text(queryPrefix + it)) }).map { it.embedding }
        val documentStarted = SystemClock.elapsedRealtime()
        val documentVectors = engine.computeEmbeddingBatch(documents.map { listOf(com.google.ai.edge.litertlm.InputData.Text(documentPrefix + it)) }).map { it.embedding }
        report.line("embedded ${queries.size} queries in ${documentStarted - started} ms and ${documents.size} documents in ${SystemClock.elapsedRealtime() - started} ms")
        queries.forEachIndexed { queryIndex, query ->
            val ranked = documents.indices.sortedByDescending { cosine(queryVectors[queryIndex], documentVectors[it]) }
            .take(4).joinToString(" | ") { "${it}: ${documents[it].take(40)} = ${"%.3f".format(cosine(queryVectors[queryIndex], documentVectors[it]))}" }
            report.block("query: $query", ranked)
        }
        engine.close()
    }

    private fun cosine(left: FloatArray, right: FloatArray): Float {
        var dot = 0.0
        var leftNorm = 0.0
        var rightNorm = 0.0
        for (index in left.indices) {
            dot += left[index] * right[index]
            leftNorm += left[index] * left[index]
            rightNorm += right[index] * right[index]
        }
        return (dot / Math.sqrt(leftNorm * rightNorm)).toFloat()
    }
}

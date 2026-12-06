package com.example.speechnotes.speech.lid

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.exp

/**
 * Optional audio language identification backed by the legacy Silero 95-language ONNX model.
 *
 * This class is compiled only in the optional tinyASR source set. Run [identify] on a worker
 * thread and pass accumulated speech-only, mono 16 kHz float PCM normalized to [-1, 1]. It does
 * not record audio or perform VAD. The model was trained on clips shorter than 20 seconds, so the
 * most recent 20 seconds are used for longer input. Inputs shorter than one second return null.
 *
 * The output scores are logits; this wrapper applies softmax and returns both the 95 language
 * candidates and the model's 58 language-group candidates. The language model is deprecated
 * upstream; callers should treat the probabilities as hints and keep an explicit-language path.
 */
class SileroLanguageIdentifier(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val languageLabels: List<LanguageLabel>
    private val groupLabels: List<List<String>>

    init {
        val options = OrtSession.SessionOptions()
        try {
            options.setIntraOpNumThreads(1)
            session = environment.createSession(
                copyModelAssetToPrivateStorage(appContext),
                options,
            )
        } finally {
            options.close()
        }
        languageLabels = readLanguageLabels(appContext)
        groupLabels = readGroupLabels(appContext)
        require(session.inputInfo.keys == setOf(INPUT_NAME)) {
            "Unexpected Silero LID inputs: ${session.inputInfo.keys}"
        }
        require(session.outputInfo.keys == setOf(LANGUAGE_OUTPUT_NAME, GROUP_OUTPUT_NAME)) {
            "Unexpected Silero LID outputs: ${session.outputInfo.keys}"
        }
        require(languageLabels.size == LANGUAGE_COUNT && groupLabels.size == GROUP_COUNT) {
            "Silero LID label maps do not match the pinned model"
        }
    }

    /**
     * Identify the likely language from speech already collected by the caller.
     *
     * This is a blocking inference call. Feed speech windows rather than microphone silence; for
     * continuous speech, a sliding window of up to 20 seconds lets the result follow language
     * changes. The model emits scores for every language and group, without a built-in confidence
     * threshold or `other` class.
     */
    @Synchronized
    fun identify(
        speechSamples: FloatArray,
        sampleRate: Int = SAMPLE_RATE,
        topCount: Int = DEFAULT_TOP_COUNT,
    ): LanguagePrediction? {
        check(!closed) { "SileroLanguageIdentifier is closed" }
        require(sampleRate == SAMPLE_RATE) { "Silero LID expects 16 kHz mono samples" }
        require(topCount > 0) { "topCount must be positive" }
        if (speechSamples.size < MIN_SAMPLES) return null

        val window = if (speechSamples.size > MAX_SAMPLES) {
            speechSamples.copyOfRange(speechSamples.size - MAX_SAMPLES, speechSamples.size)
        } else {
            speechSamples
        }
        require(window.all { it.isFinite() && it in -1.0f..1.0f }) {
            "Speech samples must be finite float PCM normalized to [-1, 1]"
        }

        val inputBuffer: FloatBuffer = ByteBuffer
            .allocateDirect(window.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(window)
            .apply { rewind() }
        OnnxTensor.createTensor(environment, inputBuffer, longArrayOf(1L, window.size.toLong())).use { input ->
            session.run(mapOf(INPUT_NAME to input)).use { result ->
                val languageLogits = outputVector(result, LANGUAGE_OUTPUT_NAME)
                val groupLogits = outputVector(result, GROUP_OUTPUT_NAME)
                require(languageLogits.size == languageLabels.size) {
                    "Unexpected language score count: ${languageLogits.size}"
                }
                require(groupLogits.size == groupLabels.size) {
                    "Unexpected language-group score count: ${groupLogits.size}"
                }
                val languageProbabilities = languageLogits.softmax()
                val groupProbabilities = groupLogits.softmax()
                return LanguagePrediction(
                    languages = languageProbabilities
                        .topIndices(topCount)
                        .map { index ->
                            val label = languageLabels[index]
                            LanguageCandidate(label.tag, label.name, languageProbabilities[index])
                        },
                    groups = groupProbabilities
                        .topIndices(topCount)
                        .map { index ->
                            LanguageGroupCandidate(groupLabels[index], groupProbabilities[index])
                        },
                    speechDurationSeconds = window.size.toFloat() / SAMPLE_RATE,
                )
            }
        }
    }

    @Volatile
    private var closed = false

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            session.close()
        }
    }

    private fun outputVector(result: OrtSession.Result, name: String): FloatArray {
        val value = result.get(name).orElseThrow { IllegalStateException("Missing LID output: $name") }
        val tensor = value as? OnnxTensor
            ?: throw IllegalStateException("Silero LID output $name is not a tensor")
        val buffer = tensor.floatBuffer
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    private data class LanguageLabel(val tag: String, val name: String)

    private fun FloatArray.softmax(): FloatArray {
        if (isEmpty()) return this
        val maxLogit = maxOrNull() ?: return this
        val probabilities = FloatArray(size)
        var total = 0.0
        forEachIndexed { index, value ->
            val probability = exp((value - maxLogit).toDouble())
            probabilities[index] = probability.toFloat()
            total += probability
        }
        if (total == 0.0 || !total.isFinite()) return FloatArray(size)
        for (index in probabilities.indices) probabilities[index] = (probabilities[index] / total).toFloat()
        return probabilities
    }

    private fun FloatArray.topIndices(count: Int): List<Int> = indices
        .sortedByDescending { this[it] }
        .take(count.coerceAtMost(size))

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val MIN_SAMPLES = SAMPLE_RATE
        private const val MAX_SAMPLES = 20 * SAMPLE_RATE
        private const val DEFAULT_TOP_COUNT = 3
        private const val MODEL_VERSION = "bf21c4f59503dc182ab4d69328889b93c51bf70f"
        private const val MODEL_ASSET = "lang_classifier_95.onnx"
        private const val LANGUAGE_LABELS_ASSET = "lang_dict_95.json"
        private const val GROUP_LABELS_ASSET = "lang_group_dict_95.json"
        private const val INPUT_NAME = "input"
        private const val LANGUAGE_OUTPUT_NAME = "output"
        private const val GROUP_OUTPUT_NAME = "2038"
        private const val LANGUAGE_COUNT = 95
        private const val GROUP_COUNT = 58

        private fun copyModelAssetToPrivateStorage(context: Context): String {
            val directory = File(context.filesDir, "models/silero-lid95/$MODEL_VERSION")
            if (!directory.exists() && !directory.mkdirs()) {
                throw IllegalStateException("Unable to create the Silero LID model directory")
            }
            val model = File(directory, MODEL_ASSET)
            if (!model.isFile || model.length() == 0L) {
                val temporary = File(directory, "$MODEL_ASSET.tmp")
                context.assets.open(MODEL_ASSET).use { input ->
                    temporary.outputStream().use { output -> input.copyTo(output) }
                }
                if (!temporary.renameTo(model)) {
                    temporary.delete()
                    throw IllegalStateException("Unable to install the Silero LID model")
                }
            }
            return model.absolutePath
        }

        private fun readLanguageLabels(context: Context): List<LanguageLabel> {
            val json = context.assets.open(LANGUAGE_LABELS_ASSET).bufferedReader().use { it.readText() }
            val labels = JSONObject(json)
            return (0 until labels.length()).map { index ->
                val text = labels.getString(index.toString())
                val tag = text.substringBefore(',').trim()
                val name = text.substringAfter(',', text).trim()
                LanguageLabel(tag, name)
            }
        }

        private fun readGroupLabels(context: Context): List<List<String>> {
            val json = context.assets.open(GROUP_LABELS_ASSET).bufferedReader().use { it.readText() }
            val labels = JSONObject(json)
            return (0 until labels.length()).map { index ->
                val group = labels.getJSONArray(index.toString())
                (0 until group.length()).map { labelIndex -> group.getString(labelIndex) }
            }
        }
    }
}

data class LanguageCandidate(
    /** ISO 639 language code from the Silero label map, sometimes with a region (for example `zh-HK`). */
    val languageTag: String,
    val displayName: String,
    /** Softmax probability within all 95 language classes. */
    val probability: Float,
)

data class LanguageGroupCandidate(
    val languages: List<String>,
    /** Softmax probability within all 58 Silero language groups. */
    val probability: Float,
)

data class LanguagePrediction(
    val languages: List<LanguageCandidate>,
    val groups: List<LanguageGroupCandidate>,
    val speechDurationSeconds: Float,
)

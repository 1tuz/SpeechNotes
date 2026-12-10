package com.example.speechnotes.speech.diarization

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import com.example.speechnotes.speech.audio.MediaCodecAudioDecoder
import java.nio.FloatBuffer

/**
 * One CPU-only, bounded-memory pass over 16 kHz mono PCM. Owns both ONNX sessions and the native
 * clusterer only while a recording or imported file is being processed.
 *
 * Segmentation slides a 10 s window with a 2.5 s hop (the reference configuration for this
 * model); the final partial window is zero-padded like in sherpa-onnx. Speaker embeddings come
 * only from clean solo spans (never the cyclic wrap of short scraps); overlapping-speech
 * fallbacks are marked so they can never train a profile.
 */
class SpeakerDiarizationProcessor(private val context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
    }
    private val kit = SpeakerDiarizationModelKit(context)
    private val files = kit.verifiedModelFiles()
    private val segmentation = environment.createSession(files.segmentation.absolutePath, options)
    private val embedding = environment.createSession(files.embedding.absolutePath, options)
    // Имена входов читаются из модели, а не константой: общий с вебом экспорт
    // pyannote зовёт вход x, ReDimNet — wav (не полагаемся на литералы).
    private val segmentationInput = segmentation.inputNames.first()
    private val embeddingInput = embedding.inputNames.first()

    /** Geometry read from the model export; constants fall back to the known pyannote-3.0 export. */
    private val windowSamples = segmentation.metadataLong("window_size", 160_000L).toInt()
    private val frameStride = segmentation.metadataLong("receptive_field_shift", 270L).toInt().coerceAtLeast(1)
    private val hopSamples = (windowSamples / HOP_RATIO).coerceAtLeast(1)
    private val cluster = SpeakerClusterNative.create(
        dimension = EMBEDDING_DIM,
        threshold = LIVE_MATCH_SIMILARITY,
        minDurationMs = MIN_LEARN_MS,
        minQuality = MIN_QUALITY,
        learningRate = PROFILE_LEARNING_RATE,
        clusterDistanceThreshold = CLUSTER_DISTANCE_THRESHOLD,
        minClusterWeight = MIN_CLUSTER_WEIGHT_MS,
        minClusterSimilarity = MIN_CLUSTER_SIMILARITY,
    ).also { check(it != 0L) { "Could not initialize speaker clustering" } }

    private data class WindowRecord(
        val originMs: Long,
        val masks: ByteArray,
        val validFrames: Int,
        val turns: List<SpeakerTurn>,
        val observations: LongArray,
        val learnable: BooleanArray,
        val initialSpeakers: IntArray,
    )

    private val window = FloatArray(windowSamples)
    private var filled = 0
    private var windowStartSample = 0L
    private var nextSample = 0L
    private val records = ArrayList<WindowRecord>()
    private var closed = false

    /** PCM chunks may be small; only one 10 s inference window and compact embeddings are held. */
    fun accept(
        pcm: FloatArray,
        firstSample: Long = nextSample,
        onUpdate: (turns: List<SpeakerTurn>, coveredUntilMs: Long) -> Unit = { _, _ -> },
    ) {
        check(!closed)
        require(firstSample >= 0)
        if (firstSample != nextSample) {
            // A live worker can drop audio when it is behind; never splice unrelated times together.
            filled = 0
            windowStartSample = firstSample
            nextSample = firstSample
        }
        var source = 0
        while (source < pcm.size) {
            if (filled == 0) windowStartSample = nextSample
            val count = minOf(windowSamples - filled, pcm.size - source)
            pcm.copyInto(window, filled, source, source + count)
            filled += count
            source += count
            nextSample += count
            if (filled == windowSamples) {
                processWindow(windowSamples)
                // Keep the 7.5 s tail: the next window re-decodes it with 2.5 s of new context.
                System.arraycopy(window, hopSamples, window, 0, windowSamples - hopSamples)
                filled = windowSamples - hopSamples
                windowStartSample += hopSamples
                // Right after a window completes, nextSample is the last analyzed sample boundary.
                onUpdate(liveTurns(), nextSample * 1_000L / SAMPLE_RATE)
            }
        }
    }

    /** Runs the partial final window, then rebuilds earlier labels from global clustering. */
    fun finish(): List<SpeakerTurn> {
        check(!closed)
        if (filled >= MIN_FINAL_SAMPLES) {
            window.fill(0f, filled)
            processWindow(filled)
            filled = 0
        }
        SpeakerClusterNative.finalizeClusters(cluster)
        return globalTurns()
    }

    private fun processWindow(validSamples: Int) {
        val input = OnnxTensor.createTensor(environment, FloatBuffer.wrap(window), longArrayOf(1, 1, windowSamples.toLong()))
        val masks = input.use { tensor ->
            segmentation.run(mapOf(segmentationInput to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                SegmentationFrames.decode((result[0].value as Array<Array<FloatArray>>)[0])
            }
        }
        val originMs = windowStartSample * 1_000L / SAMPLE_RATE
        val validMs = validSamples * 1_000L / SAMPLE_RATE
        // Zero-padded tail frames decode garbage: exclude them from spans and the global merge.
        val validFrames = minOf(masks.size, validSamples / frameStride)
        val localTurns = SegmentationFrames.localTurns(masks, originMs, validMs, frameStride, SAMPLE_RATE)
        val observations = LongArray(LOCAL_VOICES) { -1L }
        val speakers = IntArray(LOCAL_VOICES) { -1 }
        val learnable = BooleanArray(LOCAL_VOICES)
        for (local in 0 until LOCAL_VOICES) {
            val solo = SegmentationFrames.soloSpans(masks, validFrames, local)
            var span = SegmentationFrames.spanEnvelopeMs(solo, frameStride, SAMPLE_RATE)
            var samples = SegmentationFrames.spanSamples(window, solo, frameStride, windowSamples)
            var overlappedFallback = false
            if (samples.size < MIN_EMBEDDING_SAMPLES) {
                // A voice that only ever overlaps carries no clean span: use its active audio,
                // marked non-learnable, so global clustering can still attribute it.
                val active = SegmentationFrames.activeSpans(masks, validFrames, local)
                val activeSamples = SegmentationFrames.spanSamples(window, active, frameStride, windowSamples)
                if (activeSamples.size < MIN_EMBEDDING_SAMPLES) continue
                span = SegmentationFrames.spanEnvelopeMs(active, frameStride, SAMPLE_RATE) ?: continue
                samples = activeSamples
                overlappedFallback = true
            }
            val envelope = span ?: continue
            val vector = runEmbedding(samples) ?: continue
            val quality = (samples.size.toFloat() / FULL_EMBEDDING_SAMPLES).coerceIn(0f, 1f)
            val startMs = originMs + envelope.first
            val endMs = originMs + envelope.second
            val assigned = SpeakerClusterNative.assign(
                cluster, vector, startMs, endMs, quality, overlappedFallback,
            ) ?: continue
            speakers[local] = assigned[0].toInt()
            observations[local] = assigned[1]
            learnable[local] = !overlappedFallback &&
                endMs - startMs >= MIN_LEARN_MS && quality >= MIN_QUALITY
        }
        constrainOverlappedVoices(masks, validFrames, observations, learnable)
        records += WindowRecord(originMs, masks, validFrames, localTurns, observations, learnable, speakers)
    }

    /**
     * When this window decoded two voices speaking over each other long enough, those two
     * embeddings describe different people: agglomeration must never merge them. The evidence
     * is single-window, so no cross-window powerset permutation can forge a false constraint.
     */
    private fun constrainOverlappedVoices(
        masks: ByteArray,
        validFrames: Int,
        observations: LongArray,
        learnable: BooleanArray,
    ) {
        for (first in 0 until LOCAL_VOICES) {
            for (second in first + 1 until LOCAL_VOICES) {
                if (!learnable[first] || !learnable[second]) continue
                val pairMask = ((1 shl first) or (1 shl second)).toByte()
                var pairFrames = 0
                val limit = minOf(validFrames, masks.size)
                for (frame in 0 until limit) {
                    if (masks[frame] == pairMask) pairFrames++
                }
                if (pairFrames * frameStride * 1_000L / SAMPLE_RATE >= MIN_PAIR_OVERLAP_MS) {
                    SpeakerClusterNative.constrain(cluster, observations[first], observations[second])
                }
            }
        }
    }

    private fun runEmbedding(samples: FloatArray): FloatArray? {
        val tensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(samples), longArrayOf(1, samples.size.toLong()))
        return tensor.use {
            embedding.run(mapOf(embeddingInput to it)).use { result ->
                @Suppress("UNCHECKED_CAST")
                (result[0].value as Array<FloatArray>)[0].copyOf()
            }
        }
    }

    /** Live preview: per-window turns with the online global label of each local voice. */
    private fun liveTurns(): List<SpeakerTurn> = buildList {
        records.forEach { record ->
            record.turns.forEach { turn ->
                val id = record.initialSpeakers[turn.speakerId]
                if (id >= 0) add(turn.copy(speakerId = id))
            }
        }
    }.sortedWith(compareBy(SpeakerTurn::startMs, SpeakerTurn::speakerId))

    /**
     * Final timeline: every window's frames vote on the shared grid after global relabeling
     * (reference: sherpa-onnx ComputeSpeakersPerFrame + FinalizeLabels), then runs merge.
     */
    private fun globalTurns(): List<SpeakerTurn> {
        val windows = records.map { record ->
            val speakerByVoice = IntArray(LOCAL_VOICES) { local ->
                val obs = record.observations[local]
                if (obs >= 0) SpeakerClusterNative.observationSpeaker(cluster, obs) else -1
            }
            SpeakerTimeline.WindowFrames(record.originMs, record.masks, record.validFrames, speakerByVoice)
        }
        return SpeakerTimeline.build(windows, frameStride, SAMPLE_RATE, GAP_MERGE_MS, MIN_TURN_MS)
    }

    override fun close() {
        if (closed) return
        closed = true
        SpeakerClusterNative.destroy(cluster)
        segmentation.close()
        embedding.close()
        options.close()
    }

    private fun OrtSession.metadataLong(key: String, fallback: Long): Long =
        runCatching { metadata.customMetadata[key] }.getOrNull()?.toLongOrNull() ?: fallback

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val LOCAL_VOICES = 3

        /** pyannote reference pipeline slides the 10 s window at 1/4 of its duration. */
        private const val HOP_RATIO = 4
        private const val FULL_EMBEDDING_SAMPLES = 48_000  // 3 s of clean speech = full quality
        private const val MIN_EMBEDDING_SAMPLES = 8_000    // 0.5 s: ReDimNet's documented minimum
        private const val MIN_FINAL_SAMPLES = 16_000

        // Provisional values evaluated on synthetic speech; real-conversation calibration is pending.
        private const val LIVE_MATCH_SIMILARITY = 0.50f
        private const val MIN_LEARN_MS = 1_500
        private const val MIN_QUALITY = 0.15f
        private const val PROFILE_LEARNING_RATE = 0.2f
        private const val CLUSTER_DISTANCE_THRESHOLD = 0.60f  // whiscribe: average-linkage cut
        private const val MIN_CLUSTER_WEIGHT_MS = 4_000f
        private const val MIN_CLUSTER_SIMILARITY = 0.30f
        private const val MIN_PAIR_OVERLAP_MS = 500L
        private const val GAP_MERGE_MS = 500L
        private const val MIN_TURN_MS = 200L

        private const val EMBEDDING_DIM = 192

        /**
         * Финальное распределение спикеров: единый с веб-версией алгоритм SharedDiarization
         * (глобальная average-linkage кластеризация) поверх OrtDiarizationBackend. Живые
         * подписи во время записи остаются предварительными; этот проход исправляет их
         * глобально. PCM файла собирается целиком (30-минутный лимит ≈115 МБ float),
         * бэкенд закрывается после одной операции.
         */
        fun processFile(
            context: Context,
            uri: Uri,
            onProgress: (Long, Long?) -> Unit = { _, _ -> },
            onPreview: (turns: List<SpeakerTurn>, coveredUntilMs: Long) -> Unit = { _, _ -> },
        ): List<SpeakerTurn> {
            val chunks = ArrayList<FloatArray>()
            var total = 0L
            MediaCodecAudioDecoder(context).decode(uri, onPcm = { pcm ->
                chunks += pcm
                total += pcm.size
            }, onProgress = onProgress)
            val pcm = FloatArray(total.toInt())
            var at = 0
            for (chunk in chunks) { chunk.copyInto(pcm, at); at += chunk.size }
            chunks.clear()
            val files = SpeakerDiarizationModelKit(context).verifiedModelFiles()
            OrtDiarizationBackend(files.segmentation.absolutePath, files.embedding.absolutePath).use { backend ->
                return SharedDiarization.run(pcm, backend).map { turn ->
                    SpeakerTurn(
                        startMs = (turn.start * 1_000).toLong(),
                        endMs = (turn.end * 1_000).toLong(),
                        speakerId = turn.speakerId,
                    )
                }
            }
        }
    }
}

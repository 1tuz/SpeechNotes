package com.example.speechnotes.speech.diarization

/**
 * Decoding of one pyannote segmentation-3.0 window. The model emits log-softmax over the seven
 * powerset classes (silence, three solo voices, three pairs) for [FRAME_SAMPLES]-strided frames;
 * class order is ∅, {0}, {1}, {2}, {0,1}, {0,2}, {1,2}, so class k maps to a voice bitmask.
 */
internal object SegmentationFrames {
    /** Classes in the order the exported model emits them; value = bit set of active local voices. */
    private val classMasks = intArrayOf(0, 1, 2, 4, 3, 5, 6)

    /** Most likely powerset class per frame as a voice bitmask. */
    fun decode(logits: Array<FloatArray>): ByteArray {
        require(logits.first().size == classMasks.size) { "Expected seven Pyannote powerset classes" }
        return ByteArray(logits.size) { frame ->
            val classes = logits[frame]
            var best = 0
            for (index in 1 until classes.size) if (classes[index] > classes[best]) best = index
            classMasks[best].toByte()
        }
    }

    /** Contiguous [firstFrame, lastFrameExclusive) runs of clean solo speech of one local voice. */
    fun soloSpans(masks: ByteArray, validFrames: Int, speaker: Int): List<Pair<Int, Int>> {
        require(speaker in 0..2)
        val soloMask = 1 shl speaker
        return spans(masks, validFrames) { it.toInt() == soloMask }
    }

    /** Contiguous runs where [speaker] talks at all (solo or overlapped). */
    fun activeSpans(masks: ByteArray, validFrames: Int, speaker: Int): List<Pair<Int, Int>> {
        require(speaker in 0..2)
        val bit = 1 shl speaker
        return spans(masks, validFrames) { it.toInt() and bit != 0 }
    }

    private inline fun spans(
        masks: ByteArray,
        validFrames: Int,
        isActive: (Byte) -> Boolean,
    ): List<Pair<Int, Int>> {
        if (validFrames <= 0) return emptyList()
        val result = ArrayList<Pair<Int, Int>>()
        var start = -1
        val limit = minOf(validFrames, masks.size)
        for (frame in 0 until limit) {
            if (isActive(masks[frame])) {
                if (start < 0) start = frame
            } else if (start >= 0) {
                result += start to frame
                start = -1
            }
        }
        if (start >= 0) result += start to limit
        return result
    }

    /**
     * Concatenated PCM of [spans] (frame [first, last) = samples [first, last)·[frameStride]),
     * keeping natural order. This mirrors the reference pipelines that feed a region stream to
     * the embedding extractor; the longest fragments come first so a hard cap loses the least.
     */
    fun spanSamples(pcm: FloatArray, spans: List<Pair<Int, Int>>, frameStride: Int, capSamples: Int): FloatArray {
        var total = 0
        for ((first, last) in spans) total += (last - first) * frameStride
        val budget = minOf(capSamples, total)
        if (budget <= 0) return FloatArray(0)
        val selected = FloatArray(budget)
        var next = 0
        // Longest spans first: one long clean utterance carries more voice identity than many scraps.
        for ((first, last) in spans.sortedByDescending { (it.second - it.first) * frameStride }) {
            val start = first * frameStride
            val end = minOf(pcm.size, last * frameStride)
            if (end <= start) continue
            val take = minOf(end - start, budget - next)
            if (take <= 0) break
            pcm.copyInto(selected, next, start, start + take)
            next += take
            if (next == budget) break
        }
        return selected
    }

    /** First-sample offset and length of [spans] on the window timeline (envelope of all spans). */
    fun spanEnvelopeMs(spans: List<Pair<Int, Int>>, frameStrideSamples: Int, sampleRate: Int): Pair<Long, Long>? {
        val first = spans.minOfOrNull { it.first } ?: return null
        val last = spans.maxOfOrNull { it.second } ?: return null
        val startMs = first.toLong() * frameStrideSamples * 1_000L / sampleRate
        val endMs = last.toLong() * frameStrideSamples * 1_000L / sampleRate
        if (endMs <= startMs) return null
        return startMs to endMs
    }

    /**
     * Live preview turns of one window: maximal runs of one local voice with a constant overlap
     * flag, ≥ [minTurnMs]. Labels stay local (0..2); the global mapping happens in the clusterer.
     */
    fun localTurns(masks: ByteArray, originMs: Long, validDurationMs: Long, frameStrideSamples: Int,
                   sampleRate: Int, minTurnMs: Long = 100L): List<SpeakerTurn> {
        if (masks.isEmpty()) return emptyList()
        val turns = ArrayList<SpeakerTurn>()
        for (speaker in 0..2) {
            val bit = 1 shl speaker
            var startFrame = -1
            var overlapped = false
            fun emit(endFrame: Int) {
                if (startFrame < 0) return
                val start = originMs + startFrame.toLong() * frameStrideSamples * 1_000L / sampleRate
                val end = originMs + endFrame.toLong() * frameStrideSamples * 1_000L / sampleRate
                if (start < originMs + validDurationMs && end - start >= minTurnMs) {
                    turns += SpeakerTurn(start, minOf(end, originMs + validDurationMs), speaker, overlapped)
                }
                startFrame = -1
            }
            val limit = masks.size
            for (frame in 0 until limit) {
                val mask = masks[frame].toInt() and 0x7
                val active = mask and bit != 0
                val overlap = mask.countOneBits() > 1
                if (active && (startFrame < 0 || overlapped != overlap)) {
                    emit(frame)
                    startFrame = frame
                    overlapped = overlap
                } else if (!active) emit(frame)
            }
            emit(limit)
        }
        return turns.sortedBy(SpeakerTurn::startMs)
    }
}

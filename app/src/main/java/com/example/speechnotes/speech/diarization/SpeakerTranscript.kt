package com.example.speechnotes.speech.diarization

/** Times are milliseconds on the same 16 kHz PCM timeline used by ASR. Offsets are UTF-16. */
data class TimedUtterance(val startOffset: Int, val endOffset: Int, val startMs: Long, val endMs: Long)

data class SpeakerTurn(val startMs: Long, val endMs: Long, val speakerId: Int, val overlap: Boolean = false)

/** Attribution of one block, separated by "analysis is still running" from "no confident match". */
enum class SpeakerLabelState {
    /** A speaker was matched with enough confidence to be named. */
    Determined,
    /** Diarization has not analyzed this span yet; only the timecode is shown for now. */
    Pending,
    /** The span was analyzed and no speaker matched confidently. */
    Undefined,
}

data class SpeakerBlock(
    val startOffset: Int,
    val endOffset: Int,
    val startMs: Long,
    val endMs: Long,
    val speakerId: Int?,
    /** A user assignment is never overwritten by another automatic pass. */
    val manual: Boolean = false,
)

/** Speaker labels live beside the Markdown source, never inside it. */
data class SpeakerTranscript(
    val text: String,
    val blocks: List<SpeakerBlock>,
    val names: Map<Int, String> = emptyMap(),
    val audioPath: String? = null,
    val utterances: List<TimedUtterance> = emptyList(),
    /**
     * How far speaker analysis has reached on the recording timeline, in ms. Live transcripts
     * carry the boundary of the last processed window (0 = nothing analyzed yet); null means the
     * pass is final and every block without a speaker really has no confident match.
     */
    val speakerCoverageMs: Long? = null,
) {
    /** Speaker attribution of [block], distinguishing pending analysis from a real miss. */
    fun labelState(block: SpeakerBlock): SpeakerLabelState = when {
        block.speakerId != null -> SpeakerLabelState.Determined
        speakerCoverageMs != null && block.endMs > speakerCoverageMs -> SpeakerLabelState.Pending
        else -> SpeakerLabelState.Undefined
    }

    fun assignSpeaker(index: Int, speakerId: Int): SpeakerTranscript {
        require(speakerId >= 0)
        require(index in blocks.indices)
        return copy(blocks = blocks.mapIndexed { i, block ->
            if (i == index) block.copy(speakerId = speakerId, manual = true) else block
        })
    }

    fun renameSpeaker(speakerId: Int, name: String): SpeakerTranscript {
        require(speakerId >= 0)
        val trimmed = name.trim()
        require(trimmed.isNotBlank())
        return copy(names = names + (speakerId to trimmed))
    }

    fun mergeSpeakers(sourceId: Int, targetId: Int): SpeakerTranscript {
        require(sourceId >= 0 && targetId >= 0 && sourceId != targetId)
        return copy(
            blocks = blocks.map { block ->
                if (block.speakerId == sourceId) block.copy(speakerId = targetId, manual = true) else block
            },
            names = names - sourceId,
        )
    }

    /** Split only on a real ASR word/segment boundary, so each new timestamp remains measured. */
    fun splitBlock(index: Int, requestedOffset: Int): SpeakerTranscript? {
        val block = blocks.getOrNull(index) ?: return null
        val candidates = utterances.filter {
            it.startOffset > block.startOffset && it.startOffset < block.endOffset &&
                it.startMs in (block.startMs + 1) until block.endMs
        }
        val right = candidates.minByOrNull { kotlin.math.abs(it.startOffset - requestedOffset) } ?: return null
        val previous = utterances.filter { it.endOffset <= right.startOffset && it.endMs <= right.startMs }
            .maxByOrNull(TimedUtterance::endOffset) ?: return null
        if (previous.endMs <= block.startMs || right.startMs >= block.endMs) return null
        val leftBlock = block.copy(endOffset = right.startOffset, endMs = previous.endMs, manual = true)
        val rightBlock = block.copy(startOffset = right.startOffset, startMs = right.startMs, manual = true)
        return copy(blocks = blocks.take(index) + leftBlock + rightBlock + blocks.drop(index + 1))
    }

    fun refine(turns: List<SpeakerTurn>): SpeakerTranscript = copy(blocks = blocks.map { block ->
        if (block.manual) block else block.copy(speakerId = speakerFor(block.startMs, block.endMs, turns))
    })

    /** Keeps timed labels anchored through a single contiguous editor change. Newly typed text is untimed. */
    fun rebaseText(updated: String): SpeakerTranscript {
        if (updated == text) return this
        val prefix = text.commonPrefixWith(updated).length
        val suffix = text.substring(prefix).commonSuffixWith(updated.substring(prefix)).length
        val oldEnd = text.length - suffix
        val newEnd = updated.length - suffix
        val delta = newEnd - oldEnd
        fun start(offset: Int) = when {
            offset < prefix -> offset
            offset >= oldEnd -> offset + delta
            else -> newEnd
        }
        fun end(offset: Int) = when {
            offset <= prefix -> offset
            offset > oldEnd -> offset + delta
            else -> prefix
        }
        val shiftedBlocks = blocks.mapNotNull { block ->
            val newStart = start(block.startOffset).coerceIn(0, updated.length)
            val newEnd = end(block.endOffset).coerceIn(0, updated.length)
            if (newEnd <= newStart) null else block.copy(startOffset = newStart, endOffset = newEnd)
        }
        val shiftedUtterances = utterances.mapNotNull { item ->
            val newStart = start(item.startOffset).coerceIn(0, updated.length)
            val newEnd = end(item.endOffset).coerceIn(0, updated.length)
            if (newEnd <= newStart) null else item.copy(startOffset = newStart, endOffset = newEnd)
        }
        return copy(text = updated, blocks = shiftedBlocks, utterances = shiftedUtterances)
    }

    companion object {
        fun align(text: String, utterances: List<TimedUtterance>, turns: List<SpeakerTurn>): List<SpeakerBlock> {
            val ordered = utterances.filter {
                it.startOffset >= 0 && it.endOffset <= text.length && it.endOffset > it.startOffset &&
                    it.startMs >= 0 && it.endMs > it.startMs
            }.sortedBy(TimedUtterance::startOffset)
            val blocks = ArrayList<SpeakerBlock>()
            for (utterance in ordered) {
                val speaker = speakerFor(utterance.startMs, utterance.endMs, turns)
                val previous = blocks.lastOrNull()
                if (previous != null && previous.speakerId == speaker && speaker != null &&
                    previous.endOffset <= utterance.startOffset &&
                    text.substring(previous.endOffset, utterance.startOffset).isBlank() &&
                    utterance.startMs - previous.endMs <= 1_500) {
                    blocks[blocks.lastIndex] = previous.copy(endOffset = utterance.endOffset, endMs = utterance.endMs)
                } else {
                    blocks += SpeakerBlock(utterance.startOffset, utterance.endOffset,
                        utterance.startMs, utterance.endMs, speaker)
                }
            }
            return blocks
        }

        private fun speakerFor(startMs: Long, endMs: Long, turns: List<SpeakerTurn>): Int? {
            val intervals = HashMap<Int, MutableList<Pair<Long, Long>>>()
            for (turn in turns) {
                if (turn.overlap || turn.endMs <= turn.startMs || turn.speakerId < 0) continue
                val start = maxOf(startMs, turn.startMs)
                val end = minOf(endMs, turn.endMs)
                if (end > start) intervals.getOrPut(turn.speakerId) { mutableListOf() }.add(start to end)
            }
            val bySpeaker = intervals.mapValues { (_, spans) ->
                var coveredUntil = startMs
                var covered = 0L
                for ((start, end) in spans.sortedBy { it.first }) {
                    covered += (end - maxOf(start, coveredUntil)).coerceAtLeast(0)
                    coveredUntil = maxOf(coveredUntil, end)
                }
                covered
            }
            val ranked = bySpeaker.entries.sortedByDescending { it.value }
            val best = ranked.firstOrNull() ?: return null
            // A tie or a mostly unobserved utterance is ambiguous; leave it unlabeled.
            if (best.value * 2 <= endMs - startMs || ranked.getOrNull(1)?.value == best.value) return null
            return best.key
        }
    }
}

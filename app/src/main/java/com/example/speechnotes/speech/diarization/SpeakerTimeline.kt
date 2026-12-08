package com.example.speechnotes.speech.diarization

/**
 * Assembles one global speaker timeline from overlapping segmentation windows. Every window
 * contributes its per-frame voice bitmask relabeled with final global speaker IDs; frames are
 * merged by per-speaker vote averages (reference: sherpa-onnx ComputeSpeakersPerFrame +
 * FinalizeLabels). The number of speakers per frame is rounded from the vote average, so
 * overlaps survive without a per-speaker threshold.
 */
internal object SpeakerTimeline {
    /** One decoded window ready for the global merge. */
    data class WindowFrames(
        val originMs: Long,
        /** Voice bitmask per frame; garbage frames beyond [validFrames] are ignored. */
        val masks: ByteArray,
        val validFrames: Int,
        /** Final global speaker id per local voice (0..2), or -1 when unattributed. */
        val speakerByVoice: IntArray,
    )

    fun build(
        windows: List<WindowFrames>,
        frameStrideSamples: Int,
        sampleRate: Int,
        gapMergeMs: Long = 500L,
        minTurnMs: Long = 200L,
    ): List<SpeakerTurn> {
        if (windows.isEmpty()) return emptyList()
        val frameMs = frameStrideSamples.toDouble() * 1_000.0 / sampleRate

        // Global frame grid anchored at frame 0 = recording start. Contributions are folded in
        // window order; frames are decided as soon as no later window can reach them anymore.
        data class Contribution(val counts: HashMap<Int, Int>, var weight: Int)

        val startFrames = LongArray(windows.size) { index -> Math.round(windows[index].originMs / frameMs) }
        var flushedThrough = startFrames.min()
        val contributions = HashMap<Long, Contribution>()
        // Per decided frame: active global speakers, primary vote first.
        val frames = ArrayList<IntArray>()
        val frameStarts = ArrayList<Long>()

        fun flush(upTo: Long) {
            var frame = flushedThrough
            while (frame < upTo) {
                val entry = contributions.remove(frame)
                val active: IntArray = if (entry == null || entry.weight <= 0 || entry.counts.isEmpty()) {
                    IntArray(0)
                } else {
                    // k = rounded average active-voice count across covering windows (0..3).
                    val total = entry.counts.values.sum()
                    val k = (total + entry.weight / 2) / entry.weight
                    if (k <= 0) IntArray(0) else {
                        // Deterministic tie-break: equal votes keep the lower speaker id first.
                        val ranked = entry.counts.entries.sortedWith(
                            compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key },
                        )
                        IntArray(minOf(k, ranked.size)) { i -> ranked[i].key }
                    }
                }
                frames += active
                frameStarts += Math.round(frame * frameMs)
                frame++
            }
            if (upTo > flushedThrough) flushedThrough = upTo
        }

        windows.forEachIndexed { index, window ->
            val base = startFrames[index]
            val limit = minOf(window.validFrames, window.masks.size)
            for (f in 0 until limit) {
                val bits = window.masks[f].toInt() and 0x7
                val global = base + f
                if (global < flushedThrough) continue  // already decided by earlier windows
                // Every covering window votes on this frame — silent windows raise the weight
                // without adding speaker counts, so one hallucinating window cannot overrule
                // the majority (reference: sherpa-onnx counts every chunk's label row).
                val entry = contributions.getOrPut(global) { Contribution(HashMap(), 0) }
                entry.weight += 1
                for (voice in 0..2) {
                    if (bits and (1 shl voice) == 0) continue
                    val speaker = window.speakerByVoice[voice]
                    if (speaker >= 0) entry.counts.merge(speaker, 1, Int::plus)
                }
            }
            // Frames before the next window's start can never gain contributions: decide them.
            if (index + 1 < windows.size) flush(startFrames[index + 1])
        }
        // The grid ends at the last frame any window actually decoded; beyond it: silence.
        var lastFrame = 0L
        windows.forEachIndexed { index, window ->
            lastFrame = maxOf(lastFrame, startFrames[index] + minOf(window.validFrames, window.masks.size))
        }
        flush(lastFrame)

        // Frame decisions -> per-speaker turns. gapMergeMs closes same-speaker pauses
        // (min_duration_off), minTurnMs drops segmentation flicker (min_duration_on).
        data class Run(val speaker: Int, var startMs: Long, var endMs: Long, var overlap: Boolean)

        val runs = ArrayList<Run>()
        val open = HashMap<Int, Run>()
        for (index in frames.indices) {
            val startMs = frameStarts[index]
            val endMs = Math.round((index + 1) * frameMs)
            val active = frames[index]
            if (active.isEmpty()) {
                // Extend no run; runs close when the silence exceeds gapMergeMs.
                open.values.removeAll { run ->
                    if (startMs - run.endMs >= gapMergeMs) {
                        runs += run
                        true
                    } else false
                }
                continue
            }
            val overlapping = active.size > 1
            for (speaker in active) {
                val run = open[speaker]
                if (run != null) {
                    run.endMs = endMs
                    run.overlap = run.overlap or overlapping
                } else {
                    open[speaker] = Run(speaker, startMs, endMs, overlapping)
                }
            }
            open.values.removeAll { run ->
                if (active.contains(run.speaker)) return@removeAll false
                if (startMs - run.endMs >= gapMergeMs) {
                    runs += run
                    true
                } else false
            }
        }
        open.values.forEach { runs += it }

        return runs.asSequence()
            .filter { it.endMs - it.startMs >= minTurnMs }
            .map { SpeakerTurn(it.startMs, it.endMs, it.speaker, it.overlap) }
            .sortedWith(compareBy(SpeakerTurn::startMs, SpeakerTurn::speakerId))
            .toList()
    }
}

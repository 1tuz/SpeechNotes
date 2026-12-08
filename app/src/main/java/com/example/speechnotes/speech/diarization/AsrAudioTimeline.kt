package com.example.speechnotes.speech.diarization

/** Maps tinyasr's clock back to captured PCM after pause-closing synthetic silence. */
class AsrAudioTimeline(private val sampleRate: Int) {
    private data class Gap(val start: Long, val end: Long)
    private val gaps = ArrayList<Gap>()
    private var pushedSamples = 0L

    init { require(sampleRate > 0) }

    fun reset() { gaps.clear(); pushedSamples = 0L }

    fun audioPushed(samples: Int) {
        require(samples >= 0)
        pushedSamples += samples
    }

    /** Call once before feeding synthetic pause PCM to ASR; do not call audioPushed for it. */
    fun syntheticPausePushed(samples: Int) {
        require(samples >= 0)
        if (samples > 0) {
            gaps += Gap(pushedSamples, pushedSamples + samples)
            pushedSamples += samples
        }
    }

    fun audioMillis(asrSeconds: Double): Long {
        require(asrSeconds.isFinite() && asrSeconds >= 0)
        val asrSample = (asrSeconds * sampleRate).toLong()
        var excluded = 0L
        for (gap in gaps) excluded += (asrSample - gap.start).coerceIn(0L, gap.end - gap.start)
        return (asrSample - excluded) * 1_000L / sampleRate
    }
}

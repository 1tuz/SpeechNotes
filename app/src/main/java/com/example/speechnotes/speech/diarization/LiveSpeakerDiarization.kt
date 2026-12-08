package com.example.speechnotes.speech.diarization

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * Slow speaker inference never blocks the microphone or ASR worker. Final refinement rereads WAV.
 * [startSample] places every turn on the capture timeline, so a session toggle can start or
 * restart inference in the middle of a recording without shifting the labels.
 */
class LiveSpeakerDiarization(
    context: Context,
    private val startSample: Long = 0L,
    private val onResult: (turns: List<SpeakerTurn>, coveredUntilMs: Long) -> Unit,
    private val onError: (Throwable) -> Unit = {},
) {
    private data class Chunk(val firstSample: Long, val pcm: FloatArray)
    private val appContext = context.applicationContext
    private val queue = ArrayBlockingQueue<Chunk>(MAX_QUEUED_CHUNKS)
    private val nextSample = AtomicLong(startSample)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var stopped = false
    private val worker = Thread({ run() }, "speaker-live-cpu").apply {
        priority = Thread.MIN_PRIORITY
        start()
    }

    /** Copies only one capture block; a full queue drops labels, never audio or ASR. */
    fun offer(samples: ShortArray, count: Int) {
        if (stopped || count <= 0) return
        val first = nextSample.getAndAdd(count.toLong())
        val pcm = FloatArray(count) { samples[it] / 32768f }
        queue.offer(Chunk(first, pcm))
    }

    fun stop() {
        stopped = true
        queue.clear()
        worker.interrupt()
    }

    private fun run() {
        runCatching {
            SpeakerDiarizationProcessor(appContext).use { processor ->
                while (!stopped) {
                    val chunk = try { queue.take() } catch (_: InterruptedException) { break }
                    processor.accept(chunk.pcm, chunk.firstSample) { turns, coveredUntilMs ->
                        if (!stopped) main.post { if (!stopped) onResult(turns, coveredUntilMs) }
                    }
                }
            }
        }.onFailure {
            Log.w("SpeakerDiarization", "Live speaker inference stopped", it)
            if (!stopped) main.post { if (!stopped) onError(it) }
        }
    }

    private companion object {
        // 20 ms capture blocks: at most 20 s of queued PCM, roughly 1.3 MB.
        const val MAX_QUEUED_CHUNKS = 1_000
    }
}

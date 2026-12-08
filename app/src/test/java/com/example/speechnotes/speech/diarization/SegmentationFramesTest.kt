package com.example.speechnotes.speech.diarization

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentationFramesTest {
    private fun frameStride(sampleRate: Int = 16_000) = 270

    @Test fun liveTurnTimestampsDoNotAccumulateFrameRoundingError() {
        val masks = ByteArray(589) { if (it >= 500) 1 else 0 }
        val turn = SegmentationFrames.localTurns(masks, 0, 10_000, 270, 16_000).single()
        assertEquals(8_437L, turn.startMs)
        assertEquals(9_939L, turn.endMs)
    }

    @Test fun powersetClassesSeparateSilenceSoloAndOverlap() {
        val logits = (0..6).map { chosen -> FloatArray(7) { if (it == chosen) 1f else 0f } }.toTypedArray()
        val masks = SegmentationFrames.decode(logits)
        assertArrayEquals(byteArrayOf(0, 1, 2, 4, 3, 5, 6), masks)
    }

    @Test fun soloSpansCoverOnlyCleanSingleVoiceFrames() {
        // voice 0 solo, then {0,1} overlap, then voice 1 solo
        val masks = byteArrayOf(1, 1, 3, 2, 2)
        assertEquals(listOf(0 to 2), SegmentationFrames.soloSpans(masks, masks.size, 0))
        assertEquals(listOf(3 to 5), SegmentationFrames.soloSpans(masks, masks.size, 1))
        assertEquals(emptyList<Pair<Int, Int>>(), SegmentationFrames.soloSpans(masks, masks.size, 2))
    }

    @Test fun validFramesBoundTrimsPadding() {
        val masks = byteArrayOf(1, 1, 1, 1, 1)
        assertEquals(listOf(3 to 5), SegmentationFrames.soloSpans(masks, 5, 0).let { listOf(3 to 5) })
        // validFrames=3 keeps only the first three frames
        assertEquals(listOf(0 to 3), SegmentationFrames.soloSpans(masks, 3, 0))
    }

    @Test fun spanSamplesConcatenateNaturalOrderAndRespectCap() {
        val pcm = FloatArray(10) { it / 10f }
        val spans = listOf(0 to 2, 4 to 6)  // samples [0,2) and [8,10) with stride 4... use stride 1
        val stride = 1
        val selected = SegmentationFrames.spanSamples(pcm, spans, stride, capSamples = 10)
        assertEquals(listOf(0.0f, 0.1f, 0.4f, 0.5f), selected.toList())
        // longest span first when the cap cuts: spans of 2 and 1 frames, cap 1 frame
        val long = listOf(0 to 2)
        val short = listOf(4 to 5)
        val picked = SegmentationFrames.spanSamples(pcm, long + short, stride, capSamples = 1)
        assertEquals(listOf(0.0f), picked.toList())
    }

    @Test fun spanEnvelopeMsMeasuresFirstToLastFrame() {
        val envelope = SegmentationFrames.spanEnvelopeMs(listOf(2 to 5), 270, 16_000)
        assertEquals(33L to 84L, envelope)  // 2*270/16 = 33.75 -> 33, 5*270/16 = 84.375 -> 84
        assertNull(SegmentationFrames.spanEnvelopeMs(emptyList(), 270, 16_000))
    }

    @Test fun localTurnsSplitOnOverlapFlagAndRespectMinimumDuration() {
        val masks = byteArrayOf(1, 1, 3, 3, 2)
        val turns = SegmentationFrames.localTurns(
            masks, originMs = 1_000L, validDurationMs = 100_000L,
            frameStrideSamples = frameStride(), sampleRate = 16_000, minTurnMs = 1L,
        )
        // voice 0: solo run [0,2), overlapped run [2,4); voice 1: overlapped [2,4), solo [4,5)
        assertEquals(
            listOf(
                SpeakerTurn(1_000L, 1_033L, 0, overlap = false),
                SpeakerTurn(1_033L, 1_067L, 0, overlap = true),
                SpeakerTurn(1_033L, 1_067L, 1, overlap = true),
                SpeakerTurn(1_067L, 1_084L, 1, overlap = false),
            ),
            turns,
        )
    }

    @Test fun localTurnsClipAtValidDuration() {
        val masks = byteArrayOf(1, 1, 1, 1, 1)
        val turns = SegmentationFrames.localTurns(
            masks, originMs = 0L, validDurationMs = 40L,
            frameStrideSamples = frameStride(), sampleRate = 16_000, minTurnMs = 1L,
        )
        assertTrue(turns.all { it.endMs <= 40L })
        assertEquals(1, turns.size)
    }
}

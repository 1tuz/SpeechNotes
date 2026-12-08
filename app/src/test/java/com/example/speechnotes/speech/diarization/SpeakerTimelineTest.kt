package com.example.speechnotes.speech.diarization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerTimelineTest {
    private fun window(
        originMs: Long,
        masks: ByteArray,
        validFrames: Int = masks.size,
        speakers: IntArray = intArrayOf(0, 1, 2),
    ) = SpeakerTimeline.WindowFrames(originMs, masks, validFrames, speakers)

    @Test fun singleWindowProducesPlainTurns() {
        // voice 0 speaks frames 0..30 (≈0.5 s), silence after
        val masks = ByteArray(30) { 1 }
        val turns = SpeakerTimeline.build(listOf(window(0, masks)), 270, 16_000)
        assertEquals(1, turns.size)
        assertEquals(0, turns[0].speakerId)
        assertEquals(0L, turns[0].startMs)
        assertTrue(!turns[0].overlap)
    }

    @Test fun overlappingWindowsVoteOnTheSharedGrid() {
        // Window A and window B cover the same audio; both agree voice 0 is person 7 there.
        val masks = ByteArray(589)
        for (i in 0 until 300) masks[i] = 1
        val a = window(0, masks, speakers = intArrayOf(7, -1, -1))
        val b = window(500, masks, speakers = intArrayOf(7, -1, -1))  // origin 500*16.875 ≈ 8.4 s
        val turns = SpeakerTimeline.build(listOf(a, b), 270, 16_000)
        assertEquals(1, turns.size)
        assertEquals(7, turns[0].speakerId)
        // Coverage spans from the first frame of A to the last valid frame of B.
        assertEquals(0L, turns[0].startMs)
    }

    @Test fun conflictingWindowsResolveByMajorityVote() {
        // Two windows disagree about the same frames: voice 0 = person 3 in one,
        // voice 1 = person 3 and voice 2 = person 4 in the other; each wins its own frames
        // and the primary speaker follows the stronger vote.
        val a = window(0, ByteArray(300) { 1 }, speakers = intArrayOf(3, -1, -1))
        val masksB = ByteArray(300) { 2 }
        val b = window(500, masksB, speakers = intArrayOf(-1, 4, -1))
        val turns = SpeakerTimeline.build(listOf(a, b), 270, 16_000)
        // 100 ms per 6 frames; gap merge 500 ms joins nothing across the >0.5 s silent seam.
        assertTrue(turns.isNotEmpty())
        assertTrue(turns.all { it.speakerId == 3 || it.speakerId == 4 })
    }

    @Test fun pairClassesKeepBothSpeakersAsOverlappingTurns() {
        // frames 0..20 voice 0 solo; 20..40 pair {0,1}; 40..60 voice 1 solo — one window.
        val masks = ByteArray(60) { if (it < 20) 1 else if (it < 40) 3 else 2 }
        val turns = SpeakerTimeline.build(listOf(window(0, masks)), 270, 16_000, gapMergeMs = 500, minTurnMs = 100)
        val bySpeaker = turns.associateBy { it.speakerId }
        assertEquals(setOf(0, 1), bySpeaker.keys)
        assertTrue(bySpeaker.getValue(0).overlap)
        assertTrue(bySpeaker.getValue(1).overlap)
        assertEquals(0L, bySpeaker.getValue(0).startMs)
        assertTrue(bySpeaker.getValue(1).endMs >= 40 * 16)
    }

    @Test fun sameSpeakerPausesWithinGapMergeStayOneTurn() {
        // voice 0 active frames 0..10, silent 10..30 (<500 ms), active 30..40
        val masks = ByteArray(40) { if (it < 10 || it >= 30) 1 else 0 }
        val turns = SpeakerTimeline.build(listOf(window(0, masks)), 270, 16_000, gapMergeMs = 500, minTurnMs = 100)
        assertEquals(1, turns.size)
        assertEquals(0L, turns[0].startMs)
        assertTrue(turns[0].endMs >= 40 * 16)
    }

    @Test fun shortFlickerTurnsAreDropped() {
        // A single 3-frame blip (<100 ms) must not survive min_turn_ms=200.
        val masks = ByteArray(100) { if (it in 40..43) 1 else 0 }
        val turns = SpeakerTimeline.build(listOf(window(0, masks)), 270, 16_000, minTurnMs = 200)
        assertTrue(turns.isEmpty())
    }

    @Test fun unattributedVoicesDoNotEmitTurns() {
        val masks = ByteArray(30) { 1 }
        val turns = SpeakerTimeline.build(listOf(window(0, masks, speakers = intArrayOf(-1, -1, -1))), 270, 16_000)
        assertTrue(turns.isEmpty())
    }

    @Test fun partialWindowPaddingIsIgnored() {
        val masks = ByteArray(100) { 1 }  // full decode includes padding frames
        val turns = SpeakerTimeline.build(listOf(window(0, masks, validFrames = 30)), 270, 16_000)
        assertEquals(1, turns.size)
        assertEquals(506L, turns[0].endMs)  // round(30 · 16.875 ms)
    }
}

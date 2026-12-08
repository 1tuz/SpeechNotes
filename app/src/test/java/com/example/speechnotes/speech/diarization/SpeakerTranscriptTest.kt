package com.example.speechnotes.speech.diarization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeakerTranscriptTest {
    @Test fun repeatedOverlappingWindowsDoNotInventMajorityCoverage() {
        val blocks = SpeakerTranscript.align(
            "hello", listOf(TimedUtterance(0, 5, 0, 1000)),
            listOf(SpeakerTurn(0, 300, 1), SpeakerTurn(0, 300, 1)),
        )
        assertNull(blocks.single().speakerId)
    }

    @Test fun assignsUtteranceByActualTimeOverlap() {
        val utterances = listOf(
            TimedUtterance(0, 5, 0, 900),
            TimedUtterance(6, 11, 900, 1900),
            TimedUtterance(12, 17, 2000, 2600),
        )
        val turns = listOf(SpeakerTurn(0, 1900, 1), SpeakerTurn(1900, 2700, 2))

        val blocks = SpeakerTranscript.align("hello world again", utterances, turns)

        assertEquals(listOf(1, 2), blocks.map { it.speakerId })
        assertEquals(listOf(0 to 11, 12 to 17), blocks.map { it.startOffset to it.endOffset })
    }

    @Test fun refusesToInventSpeakerWhenNoTimedTurnOverlaps() {
        val blocks = SpeakerTranscript.align(
            "hello", listOf(TimedUtterance(0, 5, 0, 800)),
            listOf(SpeakerTurn(1500, 2300, 1)),
        )
        assertNull(blocks.single().speakerId)
    }

    @Test fun manualAssignmentSurvivesAutomaticRefinement() {
        val original = SpeakerTranscript(
            "hello world", listOf(SpeakerBlock(0, 5, 0, 900, 1), SpeakerBlock(6, 11, 900, 1800, 2)),
        )
        val corrected = original.assignSpeaker(1, 3)
        val refined = corrected.refine(listOf(SpeakerTurn(0, 1800, 1)))
        assertEquals(listOf(1, 3), refined.blocks.map { it.speakerId })
        assertEquals(true, refined.blocks[1].manual)
    }

    @Test fun singleTextEditKeepsLaterBlockAnchored() {
        val original = SpeakerTranscript(
            "hello world", listOf(SpeakerBlock(0, 5, 0, 900, 1), SpeakerBlock(6, 11, 900, 1800, 2)),
        )
        val edited = original.rebaseText("hello brave world")
        assertEquals(listOf(0 to 5, 12 to 17), edited.blocks.map { it.startOffset to it.endOffset })
        assertEquals("hello brave world", edited.text)
    }

    @Test fun splitUsesARealAsrBoundary() {
        val source = SpeakerTranscript(
            "hello world", listOf(SpeakerBlock(0, 11, 0, 1900, 1)),
            utterances = listOf(TimedUtterance(0, 5, 0, 900), TimedUtterance(6, 11, 1000, 1900)),
        )
        val split = source.splitBlock(0, 6)!!
        assertEquals(listOf(0 to 6, 6 to 11), split.blocks.map { it.startOffset to it.endOffset })
        assertEquals(listOf(900L, 1000L), listOf(split.blocks[0].endMs, split.blocks[1].startMs))
        assertEquals(true, split.blocks.all(SpeakerBlock::manual))
    }

    @Test fun splitRefusesToFabricateTimeInsideOneUntimedPhrase() {
        val source = SpeakerTranscript("hello world", listOf(SpeakerBlock(0, 11, 0, 1900, 1)))
        assertNull(source.splitBlock(0, 6))
    }

    @Test fun analyzedSpanWithoutConfidentSpeakerIsUndefined() {
        val source = SpeakerTranscript(
            "hello", listOf(SpeakerBlock(0, 5, 0, 900, null)),
            speakerCoverageMs = 1_000,
        )
        assertEquals(SpeakerLabelState.Undefined, source.labelState(source.blocks.single()))
    }

    @Test fun spanBeyondAnalysisCoverageIsPendingNotUndefined() {
        val source = SpeakerTranscript(
            "hello world",
            listOf(SpeakerBlock(0, 5, 0, 900, null), SpeakerBlock(6, 11, 1_000, 2_500, null)),
            speakerCoverageMs = 1_000,
        )
        assertEquals(SpeakerLabelState.Undefined, source.labelState(source.blocks[0]))
        assertEquals(SpeakerLabelState.Pending, source.labelState(source.blocks[1]))
    }

    @Test fun everythingIsPendingWhileNothingWasAnalyzed() {
        val source = SpeakerTranscript(
            "hello", listOf(SpeakerBlock(0, 5, 0, 900, null)),
            speakerCoverageMs = 0L,
        )
        assertEquals(SpeakerLabelState.Pending, source.labelState(source.blocks.single()))
    }

    @Test fun finalTranscriptTreatsUnlabeledBlocksAsUndefined() {
        val source = SpeakerTranscript("hello", listOf(SpeakerBlock(0, 5, 0, 900, null)))
        assertEquals(SpeakerLabelState.Undefined, source.labelState(source.blocks.single()))
    }

    @Test fun determinedBlockStaysDeterminedRegardlessOfCoverage() {
        val source = SpeakerTranscript(
            "hello", listOf(SpeakerBlock(0, 5, 0, 900, 2)),
            speakerCoverageMs = 0L,
        )
        assertEquals(SpeakerLabelState.Determined, source.labelState(source.blocks.single()))
    }

    @Test fun turnsWithoutASpeakerNeverBlockCoverageRanking() {
        val blocks = SpeakerTranscript.align(
            "hello",
            listOf(TimedUtterance(0, 5, 0, 800)),
            // speakerId -1 marks speech the clusterer could not attribute yet.
            listOf(SpeakerTurn(0, 900, -1), SpeakerTurn(0, 900, 1)),
        )
        assertEquals(1, blocks.single().speakerId)
    }
}

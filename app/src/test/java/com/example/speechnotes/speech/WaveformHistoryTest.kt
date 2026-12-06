package com.example.speechnotes.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WaveformHistoryTest {

    /** One push per slot boundary: with the default 150 ms window, slot k starts at 150*k. */
    private fun filled(vararg rmsPerSlot: Float): WaveformHistory {
        val history = WaveformHistory()
        for (k in rmsPerSlot.indices) history.push(rmsPerSlot[k], 150L * k)
        return history
    }

    private fun assertIndexOutOfBounds(block: () -> Unit) {
        try {
            block()
        } catch (expected: IndexOutOfBoundsException) {
            return
        }
        fail("expected IndexOutOfBoundsException")
    }

    @Test
    fun pushesInsideTheSlotWindowStayInOneOpenSlot() {
        val history = WaveformHistory()
        history.push(0.05f, 0L)
        history.push(0.25f, 100L) // same 150 ms window: the slot keeps the loudest rms
        history.push(0.10f, 149L)
        assertEquals(1, history.count)
        assertEquals(0, history.openSlotIndex)
        assertEquals(0L, history.timeAt(0))
        assertEquals(0L, history.openStartMillis)
        // Live level of the open slot reflects the max rms so far (0.25 → gated 0.244, peak 0.03).
        assertEquals(0.9587f, history.levelAt(0), 0.001f)
    }

    @Test
    fun pushAtTheSlotBoundaryOpensTheNextSlot() {
        val history = WaveformHistory()
        history.push(0.2f, 0L)
        history.push(0.2f, 149L)
        assertEquals(1, history.count)
        history.push(0.2f, 150L)
        assertEquals(2, history.count)
        assertEquals(listOf(0L, 150L), (0 until history.count).map(history::timeAt))
        assertEquals(150L, history.openStartMillis)
        assertTrue(history.levelAt(0) > 0f) // frozen slot
        assertTrue(history.levelAt(1) > 0f) // live open slot
    }

    @Test
    fun longGapCreatesExactlyOneNewSlot() {
        val history = WaveformHistory()
        history.push(0.2f, 0L)
        history.push(0.2f, 150L)
        history.push(0.2f, 10_150L) // 10 s of nothing in between must not fabricate slots
        assertEquals(3, history.count)
        assertEquals(listOf(0L, 150L, 10_150L), (0 until history.count).map(history::timeAt))
    }

    @Test
    fun ringKeepsOnlyTheNewestCapacitySlots() {
        val history = WaveformHistory(capacity = 8)
        for (k in 0 until 20) history.push(0.2f, 150L * k)
        assertEquals(8, history.count)
        assertEquals(1_800L, history.timeAt(0)) // 13th slot (k=12) survived as the oldest
        assertEquals(2_850L, history.timeAt(history.count - 1))
    }

    @Test
    fun silenceSettlesAtZeroAndPeakNeverDropsBelowMinimum() {
        val history = filled(0.3f, *FloatArray(30) { 0f })
        assertEquals(0f, history.levelAt(history.count - 1), 0f)
        assertEquals(0f, history.levelAt(history.count - 2), 0f) // last frozen slot too
        // recentPeak decayed to its minimumPeak floor (0.03), so a quiet 0.04 rms stays bounded at
        // ≈0.76 instead of being amplified toward full scale.
        history.push(0.04f, 150L * 31)
        val quiet = history.levelAt(history.count - 1)
        assertEquals(0.764f, quiet, 0.01f)
        assertTrue(quiet < 0.85f)
    }

    @Test
    fun sustainedLoudAudioDrivesTheLevelNear074() {
        val history = filled(0.3f, 0.3f, 0.3f, 0.3f, 0.3f, 0.3f, 0.3f)
        // The peak updates before the level is computed, so even the first slot normalises against
        // the adapted peak: 0.294 / (0.294 + 0.35*0.294) ≈ 0.74, for frozen and live slots alike.
        for (index in 0 until history.count) {
            assertEquals(0.7406f, history.levelAt(index), 0.005f)
        }
    }

    @Test
    fun quietSoundAfterLoudAudioStaysBelowTheLoudLevel() {
        val history = filled(0.3f, 0.3f, 0.3f, 0.3f, 0.3f)
        val loud = history.levelAt(history.count - 1)
        history.push(0.03f, 150L * 5) // gated to 0.024 against a 0.294 recent peak
        val quiet = history.levelAt(history.count - 1)
        assertTrue(quiet < loud)
        assertEquals(0.189f, quiet, 0.01f)
    }

    @Test
    fun nanAndInfinityRmsCountAsSilence() {
        val history = WaveformHistory()
        history.push(Float.NaN, 0L)
        history.push(Float.POSITIVE_INFINITY, 20L)
        history.push(Float.NEGATIVE_INFINITY, 140L)
        assertEquals(0f, history.levelAt(0), 0f)
        history.push(0.2f, 150L) // closes the NaN slot and opens a real one
        assertEquals(0f, history.levelAt(0), 0f)
        assertTrue(history.levelAt(1) > 0f)
        for (index in 0 until history.count) {
            assertTrue(history.levelAt(index).isFinite())
        }
    }

    @Test
    fun displayLevelsMoveWithTheirSlotsWhenTheRingWraps() {
        val history = WaveformHistory(capacity = 8)
        for (k in 0 until 8) history.push(0.2f, 150L * k)
        history.setDisplayLevelAt(2, 0.5f) // slot k=2
        history.setDisplayLevelAt(7, 0.8f) // slot k=7
        history.push(0.2f, 1_200L) // drops slot 0
        history.push(0.2f, 1_350L) // drops slot 1; slots 2..9 remain, oldest first
        assertEquals(8, history.count)
        assertEquals(300L, history.timeAt(0))
        assertEquals(0.5f, history.displayLevelAt(0), 0f)
        assertEquals(0.8f, history.displayLevelAt(5), 0f) // old slot k=7
        assertEquals(1_350L, history.timeAt(7))
    }

    @Test
    fun newSlotInheritsItsNeighbourDisplaySoBarsNeverPop() {
        val history = WaveformHistory()
        history.push(0.2f, 0L)
        history.setDisplayLevelAt(0, 0.6f)
        history.push(0.2f, 150L)
        assertEquals(0.6f, history.displayLevelAt(1), 0f)
    }

    @Test
    fun badIndicesThrow() {
        val history = WaveformHistory()
        assertIndexOutOfBounds { history.levelAt(0) }
        assertIndexOutOfBounds { history.timeAt(0) }
        assertIndexOutOfBounds { history.displayLevelAt(0) }
        assertIndexOutOfBounds { history.setDisplayLevelAt(0, 0.5f) }
        history.push(0.2f, 0L)
        assertIndexOutOfBounds { history.levelAt(-1) }
        assertIndexOutOfBounds { history.timeAt(1) }
        assertIndexOutOfBounds { history.levelAt(1) }
        assertIndexOutOfBounds { history.displayLevelAt(1) }
        assertIndexOutOfBounds { history.setDisplayLevelAt(1, 0.5f) }
    }

    @Test
    fun resetClearsEverythingAndStartsFresh() {
        val history = WaveformHistory()
        history.push(0.2f, 0L)
        history.push(0.2f, 150L)
        history.setDisplayLevelAt(1, 0.9f)
        history.reset()
        assertEquals(0, history.count)
        assertEquals(-1, history.openSlotIndex)
        assertEquals(0L, history.openStartMillis)
        assertIndexOutOfBounds { history.levelAt(0) }
        // A fresh history behaves as if it had never seen audio.
        history.push(0f, 40L)
        assertEquals(1, history.count)
        assertEquals(40L, history.timeAt(0))
        assertEquals(40L, history.openStartMillis)
        assertEquals(0f, history.levelAt(0), 0f)
    }

    /**
     * Regression: the dictation wave must fall to the floor in silence and rise above it for
     * audio. A loud fragment followed by constant quiet hum gates the hum to zero, and audio
     * above that hum stands out — the wave "lays down" when the sound stops.
     */
    @Test
    fun audioLevelAboveFloorLaysDownInSilenceAndRisesForAudio() {
        val history = WaveformHistory()
        var t = 0L
        // 2 s of loud speech over a quiet baseline hum.
        while (t < 2_000L) {
            history.push(if (t % 500L < 250L) 0.6f else 0.43f, t)
            t += 25L
        }
        val loud = history.audioLevelAboveFloor(history.count - 3, t) // the latest loud slot
        assertTrue("loud audio must stand out above the floor, got $loud", loud > 0.5f)
        // 5.5 s of the same quiet hum after the sound stops.
        while (t < 7_500L) {
            history.push(0.43f, t)
            t += 25L
        }
        val silence = history.audioLevelAboveFloor(history.count - 1, t)
        assertEquals("the wave must lay down when the sound stops", 0f, silence, 0f)
    }
}

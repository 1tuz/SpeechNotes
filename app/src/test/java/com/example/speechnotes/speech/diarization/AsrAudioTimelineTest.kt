package com.example.speechnotes.speech.diarization

import org.junit.Assert.assertEquals
import org.junit.Test

class AsrAudioTimelineTest {
    @Test fun subtractsOnlyInjectedPauseSamplesFromAsrTimes() {
        val timeline = AsrAudioTimeline(16_000)
        timeline.audioPushed(32_000)
        timeline.syntheticPausePushed(11_200)
        timeline.audioPushed(16_000)
        assertEquals(1_000L, timeline.audioMillis(1.0))
        assertEquals(2_000L, timeline.audioMillis(2.4))
        assertEquals(2_500L, timeline.audioMillis(3.2))
    }
}

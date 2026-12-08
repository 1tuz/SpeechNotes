package com.example.speechnotes.speech.diarization

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeakerDiarizationModelKitTest {
    @Test
    fun progressUsesTotalPackageBytesAndReservesHundredForVerifiedInstall() {
        assertEquals(0, packageDownloadProgress(0L, 100L))
        assertEquals(50, packageDownloadProgress(50L, 100L))
        assertEquals(99, packageDownloadProgress(100L, 100L))
    }

    @Test
    fun progressClampsInvalidByteCounts() {
        assertEquals(0, packageDownloadProgress(-10L, 100L))
        assertEquals(99, packageDownloadProgress(110L, 100L))
        assertEquals(0, packageDownloadProgress(10L, 0L))
    }
}

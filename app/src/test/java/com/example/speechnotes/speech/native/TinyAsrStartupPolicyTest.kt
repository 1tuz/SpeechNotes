package com.example.speechnotes.speech.native

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyAsrStartupPolicyTest {
    @Test
    fun normalStopFlushesEvenAShortInitialAudioBuffer() {
        assertTrue(TinyAsrStartupPolicy.shouldFlushOnStop(bufferedSamples = 320, engineReleased = false))
    }

    @Test
    fun releaseDoesNotStartANewSessionForBufferedAudio() {
        assertFalse(TinyAsrStartupPolicy.shouldFlushOnStop(bufferedSamples = 320, engineReleased = true))
    }

    @Test
    fun emptyBufferDoesNotCreateAnAsrSession() {
        assertFalse(TinyAsrStartupPolicy.shouldFlushOnStop(bufferedSamples = 0, engineReleased = false))
    }
}

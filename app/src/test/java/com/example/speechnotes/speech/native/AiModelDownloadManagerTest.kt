package com.example.speechnotes.speech.native

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiModelDownloadManagerTest {
    @Test
    fun validExistingModelRequiresExpectedSizeAndDigest() {
        assertTrue(isValidModelCandidate(164L, "abc123", 164L, "abc123"))
        assertTrue(isValidModelCandidate(164L, "ABC123", 164L, "abc123"))
    }

    @Test
    fun existingModelWithWrongSizeCannotBeRecovered() {
        assertFalse(isValidModelCandidate(163L, "abc123", 164L, "abc123"))
    }

    @Test
    fun existingModelWithWrongDigestCannotBeRecovered() {
        assertFalse(isValidModelCandidate(164L, "tampered", 164L, "abc123"))
    }
}

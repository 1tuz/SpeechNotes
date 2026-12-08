package com.example.speechnotes.speech.diarization

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeakerTranscriptStoreTest {
    @Test fun savesLabelsAndManualCorrectionsWithoutChangingNoteText() {
        val directory = Files.createTempDirectory("speaker-transcript-test").toFile()
        try {
            val store = SpeakerTranscriptStore(directory)
            val transcript = SpeakerTranscript(
                "hello world", listOf(SpeakerBlock(0, 5, 0, 500, 1, true)),
                mapOf(1 to "Alice"), "content://audio/1",
            )
            store.save(42, transcript)
            assertEquals(transcript, store.load(42))
            store.delete(42)
            assertNull(store.load(42))
        } finally { directory.deleteRecursively() }
    }
}

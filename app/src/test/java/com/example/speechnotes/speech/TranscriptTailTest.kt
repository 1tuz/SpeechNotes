package com.example.speechnotes.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dictation notification excerpt: grows with partials, keeps the newest words. */
class TranscriptTailTest {

    @Test
    fun `short transcript stays whole`() {
        assertEquals("первая фраза", transcriptTailFor("первая фраза", "", 400))
        assertEquals("первая фраза вторая", transcriptTailFor("первая фраза", "вторая", 400))
    }

    @Test
    fun `long transcript keeps the newest words with an ellipsis`() {
        val committed = (1..200).joinToString(" ") { "слово$it" }
        val tail = transcriptTailFor(committed, "", 400)
        assertTrue(tail.startsWith("…"))
        assertTrue(tail.contains("слово200"))
        assertTrue(tail.length <= 401)
    }

    @Test
    fun `partial words make the tail grow during continuous speech`() {
        val committed = "первый сегмент"
        val before = transcriptTailFor(committed, "", 400)
        val after = transcriptTailFor(committed, "диктую новую длинную фразу без паузы", 400)
        assertTrue(after.contains("без паузы"))
        assertTrue(after.length > before.length)
    }
}

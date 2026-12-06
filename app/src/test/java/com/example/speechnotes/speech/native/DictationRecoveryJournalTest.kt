package com.example.speechnotes.speech.native

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DictationRecoveryJournalTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun journal(): DictationRecoveryJournal =
        DictationRecoveryJournal(File(temporaryFolder.root, "recovery.bin"))

    @Test
    fun commitsAreDurableOrderedAndIdempotentAcrossInstances() {
        val journal = journal()
        val (started, runId) = journal.beginRun()
        journal.appendCommit(started.noteId, runId, "$runId:1", "первая", 0.1, 0.4, 10)
        journal.appendCommit(started.noteId, runId, "$runId:2", "вторая", 0.5, 0.9, 20)
        journal.appendCommit(started.noteId, runId, "$runId:2", "повтор", null, null, 30)

        val restored = DictationRecoveryJournal(File(temporaryFolder.root, "recovery.bin")).read()
        assertNotNull(restored)
        assertEquals(started.noteId, restored!!.noteId)
        assertEquals("первая вторая", restored.transcript)
        assertEquals(listOf(0L, 1L), restored.segments.map(DictationSegment::order))
        assertEquals(0.1, restored.segments.first().startSeconds!!, 0.0)
        assertEquals(20L, restored.segments.last().capturedAtEpochMillis)
    }

    @Test
    fun replaceRewritesOnlyCurrentRunAndKeepsRecoveredRuns() {
        val journal = journal()
        val (first, firstRun) = journal.beginRun()
        journal.appendCommit(first.noteId, firstRun, "$firstRun:1", "сохранённое", null, null, 1)
        val (_, secondRun) = journal.beginRun()
        journal.appendCommit(first.noteId, secondRun, "$secondRun:1", "до замены", null, null, 2)

        val replaced = journal.replaceRun(first.noteId, secondRun, "$secondRun:replace", "полная замена", 1.0, 2.0, 3)
        val repeated = journal.replaceRun(first.noteId, secondRun, "$secondRun:replace", "полная замена", 1.0, 2.0, 3)

        assertEquals("сохранённое полная замена", replaced.transcript)
        assertEquals(replaced, repeated)
        assertEquals(setOf(firstRun, secondRun), repeated.segments.map(DictationSegment::runId).toSet())
    }

    @Test
    fun acknowledgeAndDiscardRequireMatchingNoteId() {
        val journal = journal()
        val (started, _) = journal.beginRun()

        assertThrows(IllegalArgumentException::class.java) { journal.acknowledgeSaved(started.noteId + 1) }
        assertNotNull(journal.read())
        assertTrue(journal.acknowledgeSaved(started.noteId))
        assertFalse(journal.discard(started.noteId))
        assertEquals(null, journal.read())
    }

    @Test
    fun corruptJournalIsNotModifiedByReadOrBeginRun() {
        val file = File(temporaryFolder.root, "recovery.bin")
        val rawBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        file.writeBytes(rawBytes)
        val journal = DictationRecoveryJournal(file)

        assertThrows(DictationJournalCorruptedException::class.java) { journal.read() }
        assertThrows(DictationJournalCorruptedException::class.java) { journal.beginRun() }
        assertTrue(file.exists())
        assertTrue(rawBytes.contentEquals(file.readBytes()))
    }

    @Test
    fun oversizedJournalIsRejectedWithoutLoadingOrReplacingIt() {
        val file = File(temporaryFolder.root, "recovery.bin")
        Files.newOutputStream(file.toPath()).use { it.write(ByteArray(1024)) }
        val before = file.readBytes()

        assertThrows(DictationJournalCorruptedException::class.java) {
            DictationRecoveryJournal(file).beginRun()
        }
        assertTrue(before.contentEquals(file.readBytes()))
    }
}

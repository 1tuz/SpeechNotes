package com.example.speechnotes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteRepositoryWriteGuardTest {
    @Test
    fun writableStoreHasNoBlockMessage() {
        assertNull(repositoryWriteBlockMessage("Сохранение заблокировано, чтобы не потерять данные.", notesError = null, draftError = null))
    }

    @Test
    fun malformedNotesBlockWritesWithoutSuppressingTheRecoveryMessage() {
        val message = repositoryWriteBlockMessage(
            "Сохранение заблокировано, чтобы не потерять данные.",
            notesError = "Не удалось прочитать список заметок. Исходные данные сохранены.",
            draftError = null,
        )

        assertTrue(message.orEmpty().contains("Сохранение заблокировано"))
        assertTrue(message.orEmpty().contains("список заметок"))
        assertTrue(message.orEmpty().contains("Исходные данные сохранены"))
    }

    @Test
    fun malformedDraftAlsoBlocksWritesAndBothErrorsAreReported() {
        val message = repositoryWriteBlockMessage(
            "Сохранение заблокировано, чтобы не потерять данные.",
            notesError = "Ошибка items",
            draftError = "Ошибка draft",
        )

        assertEquals("Сохранение заблокировано, чтобы не потерять данные.\nОшибка items\nОшибка draft", message)
    }
}

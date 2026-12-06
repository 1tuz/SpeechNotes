package com.example.speechnotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextDiffTest {
    @Test
    fun identicalTextsYieldSingleUnchangedSpan() {
        val text = "Заметка с несколькими строками.\nВторая строка остаётся прежней."

        assertEquals(listOf(DiffSpan(DiffKind.UNCHANGED, text)), TextDiff.spans(text, text))
    }

    @Test
    fun identicalEmptyTextsYieldNoSpans() {
        assertEquals(emptyList<DiffSpan>(), TextDiff.spans("", ""))
    }

    @Test
    fun emptyOriginalBecomesSingleInsertion() {
        assertEquals(listOf(DiffSpan(DiffKind.INSERTION, "новый текст")), TextDiff.spans("", "новый текст"))
    }

    @Test
    fun emptyResultBecomesSingleDeletion() {
        assertEquals(listOf(DiffSpan(DiffKind.DELETION, "старый текст")), TextDiff.spans("старый текст", ""))
    }

    @Test
    fun appendedPeriodIsTheOnlyChange() {
        val original = "Я вчера ходил в магазин и купил хлеб"

        assertEquals(
            listOf(DiffSpan(DiffKind.UNCHANGED, original), DiffSpan(DiffKind.INSERTION, ".")),
            assertValidDiff(original, "$original."),
        )
    }

    @Test
    fun replacedWordsLeaveNeighbouringWordsAndSpacesUnchanged() {
        assertEquals(
            listOf(
                DiffSpan(DiffKind.DELETION, "он"),
                DiffSpan(DiffKind.INSERTION, "она"),
                DiffSpan(DiffKind.UNCHANGED, " "),
                DiffSpan(DiffKind.DELETION, "пришёл"),
                DiffSpan(DiffKind.INSERTION, "пришла"),
            ),
            assertValidDiff("он пришёл", "она пришла"),
        )
    }

    @Test
    fun changedWordInsideOneLineKeepsOtherLinesUntouched() {
        val original = "первая строка\nвторая строка\nтретья строка"

        assertEquals(
            listOf(
                DiffSpan(DiffKind.UNCHANGED, "первая строка\nвторая "),
                DiffSpan(DiffKind.DELETION, "строка"),
                DiffSpan(DiffKind.INSERTION, "строчка"),
                DiffSpan(DiffKind.UNCHANGED, "\nтретья строка"),
            ),
            assertValidDiff(original, "первая строка\nвторая строчка\nтретья строка"),
        )
    }

    @Test
    fun whitespaceOnlyDifferencesAreRepresentedExactly() {
        assertEquals(
            listOf(
                DiffSpan(DiffKind.UNCHANGED, "один "),
                DiffSpan(DiffKind.DELETION, " "),
                DiffSpan(DiffKind.UNCHANGED, "два"),
            ),
            assertValidDiff("один  два", "один два"),
        )
        assertEquals(
            listOf(
                DiffSpan(DiffKind.UNCHANGED, "a\n"),
                DiffSpan(DiffKind.DELETION, "\n"),
                DiffSpan(DiffKind.UNCHANGED, "b"),
            ),
            assertValidDiff("a\n\nb", "a\nb"),
        )
    }

    @Test
    fun emojiChangesSpanWholeCodePointsNotSurrogateHalves() {
        assertEquals(
            listOf(
                DiffSpan(DiffKind.UNCHANGED, "Смайлик "),
                DiffSpan(DiffKind.DELETION, "😀"),
                DiffSpan(DiffKind.INSERTION, "🙂"),
                DiffSpan(DiffKind.UNCHANGED, " в тексте"),
            ),
            assertValidDiff("Смайлик 😀 в тексте", "Смайлик 🙂 в тексте"),
        )
    }

    @Test
    fun invariantsHoldOnMixedExamples() {
        listOf(
            "первая строка\nвторая строка\nтретья строка" to "первая строка\nвторая строка переработана\nтретья строка\n",
            "Параграф один.\n\nПараграф два." to "Параграф один.\n\nПараграф два исправлен.\n\nДобавлен новый параграф.",
            "Заметка with mixed English words и русский текст" to "Note with mixed English words and русский text",
            "Москва" to "москва",
            "привет\nмир" to "Привет, мир!",
            "список:\n- один\n- два" to "список:\n- один\n- два\n- три",
            "line1\r\nline2" to "line1\nline2",
            "заголовок задания" to "заголовок задания, уточнённый моделью",
        ).forEach { (original, result) -> assertValidDiff(original, result) }
    }

    @Test
    fun completelyDifferentTextsStillRebuildBothSides() {
        val original = "Первая заметка про рыжего кота.\nОн пьёт молоко по утрам.\nХвост у него пушистый."
        val result = "A completely different note.\nDogs prefer bones in the evening.\nTheir tails stay short."

        val spans = assertValidDiff(original, result)

        assertTrue("expected both deletions and insertions", spans.any { it.kind == DiffKind.DELETION })
        assertTrue("expected both deletions and insertions", spans.any { it.kind == DiffKind.INSERTION })
    }

    @Test
    fun longTextWithFewEditsStaysMostlyUnchanged() {
        val wordsPerLine = 8
        val lineCount = 320
        val lines = (0 until lineCount).map { line ->
            (0 until wordsPerLine).joinToString(" ") { column -> "слово${line * wordsPerLine + column}" }
        }
        val original = lines.joinToString("\n")
        assertTrue("expected the generated text to exceed 20 000 characters", original.length >= 20000)
        val edited = lines.toMutableList()
        for (edit in 0 until 10) {
            val line = (edit + 1) * 29
            edited[line] = edited[line].replace("слово${line * wordsPerLine + 4}", "правка")
        }
        val result = edited.joinToString("\n")

        val startedAt = System.nanoTime()
        val spans = assertValidDiff(original, result)
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        val changed = spans.filter { it.kind != DiffKind.UNCHANGED }
        assertTrue("expected the diff to finish in under 2000 ms, took $elapsedMs ms", elapsedMs < 2000)
        val changedLength = changed.sumOf { it.text.length }
        assertTrue("expected only small edited fragments, got $changedLength changed characters", changedLength < 300)
        val longestToken = "слово${lineCount * wordsPerLine}".length + 1
        assertTrue(
            "expected every changed span to be a single word, got lengths " +
                changed.joinToString("") { "${it.text.length}, " },
            changed.all { it.text.length <= longestToken },
        )
    }

    @Test
    fun veryLargeLineCountsFallBackToCoarseBlockSpans() {
        val lineCount = 4100
        val lines = (0 until lineCount).map { index -> "строка номер $index здесь" }
        val edited = lines.toMutableList()
        edited[0] = "начало изменено сразу"
        edited[lineCount - 1] = "финал изменён в самом конце"
        val original = lines.joinToString("\n")
        val result = edited.joinToString("\n")

        val spans = assertValidDiff(original, result)

        assertTrue(
            "expected the oversized middle to stay one coarse deletion",
            spans.any { it.kind == DiffKind.DELETION && it.text.contains('\n') },
        )
        assertTrue(
            "expected the oversized middle to stay one coarse insertion",
            spans.any { it.kind == DiffKind.INSERTION && it.text.contains('\n') },
        )
    }

    /** Checks the structural contract shared by every input: exact rebuild, no empty or duplicated-kind spans. */
    private fun assertValidDiff(original: String, result: String): List<DiffSpan> {
        val spans = TextDiff.spans(original, result)
        spans.forEachIndexed { index, span ->
            assertTrue("span $index must not be empty", span.text.isNotEmpty())
            if (index > 0) {
                assertTrue(
                    "spans ${index - 1} and $index must not share kind ${span.kind}",
                    spans[index - 1].kind != span.kind,
                )
            }
        }
        assertEquals(
            original,
            spans.filter { it.kind != DiffKind.INSERTION }.joinToString("") { it.text },
        )
        assertEquals(
            result,
            spans.filter { it.kind != DiffKind.DELETION }.joinToString("") { it.text },
        )
        return spans
    }
}

package com.example.speechnotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AiOutputValidatorTest {
    private val russian = "Вчера я ходил в магазин и купил там хлеб, молоко и яблоки, а потом встретил Марию."
    private val english = "Yesterday I went to the store and bought bread, milk and apples, then I met Mary outside."

    @Test
    fun correctedTextIsAccepted() {
        val source = "Вчера я ходил в магазин и купил там хлеба молоко и яблоки а потом встретил Марию"
        assertNull(AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, source, russian))
        assertNull(
            AiOutputValidator.rejectionReason(
                NoteTextAction.PROOFREAD,
                "yesterday i went to the store and bought bread milk and apples then i met mary outside",
                english,
            ),
        )
    }

    @Test
    fun commentaryInsteadOfTextIsRejected() {
        val answers = listOf(
            "**Source Fragment:** $russian\n**Analysis:** Исправлена пунктуация.\n**Result:** $russian",
            "Анализ: в тексте не хватает запятых.\nИсправленный текст: $russian",
            "<source_fragment_x>$russian</source_fragment_x>",
        )
        answers.forEach { answer ->
            assertEquals(
                "модель вернула разбор вместо текста",
                AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, russian, answer),
            )
        }
    }

    @Test
    fun thinkingBlockAndUnrequestedFenceAreStrippedBeforeValidation() {
        assertNull(
            AiOutputValidator.rejectionReason(
                NoteTextAction.PROOFREAD, russian, "<think>\nНужно расставить знаки.\n</think>\n$russian",
            ),
        )
        assertNull(AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, russian, "```\n$russian\n```"))
        assertEquals(russian, AiOutputValidator.cleanOutput("  <think>x</think>\n$russian\n "))
    }

    @Test
    fun translatedAnswerIsRejected() {
        assertEquals(
            "изменился язык текста",
            AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, russian, english),
        )
        assertEquals(
            "изменился язык текста",
            AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, english, russian),
        )
    }

    @Test
    fun shortRetellingIsRejectedByLength() {
        assertEquals(
            "длина текста изменилась слишком сильно",
            AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, russian, "Хлеб, молоко, яблоки."),
        )
        assertEquals(
            "длина текста изменилась слишком сильно",
            AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, russian, russian + " " + russian),
        )
    }

    @Test
    fun lostNumbersLinksAndHeadingsAreRejectedOnlyForProofreading() {
        val source = "## План\n\nОбновить SSL-сертификат 20 декабря, см. https://example.com/docs/spec?version=2"
        assertEquals(
            "потеряны числа",
            AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, source, source.replace("20 ", "")),
        )
        assertEquals(
            "потеряны ссылки",
            AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, source, source.replace("https://example.com/docs/spec?version=2", "документацию")),
        )
        assertEquals(
            "изменились заголовки",
            AiOutputValidator.rejectionReason(NoteTextAction.PROOFREAD, source, source.replaceFirst("## ", "")),
        )
        val structured = "### План\n\n- Обновить SSL-сертификат 20 декабря.\n- Документация: https://example.com/docs/spec?version=2"
        assertNull(AiOutputValidator.rejectionReason(NoteTextAction.STRUCTURE, source, structured))
    }

    @Test
    fun shortenedAndStructuredAnswersHaveTheirOwnLengthRanges() {
        assertNull(AiOutputValidator.rejectionReason(NoteTextAction.SHORTEN, russian, "Хлеб, молоко и яблоки."))
        assertEquals(
            "длина текста изменилась слишком сильно",
            AiOutputValidator.rejectionReason(NoteTextAction.SHORTEN, russian, russian + " " + russian),
        )
        assertNull(
            AiOutputValidator.rejectionReason(
                NoteTextAction.CHECKLIST, russian, "- [ ] Хлеб\n- [x] Молоко и яблоки\n- [ ] Встретить Марию",
            ),
        )
    }

    @Test
    fun titleMustBeShortCleanLineInTheSameShape() {
        assertEquals("Покупка продуктов и встреча", AiOutputValidator.cleanTitle("  Покупка продуктов и встреча. \n"))
        assertEquals("План на неделю", AiOutputValidator.cleanTitle("«План на неделю»"))
        assertEquals("План на неделю", AiOutputValidator.cleanTitle("Заголовок: **План на неделю**"))
        assertNull(AiOutputValidator.cleanTitle("Очень длинный заголовок в котором явно больше семи слов всего"))
        assertNull(AiOutputValidator.cleanTitle("Заголовок:"))
        assertNull(
            AiOutputValidator.rejectionReason(
                NoteTextAction.TITLE, russian, "Анализ: текст о покупках.\nЗаголовок: Покупки",
            ),
        )
        assertNotNull(
            AiOutputValidator.rejectionReason(
                NoteTextAction.TITLE, russian, "Один два три четыре пять шесть семь восемь девять",
            ),
        )
    }

    @Test
    fun checklistLosesStackedMarkersAndEmptyLines() {
        assertEquals(
            "- [ ] задача одна\n- [x] задача два\n- [ ] задача три",
            AiOutputValidator.normalizeChecklist(
                "- - [ ] задача одна\n\n- [x] задача два\n1. - [ ] задача три\n",
                "- задача одна\n- [x] задача два",
            ),
        )
    }

    @Test
    fun checklistInvalidBoxTokensNormalizeAndStateComesOnlyFromCheckedSourceTasks() {
        // The model wrote the garbage state "[-]": every box normalizes, and since the prose
        // source has no checked tasks at all, nothing may come out as already done.
        val output = "- [-] Заехать в магазин\n- [x] Обсудить отпуск"
        assertEquals(
            "- [ ] Заехать в магазин\n- [ ] Обсудить отпуск",
            AiOutputValidator.normalizeChecklist(output, "Сегодня с утра нужно заехать в строительный магазин."),
        )
        // A source that does have a checked task with the same body keeps its done state.
        val withDone = "- [x] Обсудить отпуск"
        assertEquals(
            "- [ ] Заехать в магазин\n- [x] Обсудить отпуск",
            AiOutputValidator.normalizeChecklist(output, withDone),
        )
    }

    @Test
    fun checklistMarkerWithoutBoxGetsAProperUncheckedBox() {
        assertEquals(
            "- [ ] задача без скобок",
            AiOutputValidator.normalizeChecklist("- задача без скобок", "- [x] другая задача"),
        )
    }

    @Test
    fun blankAnswerIsRejectedForEveryAction() {
        NoteTextAction.entries.forEach { action ->
            assertEquals("пустой ответ", AiOutputValidator.rejectionReason(action, russian, "  \n "))
        }
    }
}

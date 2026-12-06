package com.example.speechnotes.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrTextQualityTest {
    @Test
    fun removesLongLowDiversityDetectorNoiseAndKeepsSurroundingText() {
        val input = "Отчёт о встрече\n\nyyуyууyyуyуууyyууyyуyууyууyyуyуyyуyyуyуууyу\nСледующая строка"

        assertEquals("Отчёт о встрече\n\nСледующая строка", OcrTextQuality.removeDetectorNoise(input))
    }

    @Test
    fun removesNoiseTokenAttachedToRecognizedSentence() {
        val input = "интерфейса и проверку словаря исправлений. yyуyууyyуyуууyyууyyуyууyууyyуyуyyуyyуyуууyу"

        assertEquals("интерфейса и проверку словаря исправлений.", OcrTextQuality.removeDetectorNoise(input))
    }

    @Test
    fun preservesLongNaturalLanguageAndShortRepeatedText() {
        val input = "English part: the quick brown fox jumps over the lazy dog\nмама мама"

        assertEquals(input, OcrTextQuality.removeDetectorNoise(input))
    }

    @Test
    fun preservesParagraphBreaksAroundRemovedNoise() {
        val input = "Заголовок\n\nшшшшшшшшшшшшшшшшшшшшшшшшшш\n\nТекст абзаца"

        assertEquals("Заголовок\n\nТекст абзаца", OcrTextQuality.removeDetectorNoise(input))
    }
}

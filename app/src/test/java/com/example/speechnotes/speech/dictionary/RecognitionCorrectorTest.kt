package com.example.speechnotes.speech.dictionary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionCorrectorTest {
    private val rules = listOf(
        DictionaryRule(1, "комус", "Commus"),
        DictionaryRule(2, "викли", "weekly"),
        DictionaryRule(3, "квен", "Qwen"),
    )

    @Test
    fun normalizePhraseTrimsAndCollapsesWhitespace() {
        assertEquals("раз два", RecognitionCorrector.normalizePhrase("  раз \t два\n "))
        assertEquals("комус", RecognitionCorrector.normalizePhrase("комус"))
        assertNull(RecognitionCorrector.normalizePhrase("   "))
        assertNull(RecognitionCorrector.normalizePhrase(""))
    }

    @Test
    fun validateReportsConcreteRussianProblems() {
        assertEquals(RecognitionCorrector.RejectReason.EMPTY_SOURCE, RecognitionCorrector.validate("  ", "правильно"))
        assertEquals(RecognitionCorrector.RejectReason.EMPTY_REPLACEMENT, RecognitionCorrector.validate("комус", " "))
        assertEquals(RecognitionCorrector.RejectReason.ALREADY_CORRECT, RecognitionCorrector.validate("комус", " КОМУС "))
        assertEquals(RecognitionCorrector.RejectReason.DUPLICATE, RecognitionCorrector.validate(" комус ", "другое", rules))
        assertNull(RecognitionCorrector.validate("гейтс", "Gates", rules))
    }

    @Test
    fun validateKeepsTheRuleBeingEdited() {
        assertNull(RecognitionCorrector.validate("комус", "Commus", rules, editingRuleId = 1))
        assertEquals(RecognitionCorrector.RejectReason.DUPLICATE, RecognitionCorrector.validate("комус", "Commus", rules, editingRuleId = 2))
        assertNull(RecognitionCorrector.validate("квен", "Qwen", rules, editingRuleId = 3))
    }

    @Test
    fun appliesWholeWordRulesAcrossCyrillicPunctuation() {
        assertEquals("Commus", RecognitionCorrector.apply("комус", rules))
        assertEquals("Commus, Commus!", RecognitionCorrector.apply("комус, комус!", rules))
        assertEquals("Встреча с Commus.", RecognitionCorrector.apply("Встреча с комус.", rules))
        assertEquals("Qwen.", RecognitionCorrector.apply("Квен.", rules))
    }

    @Test
    fun doesNotMatchInsideLongerWords() {
        assertEquals("квент", RecognitionCorrector.apply("квент", rules))
        assertEquals("комусный", RecognitionCorrector.apply("комусный", rules))
    }

    @Test
    fun apostrophesCountAsWordCharacters() {
        val apostropheRules = listOf(DictionaryRule(1, "don", "Дон"))
        assertEquals("don't", RecognitionCorrector.apply("don't", apostropheRules))
        assertEquals("Дон", RecognitionCorrector.apply("don", apostropheRules))
    }

    @Test
    fun digitsActAsWordCharacters() {
        val numeric = listOf(DictionaryRule(1, "10", "десять"))
        assertEquals("х10", RecognitionCorrector.apply("х10", numeric))
        assertEquals("десять-я", RecognitionCorrector.apply("10-я", numeric))
    }

    @Test
    fun matchingIsCaseInsensitiveForCyrillic() {
        assertEquals("Qwen Qwen", RecognitionCorrector.apply("Квен КВЕН", listOf(DictionaryRule(1, "квен", "Qwen"))))
    }

    @Test
    fun multiWordRuleMatchesIrregularWhitespaceButNotGluedWords() {
        val multi = listOf(DictionaryRule(1, "биг модель", "Big model"))
        assertEquals("Big model.", RecognitionCorrector.apply("биг\t модель.", multi))
        assertEquals("бигмодель", RecognitionCorrector.apply("бигмодель", multi))
    }

    @Test
    fun longestRuleWinsAtTheSamePosition() {
        val both = listOf(
            DictionaryRule(1, "биг", "Big"),
            DictionaryRule(2, "биг модель", "Big model"),
        )
        assertEquals("Big model", RecognitionCorrector.apply("биг модель", both))
        assertEquals("Big", RecognitionCorrector.apply("биг", both))
    }

    @Test
    fun replacedTextIsNeverRescanned() {
        val cascading = listOf(
            DictionaryRule(1, "а", "б"),
            DictionaryRule(2, "б", "в"),
        )
        assertEquals("б в", RecognitionCorrector.apply("а б", cascading))
    }

    @Test
    fun casePropagationFollowsTheMatchedText() {
        assertEquals("Weekly план", RecognitionCorrector.apply("Викли план", rules))
        assertEquals("weekly план", RecognitionCorrector.apply("викли план", rules))
        assertEquals("WEEKLY план", RecognitionCorrector.apply("ВИКЛИ план", listOf(DictionaryRule(1, "викли", "weekly"))))
        assertEquals("Qwen", RecognitionCorrector.apply("Квен", listOf(DictionaryRule(1, "квен", "Qwen"))))
    }

    @Test
    fun disabledRulesAreIgnored() {
        val disabled = listOf(DictionaryRule(1, "комус", "Commus", enabled = false))
        assertEquals("комус", RecognitionCorrector.apply("комус", disabled))
        assertEquals("Commus", RecognitionCorrector.apply("комус", rules + disabled))
    }

    @Test
    fun lookalikeLatinAndCyrillicLettersStayDifferent() {
        // U+0435 is Cyrillic е, U+0065 is Latin e; only exact case folds may match.
        val cyrillicRule = listOf(DictionaryRule(1, "е", "X"))
        assertEquals("X X", RecognitionCorrector.apply("\u0435 \u0435", cyrillicRule))
        assertEquals("\u0065 \u0065", RecognitionCorrector.apply("\u0065 \u0065", cyrillicRule))
    }

    @Test
    fun replacementIsEmittedLiterally() {
        val literal = listOf(DictionaryRule(1, "цена", "\$usd\\price"))
        assertEquals("\$usd\\price", RecognitionCorrector.apply("цена", literal))
    }

    @Test
    fun emptyTextOrRulesAreUnchanged() {
        val text = "нет правил"
        assertSame(text, RecognitionCorrector.apply(text, emptyList()))
        assertEquals("", RecognitionCorrector.apply("", rules))
        assertEquals(text, RecognitionCorrector.apply(text, listOf(DictionaryRule(1, "комус", "  "))))
    }

    @Test
    fun hundredsOfRulesStayFastOnDictationSizedText() {
        val many = (1..300).map { DictionaryRule(it.toLong(), "слово$it", "замена$it") }
        val text = buildString {
            repeat(8) { append("раз два три четыре слово200 пять слово300 слово2 слово20 word1 ") }
        }
        assertTrue("text length ${text.length}", text.length in 400..600)
        val startedAt = System.nanoTime()
        val corrected = RecognitionCorrector.apply(text, many)
        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000
        // Prefix rules must not match inside longer words: only whole-word rules fire.
        assertTrue(corrected.contains("замена200"))
        assertTrue(corrected.contains("замена300"))
        assertTrue(corrected.contains("замена2 "))
        assertFalse(corrected.contains("слово200"))
        assertTrue("took ${elapsedMillis}ms", elapsedMillis < 1000)
    }
}

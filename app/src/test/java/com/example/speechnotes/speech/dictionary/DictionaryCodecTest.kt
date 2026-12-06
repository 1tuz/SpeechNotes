package com.example.speechnotes.speech.dictionary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryCodecTest {
    @Test
    fun parsesCanonicalLinesWithSequentialIds() {
        val parsed = DictionaryCodec.parse(listOf("[x] комус -> Commus", "[ ] викли -> weekly"))
        assertEquals(
            listOf(
                DictionaryRule(1, "комус", "Commus", enabled = true),
                DictionaryRule(2, "викли", "weekly", enabled = false),
            ),
            parsed.rules,
        )
        assertTrue(parsed.unparsed.isEmpty())
    }

    @Test
    fun acceptsArrowAndTabSeparators() {
        val parsed = DictionaryCodec.parse(listOf("[x] квен→Qwen", "[ ] биг модель\tBig model"))
        assertEquals(
            listOf(
                DictionaryRule(1, "квен", "Qwen", enabled = true),
                DictionaryRule(2, "биг модель", "Big model", enabled = false),
            ),
            parsed.rules,
        )
    }

    @Test
    fun canonicalSeparatorWinsWhenSeveralArePresent() {
        val parsed = DictionaryCodec.parse(listOf("[x] биг\tбиг -> Big model"))
        assertEquals(listOf(DictionaryRule(1, "биг биг", "Big model")), parsed.rules)
    }

    @Test
    fun commentsAndBlankLinesAreIgnored() {
        val parsed = DictionaryCodec.parse(listOf("# пользовательский словарь", "", "[x] квен -> Qwen"))
        assertEquals(listOf(DictionaryRule(1, "квен", "Qwen")), parsed.rules)
        assertTrue(parsed.unparsed.isEmpty())
    }

    @Test
    fun unparsedLinesAreKeptVerbatim() {
        val broken = "сломанная строка без префикса"
        val parsed = DictionaryCodec.parse(listOf("[x] квен -> Qwen", broken, "квен -> Qwen"))
        assertEquals(1, parsed.rules.size)
        assertEquals(listOf(broken, "квен -> Qwen"), parsed.unparsed)
    }

    @Test
    fun invalidMarkersAndEmptyBodiesAreUnparsed() {
        val lines = listOf("[y] квен -> Qwen", "[x] толькоисточник", "[x]", "[] x -> y")
        val parsed = DictionaryCodec.parse(lines)
        assertTrue(parsed.rules.isEmpty())
        assertEquals(lines, parsed.unparsed)
    }

    @Test
    fun normalizesWhitespaceInParsedRules() {
        val parsed = DictionaryCodec.parse(listOf("[x]  биг   модель  ->   Big   model "))
        assertEquals(listOf(DictionaryRule(1, "биг модель", "Big model")), parsed.rules)
    }

    @Test
    fun formatProducesCanonicalLines() {
        val text = DictionaryCodec.format(
            listOf(
                DictionaryRule(5, "комус", "Commus"),
                DictionaryRule(9, "биг модель", "Big model", enabled = false),
            ),
        )
        assertEquals("[x] комус -> Commus\n[ ] биг модель -> Big model", text)
    }

    @Test
    fun exportImportRoundTripKeepsRules() {
        val rules = listOf(
            DictionaryRule(5, "комус", "Commus"),
            DictionaryRule(9, "биг модель", "Big model", enabled = false),
            DictionaryRule(12, "квен", "Qwen"),
        )
        val exported = DictionaryCodec.format(rules)
        val reimported = DictionaryCodec.parse(exported.lines())
        assertEquals(listOf(rules[0].copy(id = 1), rules[1].copy(id = 2), rules[2].copy(id = 3)), reimported.rules)
        assertTrue(reimported.unparsed.isEmpty())
        assertEquals(exported, DictionaryCodec.format(reimported.rules))
    }
}

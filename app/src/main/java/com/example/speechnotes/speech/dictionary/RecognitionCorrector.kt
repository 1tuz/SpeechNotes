package com.example.speechnotes.speech.dictionary

import java.util.regex.Pattern

/**
 * Applies user dictionary rules to finalized recognition text. Pure Kotlin on purpose: the host
 * JVM unit tests cannot use org.json or android classes, so all matching lives here and the UI
 * only wraps it.
 */
object RecognitionCorrector {

    /** Trims and collapses inner whitespace runs to one space; null when nothing usable remains. */
    fun normalizePhrase(value: String): String? =
        value.trim().replace(WHITESPACE, " ").takeIf(String::isNotEmpty)

    /** Why the pair was rejected. The UI maps it to localized text; this class stays resource-free. */
    enum class RejectReason { EMPTY_SOURCE, EMPTY_REPLACEMENT, ALREADY_CORRECT, DUPLICATE }

    /**
     * Returns null when the pair is acceptable, otherwise a [RejectReason]. Sources are compared
     * case-insensitively after normalization; [editingRuleId] is excluded so a rule can keep its
     * own source while being edited.
     */
    fun validate(
        source: String,
        replacement: String,
        existing: List<DictionaryRule> = emptyList(),
        editingRuleId: Long? = null,
    ): RejectReason? {
        val normalizedSource = normalizePhrase(source) ?: return RejectReason.EMPTY_SOURCE
        val normalizedReplacement = normalizePhrase(replacement) ?: return RejectReason.EMPTY_REPLACEMENT
        if (normalizedSource.equals(normalizedReplacement, ignoreCase = true)) {
            return RejectReason.ALREADY_CORRECT
        }
        val duplicate = existing.any { rule ->
            rule.id != editingRuleId &&
                normalizePhrase(rule.source)?.equals(normalizedSource, ignoreCase = true) == true
        }
        return if (duplicate) RejectReason.DUPLICATE else null
    }

    /**
     * One deterministic left-to-right pass: every match is replaced once and replaced text is
     * emitted without rescanning, so rules cannot cascade through each other.
     */
    fun apply(text: String, rules: List<DictionaryRule>): String {
        if (text.isEmpty()) return text
        val compiled = compiledFor(rules) ?: return text
        val matcher = compiled.pattern.matcher(text)
        val result = StringBuilder(text.length)
        var copiedUntil = 0
        while (matcher.find()) {
            result.append(text, copiedUntil, matcher.start())
            val matchedIndex = compiled.orderedRules.indices.first { matcher.group(it + 1) != null }
            result.append(
                propagateCase(
                    text.substring(matcher.start(), matcher.end()),
                    compiled.orderedRules[matchedIndex].replacement,
                ),
            )
            copiedUntil = matcher.end()
        }
        result.append(text, copiedUntil, text.length)
        return result.toString()
    }

    /**
     * The dictionary hands out one immutable list until it changes, so the last compilation is kept
     * while the same instance arrives: a session then pays for the regex once, not once per segment.
     */
    @Volatile private var cache: Pair<List<DictionaryRule>, CompiledRules?>? = null

    private fun compiledFor(rules: List<DictionaryRule>): CompiledRules? {
        cache?.let { (cachedRules, compiled) -> if (cachedRules === rules) return compiled }
        return compile(rules).also { cache = rules to it }
    }

    /**
     * Folds all usable rules into one alternation regex so a few hundred rules still cost a single
     * scan. Alternatives are ordered longest-first (then alphabetically) because the regex engine
     * takes the first alternative that matches, which is how the longest rule wins at a position.
     * Each alternative owns a capture group so [apply] can find the replacement afterwards.
     */
    internal fun compile(rules: List<DictionaryRule>): CompiledRules? {
        val ordered = rules.asSequence()
            .filter(DictionaryRule::enabled)
            .mapNotNull { rule ->
                val source = normalizePhrase(rule.source)
                val replacement = normalizePhrase(rule.replacement)
                if (source == null || replacement == null) null
                else rule.copy(source = source, replacement = replacement)
            }
            .toList()
            .sortedWith(
                compareByDescending<DictionaryRule> { it.source.length }
                    .thenComparator { left, right -> left.source.compareTo(right.source) },
            )
        if (ordered.isEmpty()) return null
        val alternatives = ordered.joinToString("|") { rule ->
            "(" + rule.source.split(WHITESPACE).joinToString(WHITESPACE_PATTERN, transform = Pattern::quote) + ")"
        }
        // Word characters are letters, digits and apostrophes: a match must start at a word start
        // and end at a word end, so `квен` matches `Квен,` but not `квент` or the `don` in `don't`.
        // UNICODE_CASE makes the fold Unicode-aware; ASCII-only CASE_INSENSITIVE would miss Cyrillic.
        val pattern = Pattern.compile(
            "(?<![$WORD_CHARACTERS])(?:$alternatives)(?![$WORD_CHARACTERS])",
            Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE,
        )
        return CompiledRules(pattern, ordered)
    }

    /**
     * Copies replacement casing from the matched text. An all-uppercase match wins first so that
     * e.g. `ВИКЛИ` gets a fully uppercase replacement; only then does the first-letter rule apply.
     * `$` and `\` in replacements stay literal because apply() never uses appendReplacement.
     */
    private fun propagateCase(matched: String, replacement: String): String = when {
        matched.any(Char::isUpperCase) &&
            matched.none(Char::isLowerCase) &&
            replacement.none(Char::isUpperCase) -> replacement.uppercase()
        matched.first().isUpperCase() && replacement.first().isLowerCase() ->
            replacement.replaceFirstChar { it.uppercaseChar() }
        else -> replacement
    }

    /** The pattern plus the rules in alternation order: group i+1 belongs to orderedRules[i]. */
    internal class CompiledRules internal constructor(
        val pattern: Pattern,
        val orderedRules: List<DictionaryRule>,
    )

    private val WHITESPACE = Regex("\\s+")
    private const val WHITESPACE_PATTERN = "\\s+"
    private const val WORD_CHARACTERS = "\\p{L}\\p{Nd}'’"
}

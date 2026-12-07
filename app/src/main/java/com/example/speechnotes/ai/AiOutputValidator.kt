package com.example.speechnotes.ai

/**
 * Rejects model answers that are not the requested text: commentary instead of content, another
 * language, or lost numbers, links and headings. Pure Kotlin so every rule is unit-tested on the
 * host JVM. A rejected proofreading answer leaves its fragment unchanged; the user reviews the rest.
 */
internal object AiOutputValidator {

    /** Null when [output] is usable for [action], otherwise a short Russian reason. */
    fun rejectionReason(action: NoteTextAction, source: String, output: String): String? {
        val text = unwrapFence(cleanOutput(output), source)
        if (text.isBlank()) return "пустой ответ"
        if (action == NoteTextAction.TITLE) {
            val title = cleanTitle(text)
            return if (title == null) "это не короткий заголовок" else null
        }
        if (looksLikeCommentary(text)) return "модель вернула разбор вместо текста"
        val ratio = text.length.toDouble() / source.length.coerceAtLeast(1)
        val range = if (action == NoteTextAction.PROOFREAD) {
            if (source.length >= LONG_SOURCE_CHARS) 0.5..1.6 else 0.3..2.5
        } else when (action) {
            NoteTextAction.STRUCTURE -> 0.5..2.2
            NoteTextAction.CHECKLIST -> 0.1..4.0
            NoteTextAction.SHORTEN -> 0.15..1.05
            NoteTextAction.TITLE -> 0.0..1.0
        }
        if (ratio !in range) return "длина текста изменилась слишком сильно"
        if (links(source).any { link -> occurrences(text, link) < occurrences(source, link) }) return "потеряны ссылки"
        if (action == NoteTextAction.PROOFREAD) {
            if (numbers(source).any { number -> occurrences(text, number) < occurrences(source, number) }) return "потеряны числа"
            if (headingCount(source) != headingCount(text)) return "изменились заголовки"
            if (languageChanged(source, text)) return "изменился язык текста"
        }
        return null
    }

    /** The answer as it goes into the note: no thinking block, no surrounding whitespace. */
    fun cleanOutput(output: String): String =
        thinkBlock.replace(output, "").replace(unclosedThink, "").trim()

    /** First line as a 1–7 word title without quotes, Markdown markers or a trailing period; null when unusable. */
    fun cleanTitle(output: String): String? {
        val line = cleanOutput(output).lineSequence().firstOrNull(String::isNotBlank) ?: return null
        val title = titleLabel.replace(line, "")
            .trim()
            .trim('#', ' ', '\t')
            .trim('"', '\'', '«', '»', '“', '”', '`', '*')
            .trimEnd('.', '!', '?', '…', ' ')
            .replace(WHITESPACE, " ")
            .trim()
        if (title.isEmpty() || title.length > MAX_TITLE_CHARS) return null
        if (title.split(' ').size > MAX_TITLE_WORDS) return null
        return title
    }

    /**
     * Checklist lines as the editor expects them: a fragment boundary can leave a list marker in
     * front of a task ("– - [ ] …"), empty lines between tasks carry no meaning, and any bracket
     * token the model wrote ([], [-], [x]) normalizes to a proper checkbox. The checked state is
     * inherited only from checked tasks with the same body in [source] — a prose source (no
     * checkboxes) therefore always yields unchecked boxes, never a hallucinated "done".
     */
    fun normalizeChecklist(output: String, source: String = ""): String {
        val checkedBodies = checkedBodiesIn(source)
        return output.lineSequence()
            .map { line ->
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                var body = line.drop(indent.length)
                while (true) {
                    val next = stackedMarker.replace(body, "")
                    if (next == body) break
                    body = next
                }
                val taskLineMatch = taskLine.matchEntire(body)
                if (taskLineMatch == null) {
                    indent + body.trimEnd()
                } else {
                    val prefix = taskLineMatch.groupValues[1]
                    val written = taskLineMatch.groupValues[2]
                    val tail = taskLineMatch.groupValues[3]
                    val checked = written.equals("x", ignoreCase = true) &&
                        tail.trim().lowercase() in checkedBodies
                    val box = if (checked) "[x]" else "[ ]"
                    indent + prefix + box + if (tail.isEmpty()) "" else " $tail"
                }
            }
            .filter(String::isNotEmpty)
            .joinToString("\n")
    }

    /** Task line after the stacked-marker cleanup: list marker, an optional box token, the body. */
    private val taskLine = Regex("^((?:[-+*]|[0-9]{1,9}[.)])[ \\t]+)(?:\\[([^\\]]{0,3})\\][ \\t]+)?(.*)$")

    /** Bodies of the source's checked tasks, normalized for case-insensitive inheritance. */
    private fun checkedBodiesIn(source: String): Set<String> =
        source.replace("\r\n", "\n").lineSequence()
            .mapNotNull { line -> taskLine.matchEntire(line.trim())?.takeIf { it.groupValues[2].equals("x", true) } }
            .map { it.groupValues[3].trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

    /**
     * A small model sometimes wraps the whole answer in a code fence it was not asked for. The fence
     * is dropped when the source has none, so a real fenced block in the note is never touched.
     */
    private fun unwrapFence(text: String, source: String): String {
        if (source.contains("```")) return text
        val match = wrappingFence.matchEntire(text) ?: return text
        return match.groupValues[1].trim()
    }

    private fun looksLikeCommentary(text: String): Boolean =
        commentaryLabel.containsMatchIn(text) || leakedTag.containsMatchIn(text)

    private fun languageChanged(source: String, output: String): Boolean {
        val before = cyrillicShare(source) ?: return false
        val after = cyrillicShare(output) ?: return before >= 0.85
        return before >= 0.85 && after < 0.6 || before <= 0.15 && after > 0.4
    }

    /** Share of Cyrillic among Cyrillic + Latin letters; null when the text is too short to tell. */
    private fun cyrillicShare(text: String): Double? {
        var cyrillic = 0
        var latin = 0
        for (character in text) {
            when (Character.UnicodeBlock.of(character)) {
                Character.UnicodeBlock.CYRILLIC,
                Character.UnicodeBlock.CYRILLIC_SUPPLEMENTARY,
                Character.UnicodeBlock.CYRILLIC_EXTENDED_A,
                Character.UnicodeBlock.CYRILLIC_EXTENDED_B,
                Character.UnicodeBlock.CYRILLIC_EXTENDED_C -> cyrillic++
                Character.UnicodeBlock.BASIC_LATIN,
                Character.UnicodeBlock.LATIN_1_SUPPLEMENT,
                Character.UnicodeBlock.LATIN_EXTENDED_A,
                Character.UnicodeBlock.LATIN_EXTENDED_ADDITIONAL -> if (character.isLetter()) latin++
                else -> Unit
            }
        }
        val total = cyrillic + latin
        return if (total < MIN_SCRIPT_LETTERS) null else cyrillic.toDouble() / total
    }

    private fun occurrences(text: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var index = text.indexOf(needle)
        while (index >= 0) {
            count++
            index = text.indexOf(needle, index + needle.length)
        }
        return count
    }

    private fun numbers(text: String): List<String> = number.findAll(text).map(MatchResult::value).toList()
    private fun links(text: String): List<String> = link.findAll(text).map(MatchResult::value).toList()
    private fun headingCount(text: String): Int = text.lineSequence().count { heading.containsMatchIn(it) }

    private const val LONG_SOURCE_CHARS = 40
    private const val MIN_SCRIPT_LETTERS = 20
    private const val MAX_TITLE_WORDS = 7
    private const val MAX_TITLE_CHARS = 80
    private val WHITESPACE = Regex("\\s+")
    private val thinkBlock = Regex("(?s)<think>.*?</think>")
    private val unclosedThink = Regex("(?s)<think>.*")
    private val wrappingFence = Regex("(?s)^```[\\w-]*\\s*\\n?(.*)\\n?```$")
    private val commentaryLabel = Regex(
        "(?imu)^\\s*(?:\\*\\*|__)?\\s*(?:source fragment|исходный текст|оригинал(?:ный текст)?|analysis|анализ|" +
            "corrected (?:text|version)|исправленный текст|исправленная версия|предлагаемый вариант|предложение|" +
            "пояснени[ея]|объяснени[ея]|result|результат|итог|изменения|заключение)\\s*(?:\\*\\*|__)?\\s*[:—–-]",
    )
    private val leakedTag = Regex("(?i)<\\/?(?:source_fragment\\w*|think|analysis|answer|output|im_start|im_end)>")
    private val stackedMarker = Regex("^(?:[-+*–—]|\\d{1,9}[.)])\\s+(?=- \\[[\\s xX]\\])")
    private val titleLabel = Regex("(?iu)^\\s*(?:заголовок|title)\\s*[:.—–-]\\s*")
    private val number = Regex("\\d+")
    private val link = Regex("https?://[^\\s)<>\"'\\]]+")
    private val heading = Regex("^\\s{0,3}#{1,6}\\s")
}

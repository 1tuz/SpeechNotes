package com.example.speechnotes.ai

/**
 * Deterministic conversion of existing Markdown structure into a task checklist — no model
 * involved, so no item can be dropped or invented. Applies only when every nonblank line is a
 * list item or a heading: list markers become `- [ ]` checkboxes with the checked state and
 * indentation preserved, headings and blank lines stay as-is. Returns null when the text has
 * prose paragraphs — extracting tasks from unstructured text needs the language model.
 */
internal object MarkdownChecklistConverter {
    private val listLine = Regex("^(\\s*)([-+*]|[0-9]{1,9}[.)])(\\s+)(\\[[ xX]](?:\\s+))?(.*)$")
    private val headingLine = Regex("^ {0,3}#{1,6}([ \\t]|$)")
    /** `---`, `* * *`, `- - -`: a thematic break is not a task; leave such text to the model. */
    private val thematicBreak = Regex("^ {0,3}([-*_])[ \\t]*(?:\\1[ \\t]*){2,}$")

    fun tryConvert(source: String): String? {
        val lines = source.replace("\r\n", "\n").split('\n')
        if (source.isBlank()) return null
        val convertible = lines.filter { it.isNotBlank() }.all { line ->
            listLine.matches(line) || headingLine.containsMatchIn(line)
        }
        if (!convertible || lines.any { it.isNotBlank() && thematicBreak.matches(it) }) return null
        return lines.joinToString("\n") { line ->
            when {
                line.isBlank() -> line
                headingLine.containsMatchIn(line) -> line
                else -> {
                    val match = listLine.matchEntire(line) ?: return@joinToString line
                    val indent = match.groupValues[1]
                    val checked = match.groupValues[4]
                    val box = if (checked.isEmpty()) "[ ]" else "[${checked[1]}]"
                    "$indent- $box ${match.groupValues[5]}"
                }
            }
        }
    }
}

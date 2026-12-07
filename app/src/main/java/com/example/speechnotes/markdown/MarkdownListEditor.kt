package com.example.speechnotes.markdown

data class EditorState(val text: String, val selectionStart: Int, val selectionEnd: Int = selectionStart) {
    init { require(selectionStart in 0..text.length && selectionEnd in 0..text.length) }
}

enum class MarkdownListType { BULLET, ORDERED, TASK }

/** Pure structural editing commands for Markdown source; safe to call from Compose or other UIs. */
object MarkdownListEditor {
    private val item = Regex("^( *)([-+*]|[0-9]{1,9}[.)])( +)(\\[[ xX]] +)?(.*)$")
    private val ordered = Regex("^( *)([0-9]{1,9}[.)])( +)(.*)$")
    private const val MAX_DEPTH = 3

    /** True only when the IME edit replaces the old selection with exactly one line break. */
    fun isEnterReplacement(state: EditorState, updatedText: String): Boolean {
        val start = minOf(state.selectionStart, state.selectionEnd)
        val end = maxOf(state.selectionStart, state.selectionEnd)
        return updatedText == state.text.replaceRange(start, end, "\n")
    }

    /**
     * Detects "the IME just inserted a line break at the collapsed cursor" even when the same edit also
     * changed text on that line (autocorrect). Returns the state as it was BEFORE the line break existed,
     * so the caller can run [enter] on it; null when the edit is anything else.
     */
    fun lineBreakAnchor(old: EditorState, updatedText: String, updatedSelectionStart: Int, updatedSelectionEnd: Int): EditorState? {
        if (old.selectionStart != old.selectionEnd) return null
        val position = old.selectionStart
        val cursor = updatedSelectionStart
        if (updatedSelectionStart != updatedSelectionEnd) return null
        if (cursor !in 1..updatedText.length) return null
        if (updatedText[cursor - 1] != '\n') return null
        if (old.text.substring(position) != updatedText.substring(cursor)) return null
        val oldLineStart = if (position == 0) 0 else old.text.lastIndexOf('\n', position - 1) + 1
        val newLineStart = if (cursor < 2) 0 else updatedText.lastIndexOf('\n', cursor - 2) + 1
        if (old.text.substring(0, oldLineStart) != updatedText.substring(0, newLineStart)) return null
        return EditorState(updatedText.removeRange(cursor - 1, cursor), cursor - 1)
    }

    /** Enter splits a non-empty item, exits an empty root item, and outdents an empty nested item. */
    fun enter(state: EditorState): EditorState {
        val start = minOf(state.selectionStart, state.selectionEnd)
        val end = maxOf(state.selectionStart, state.selectionEnd)
        val lineStart = lineStart(state.text, start)
        val lineEnd = lineEnd(state.text, end)
        val lineIndex = state.text.substring(0, lineStart).count { it == '\n' }
        if (MarkdownSourceStructure.codeBlockLines(state.text).getOrElse(lineIndex) { false }) return replace(state, start, end, "\n")
        val line = state.text.substring(lineStart, lineEnd)
        val match = item.matchEntire(line) ?: return replace(state, start, end, "\n")
        val indent = match.groupValues[1]
        val token = match.groupValues[2]
        val spaces = match.groupValues[3]
        val task = match.groupValues[4]
        val bodyStart = lineStart + indent.length + token.length + spaces.length + task.length
        val bodyBefore = state.text.substring(bodyStart, start.coerceIn(bodyStart, lineEnd))
        val bodyAfter = state.text.substring(end.coerceIn(bodyStart, lineEnd), lineEnd)
        val emptyAfterReplacement = (bodyBefore + bodyAfter).isBlank()
        if (emptyAfterReplacement) {
            if (indent.isEmpty()) return replace(state, lineStart, lineEnd, "")
            val parentContentIndent = previousItem(state.text, lineStart)?.indent ?: 0
            val prefix = " ".repeat(parentContentIndent) + token + spaces + task
            return replace(state, lineStart, lineEnd, prefix + match.groupValues[5], cursor = lineStart + prefix.length)
        }
        val nextMarker = if (token.first().isDigit()) "${token.dropLast(1).toInt() + 1}${token.last()}" else token
        val nextTask = if (task.isEmpty()) "" else "[ ] "
        val prefix = indent + nextMarker + spaces + nextTask
        return replace(state, start, end, "\n$prefix", cursor = start + 1 + prefix.length)
    }

    /** Indents a list item under the preceding sibling, if there is one and depth remains <= 3. */
    fun indent(state: EditorState): EditorState {
        val fenced = MarkdownSourceStructure.codeBlockLines(state.text)
        return mapSelectedLines(state) { lines, index ->
            if (fenced.getOrElse(index) { false }) return@mapSelectedLines lines[index]
            val current = item.matchEntire(lines[index]) ?: return@mapSelectedLines lines[index]
            if (depthAt(lines, index, fenced) >= MAX_DEPTH) return@mapSelectedLines lines[index]
            val previousIndex = (index - 1 downTo 0).firstOrNull { candidate ->
                if (fenced.getOrElse(candidate) { false }) return@firstOrNull false
                val previous = item.matchEntire(lines[candidate]) ?: return@firstOrNull false
                previous.groupValues[1].length == current.groupValues[1].length
            } ?: return@mapSelectedLines lines[index]
            val parent = item.matchEntire(lines[previousIndex]) ?: return@mapSelectedLines lines[index]
            val newIndent = parent.groupValues[1].length + parent.groupValues[2].length + parent.groupValues[3].length + parent.groupValues[4].length
            " ".repeat(newIndent) + lines[index].drop(current.groupValues[1].length)
        }
    }

    /** Outdents a list item by one CommonMark indentation step. */
    fun outdent(state: EditorState): EditorState {
        val fenced = MarkdownSourceStructure.codeBlockLines(state.text)
        return mapSelectedLines(state) { lines, index ->
            if (fenced.getOrElse(index) { false }) return@mapSelectedLines lines[index]
            val parsed = item.matchEntire(lines[index]) ?: return@mapSelectedLines lines[index]
            val indent = parsed.groupValues[1].length
            if (indent == 0) lines[index] else {
                val parentIndent = (index - 1 downTo 0).firstNotNullOfOrNull { candidate ->
                    if (!fenced.getOrElse(candidate) { false }) {
                        item.matchEntire(lines[candidate])?.groupValues?.get(1)?.length?.takeIf { it < indent }
                    } else null
                } ?: (indent - 2).coerceAtLeast(0)
                " ".repeat(parentIndent) + lines[index].drop(indent)
            }
        }
    }

    /** Converts selected nonblank lines to one list type without stacking duplicate markers. */
    fun changeType(state: EditorState, type: MarkdownListType): EditorState {
        val fenced = MarkdownSourceStructure.codeBlockLines(state.text)
        val orderedCounters = mutableMapOf<Int, Int>()
        // A caret on a blank line starts the list there; blank lines inside a multi-line
        // selection stay untouched, so surrounding paragraphs are not stuffed with markers.
        val low = minOf(state.selectionStart, state.selectionEnd)
        val high = maxOf(state.selectionStart, state.selectionEnd)
        val singleLine = state.text.indexOf('\n', low).let { it < 0 || it >= high }
        return mapSelectedLines(state) { lines, index ->
            if (fenced.getOrElse(index) { false }) return@mapSelectedLines lines[index]
            val line = lines[index]
            if (line.isBlank()) {
                orderedCounters.clear()
                if (!singleLine) return@mapSelectedLines line
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                return@mapSelectedLines when (type) {
                    MarkdownListType.BULLET -> indent + "- "
                    MarkdownListType.ORDERED -> indent + "1. "
                    MarkdownListType.TASK -> indent + "- [ ] "
                }
            }
            val parsed = item.matchEntire(line)
            val indent = parsed?.groupValues?.get(1) ?: line.takeWhile { it == ' ' || it == '\t' }
            val body = parsed?.groupValues?.get(5) ?: line.drop(indent.length)
            val oldTaskMarker = parsed?.groupValues?.get(4).orEmpty()
            when (type) {
                MarkdownListType.BULLET -> indent + "- " + oldTaskMarker + body
                MarkdownListType.ORDERED -> {
                    val level = indent.length
                    orderedCounters.keys.removeAll { it > level }
                    val number = (orderedCounters[level] ?: 0) + 1
                    orderedCounters[level] = number
                    indent + number + ". " + oldTaskMarker + body
                }
                MarkdownListType.TASK -> indent + "- " + (oldTaskMarker.ifEmpty { "[ ] " }) + body
            }
        }
    }

    private val taskBoxPattern = Regex("^(\\s*)([-+*])(\\s+)\\[([ xX])\\](.*)$")

    /**
     * Flips the `[ ]` / `[x]` box whose bracket sits at [sourceOffset] (the checkbox glyph in the
     * live preview); null when the offset is not inside a task box. Selection stays in place —
     * the replacement is the same length.
     */
    fun toggleTaskBox(state: EditorState, sourceOffset: Int): EditorState? {
        if (sourceOffset !in state.text.indices) return null
        val start = lineStart(state.text, sourceOffset)
        val end = lineEnd(state.text, sourceOffset)
        val match = taskBoxPattern.matchEntire(state.text.substring(start, end)) ?: return null
        val bracket = start + match.groupValues[1].length + match.groupValues[2].length + match.groupValues[3].length
        if (sourceOffset !in bracket..bracket + 2) return null
        val next = if (state.text[bracket + 1] == ' ') 'x' else ' '
        return EditorState(state.text.replaceRange(bracket + 1, bracket + 2, next.toString()), state.selectionStart, state.selectionEnd)
    }

    /** Renumbers contiguous ordered sibling runs, keeping indentation, spacing, and item bodies. */
    fun renumberOrderedLists(text: String): String {
        val lines = text.split('\n')
        val fenced = MarkdownSourceStructure.codeBlockLines(text)
        val counters = mutableMapOf<Int, Int>()
        var priorIndent: Int? = null
        return lines.mapIndexed { index, line ->
            if (fenced.getOrElse(index) { false }) return@mapIndexed line
            val match = ordered.matchEntire(line)
            if (match == null) {
                if (line.isBlank()) {
                    counters.clear()
                    priorIndent = null
                } else {
                    val bullet = item.matchEntire(line)
                    if (bullet != null && !bullet.groupValues[2].first().isDigit()) {
                        val indent = bullet.groupValues[1].length
                        counters.keys.removeAll { it >= indent }
                        priorIndent = indent
                    }
                }
                line
            } else {
                val indent = match.groupValues[1].length
                val previousIndent = priorIndent
                when {
                    previousIndent == null -> counters.keys.removeAll { it >= indent }
                    indent > previousIndent -> counters.keys.removeAll { it >= indent }
                    indent < previousIndent -> counters.keys.removeAll { it > indent }
                }
                val number = (counters[indent] ?: 0) + 1
                counters[indent] = number
                priorIndent = indent
                "${match.groupValues[1]}$number${match.groupValues[2].last()}${match.groupValues[3]}${match.groupValues[4]}"
            }
        }.joinToString("\n")
    }

    private data class Parsed(val indent: Int, val token: String, val spacing: String)
    private fun previousItem(text: String, start: Int): Parsed? {
        if (start == 0) return null
        val end = start - 1
        val priorStart = lineStart(text, end)
        val match = item.matchEntire(text.substring(priorStart, end)) ?: return null
        return Parsed(match.groupValues[1].length, match.groupValues[2], match.groupValues[3])
    }
    private fun depthAt(lines: List<String>, index: Int, codeLines: BooleanArray): Int {
        val stack = mutableListOf<Int>()
        var depth = 0
        for (i in 0..index) {
            if (codeLines.getOrElse(i) { false }) continue
            val parsed = item.matchEntire(lines[i]) ?: continue
            val indent = parsed.groupValues[1].length
            while (stack.isNotEmpty() && stack.last() >= indent) stack.removeAt(stack.lastIndex)
            depth = stack.size + 1
            stack += indent
        }
        return depth.coerceAtLeast(1)
    }
    private fun mapSelectedLines(state: EditorState, transform: (List<String>, Int) -> String): EditorState {
        val lines = state.text.split('\n').toMutableList()
        val starts = IntArray(lines.size)
        for (i in 1 until lines.size) starts[i] = starts[i - 1] + lines[i - 1].length + 1
        val low = minOf(state.selectionStart, state.selectionEnd)
        val high = maxOf(state.selectionStart, state.selectionEnd)
        val first = starts.indices.lastOrNull { starts[it] <= low } ?: 0
        val last = starts.indices.lastOrNull { starts[it] <= high } ?: first
        val deltas = IntArray(lines.size)
        for (i in first..last) {
            val oldLength = lines[i].length
            lines[i] = transform(lines, i)
            deltas[i] = lines[i].length - oldLength
        }
        val newText = lines.joinToString("\n")
        fun map(position: Int): Int {
            val line = starts.indices.lastOrNull { starts[it] <= position } ?: 0
            val delta = deltas.take(line).sum()
            val local = (position - starts[line] + deltas[line]).coerceIn(0, lines[line].length)
            return (starts[line] + delta + local).coerceIn(0, newText.length)
        }
        return EditorState(newText, map(state.selectionStart), map(state.selectionEnd))
    }
    private fun lineStart(text: String, position: Int): Int = if (position == 0) 0 else text.lastIndexOf('\n', position - 1) + 1
    private fun lineEnd(text: String, position: Int): Int = text.indexOf('\n', position).let { if (it < 0) text.length else it }
    private fun replace(state: EditorState, start: Int, end: Int, replacement: String, cursor: Int = start + replacement.length): EditorState =
        EditorState(state.text.replaceRange(start, end, replacement), cursor.coerceIn(0, state.text.length - (end - start) + replacement.length))
}

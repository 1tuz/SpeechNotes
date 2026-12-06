package com.example.speechnotes.markdown

/**
 * Pure formatting commands on [EditorState] for the editor toolbar: inline markers that toggle,
 * heading cycling, quotes, and list types with a toggle-off. Safe to call from Compose or tests.
 */
internal object MarkdownInlineStyles {

    /**
     * Toggles [marker] around the selection: wraps it when it is not wrapped yet, strips the
     * flanking markers when it is. A collapsed caret unwraps the span wrapped around it, or
     * inserts an empty pair to type into.
     */
    fun toggleInline(text: String, selectionStart: Int, selectionEnd: Int, marker: String): EditorState {
        val from = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val to = maxOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        if (from != to) {
            val head = from - marker.length
            val tail = to + marker.length
            if (head >= 0 && tail <= text.length && text.startsWith(marker, head) && text.startsWith(marker, to)) {
                val updated = text.removeRange(to, tail).removeRange(head, from)
                return EditorState(updated, head, to - marker.length)
            }
            // The selection grabbed the markers too, e.g. after a double tap on the rendered word.
            if (to - from >= 2 * marker.length && text.startsWith(marker, from) && text.startsWith(marker, to - marker.length)) {
                val updated = text.removeRange(to - marker.length, to).removeRange(from, from + marker.length)
                return EditorState(updated, from, to - 2 * marker.length)
            }
            val updated = text.substring(0, from) + marker + text.substring(from, to) + marker + text.substring(to)
            return EditorState(updated, from + marker.length, to + marker.length)
        }
        val opening = openingBefore(text, from, marker)
        val closing = closingAfter(text, from, marker)
        if (opening != null && closing != null) {
            val content = text.substring(opening.last + 1, closing.first)
            if (content.isNotBlank() && !content.contains(marker) && !content.contains('\n')) {
                val updated = text.removeRange(closing.first, closing.last + 1).removeRange(opening.first, opening.last + 1)
                return EditorState(updated, from - marker.length)
            }
        }
        val updated = text.substring(0, from) + marker + marker + text.substring(from)
        return EditorState(updated, from + marker.length)
    }

    /** Cycles the caret line plain -> `# ` -> `## ` -> `### ` -> plain, keeping the caret on the text. */
    fun cycleHeading(state: EditorState): EditorState = transformLine(state) { line ->
        val match = headingPrefix.matchEntire(line)
        val body = match?.groupValues?.get(2).orEmpty()
        when (match?.groupValues?.get(1)?.length) {
            null -> "# $line"
            1 -> "## $body"
            2 -> "### $body"
            else -> body
        }
    }

    /** Toggles `> ` on the caret line. */
    fun toggleQuote(state: EditorState): EditorState = transformLine(state) { line ->
        quotePrefix.matchEntire(line)?.groupValues?.get(2) ?: "> $line"
    }

    /**
     * Sets the selected lines' list type via [MarkdownListEditor.changeType] (converting between
     * types); pressing the type the lines already have strips their markers instead.
     */
    fun toggleList(state: EditorState, type: MarkdownListType): EditorState {
        val fenced = MarkdownSourceStructure.codeBlockLines(state.text)
        val lines = state.text.split('\n')
        val low = minOf(state.selectionStart, state.selectionEnd)
        val high = maxOf(state.selectionStart, state.selectionEnd)
        val first = lineIndexAt(lines, low)
        val last = lineIndexAt(lines, high)
        val alreadyTyped = (first..last).all { index ->
            fenced.getOrElse(index) { false } || hasListMarker(lines[index], type)
        }
        if (!alreadyTyped) return MarkdownListEditor.changeType(state, type)
        return mapSelectedLines(state) { current, index ->
            if (fenced.getOrElse(index) { false }) current[index] else stripListMarker(current[index])
        }
    }

    /** Rewrites the caret line and shifts the selection by the length change of that line. */
    private fun transformLine(state: EditorState, transform: (String) -> String): EditorState {
        val caret = minOf(state.selectionStart, state.selectionEnd)
        val start = lineStart(state.text, caret)
        val end = lineEnd(state.text, caret)
        val line = state.text.substring(start, end)
        val updatedLine = transform(line)
        val delta = updatedLine.length - line.length
        fun map(position: Int): Int = (position + delta).coerceIn(start, start + updatedLine.length)
        return EditorState(state.text.replaceRange(start, end, updatedLine), map(state.selectionStart), map(state.selectionEnd))
    }

    private fun lineStart(text: String, position: Int): Int = if (position == 0) 0 else text.lastIndexOf('\n', position - 1) + 1
    private fun lineEnd(text: String, position: Int): Int = text.indexOf('\n', position).let { if (it < 0) text.length else it }

    private fun openingBefore(text: String, at: Int, marker: String): IntRange? {
        for (candidate in (at - marker.length) downTo 0) {
            if (text.startsWith(marker, candidate) && !partOfLongerRun(text, candidate, marker)) {
                return candidate until (candidate + marker.length)
            }
        }
        return null
    }

    private fun closingAfter(text: String, at: Int, marker: String): IntRange? {
        for (candidate in at..(text.length - marker.length)) {
            if (text.startsWith(marker, candidate) && !partOfLongerRun(text, candidate, marker)) {
                return candidate until (candidate + marker.length)
            }
        }
        return null
    }

    /** A delimiter glued to the same character belongs to a longer run (`*` inside `**`). */
    private fun partOfLongerRun(text: String, candidate: Int, marker: String): Boolean {
        val edge = marker.first()
        return (candidate > 0 && text[candidate - 1] == edge) ||
            (candidate + marker.length < text.length && text[candidate + marker.length] == edge)
    }

    /** Line-range transform mirroring the selection mapping of [MarkdownListEditor]. */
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

    private fun lineIndexAt(lines: List<String>, position: Int): Int {
        var start = 0
        var index = 0
        var found = 0
        for (line in lines) {
            if (start <= position) found = index
            start += line.length + 1
            index += 1
        }
        return found
    }

    private val headingPrefix = Regex("^(#{1,3})[ \\t]+(.*)$")
    private val quotePrefix = Regex("^( {0,3}> ?)(.*)$")
    private val listItem = Regex("^( *)([-+*]|[0-9]{1,9}[.)])( +)(\\[[ xX]] +)?(.*)$")

    private fun hasListMarker(line: String, type: MarkdownListType): Boolean {
        val match = listItem.matchEntire(line) ?: return false
        val marker = match.groupValues[2]
        val task = match.groupValues[4]
        return when (type) {
            MarkdownListType.BULLET -> !marker.first().isDigit() && task.isEmpty()
            MarkdownListType.ORDERED -> marker.first().isDigit()
            MarkdownListType.TASK -> task.isNotEmpty()
        }
    }

    private fun stripListMarker(line: String): String {
        val match = listItem.matchEntire(line) ?: return line
        return match.groupValues[1] + match.groupValues[5]
    }
}

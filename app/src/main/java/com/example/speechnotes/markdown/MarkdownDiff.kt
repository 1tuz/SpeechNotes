package com.example.speechnotes.markdown

/**
 * Structural visual diff between the original note and a proposed edit. Both sides are parsed
 * into Markdown blocks (headings, list and task items, quotes, paragraphs), blocks are aligned
 * by their content with an LCS, and every aligned pair is refined with the shared word-level
 * [com.example.speechnotes.ai.TextDiff]. A block whose marker changed (e.g. `1. First task`
 * becoming `- [ ] First task`) renders as a marker replacement while the unchanged item body
 * stays normal — never as a whole-line delete-plus-add. Deleted blocks stay at their semantic
 * position in the sequence.
 *
 * The plan is pure; the renderer lives in the ui package. Markdown remains the storage format.
 */
enum class MarkdownDiffKind { SAME, ADDED, REMOVED }

/** A run of body text with its visual diff role. */
data class MarkdownDiffSegment(val text: String, val kind: MarkdownDiffKind)

/**
 * One rendered diff line. [marker] is the block's rendered prefix (`# `, `## `, `● `, `1. `,
 * `☐ `, `☑ `, `> `) or null for a plain paragraph; [markerKind] is REMOVED/ADDED when the block
 * itself or its marker type changed; blank blocks render as spacing only.
 */
data class MarkdownDiffLine(
    val indent: String,
    val marker: String?,
    val markerKind: MarkdownDiffKind,
    val headingLevel: Int,
    val segments: List<MarkdownDiffSegment>,
    /** The previous marker when the block's type changed (`1.` → `☐`); rendered struck-through. */
    val removedMarker: String? = null,
    val blank: Boolean = false,
) {
    val changed: Boolean
        get() = markerKind != MarkdownDiffKind.SAME || segments.any { it.kind != MarkdownDiffKind.SAME }
}

object MarkdownDiff {
    /** Blocks above this count skip the O(N·M) alignment and render as one coarse replacement. */
    private const val MAX_ALIGNED_BLOCKS = 1200

    fun lines(original: String, result: String): List<MarkdownDiffLine> {
        if (original == result) {
            return parse(original).map { sameLine(it) }
        }
        val originalBlocks = parse(original)
        val resultBlocks = parse(result)
        if (originalBlocks.size > MAX_ALIGNED_BLOCKS || resultBlocks.size > MAX_ALIGNED_BLOCKS) {
            return listOf(replacementLine(originalBlocks, resultBlocks))
        }
        val originalKeys = originalBlocks.map(::matchKey)
        val resultKeys = resultBlocks.map(::matchKey)
        val matches = lcsMatches(originalKeys, resultKeys)

        val lines = mutableListOf<MarkdownDiffLine>()
        var originalIndex = 0
        var resultIndex = 0
        fun emitGap(untilOriginal: Int, untilResult: Int) {
            val deletedBlocks = (originalIndex until untilOriginal).map { originalBlocks[it] }
            val addedBlocks = (resultIndex until untilResult).map { resultBlocks[it] }
            val deleted = deletedBlocks.map(::removedLine)
            val added = addedBlocks.map(::addedLine)
            when {
                deleted.isEmpty() -> added.forEach { lines.add(it) }
                added.isEmpty() -> deleted.forEach { lines.add(it) }
                // One removed block against one added block of the same family (a heading, a list
                // item, a paragraph) is an in-place edit: render the exact word-level change.
                deletedBlocks.size == 1 && addedBlocks.size == 1 &&
                    !deletedBlocks[0].blank && !addedBlocks[0].blank &&
                    deletedBlocks[0].kindSignal() == addedBlocks[0].kindSignal() ->
                    lines += alignedLine(deletedBlocks[0], addedBlocks[0])
                else -> {
                    deleted.forEach { lines.add(it) }
                    added.forEach { lines.add(it) }
                }
            }
        }
        for ((i, j) in matches) {
            emitGap(i, j)
            lines += alignedLine(originalBlocks[i], resultBlocks[j])
            originalIndex = i + 1
            resultIndex = j + 1
        }
        emitGap(originalBlocks.size, resultBlocks.size)
        return collapseBlankLines(lines)
    }

    // ---- Block parsing ----

    private enum class BlockKind { HEADING, BULLET, ORDERED, TASK, QUOTE, PARAGRAPH, VERBATIM, BLANK }

    private data class Block(
        val kind: BlockKind,
        val indent: String,
        val marker: String,
        val body: String,
        val checked: Boolean = false,
        val headingLevel: Int = 0,
        val blank: Boolean = false,
    )

    private val headingPattern = Regex("^(#{1,6})([ \\t]+)(.*)$")
    private val taskPattern = Regex("^(\\s*)(?:[-+*]|[0-9]{1,9}[.)])(\\s+)\\[([ xX])\\]\\s*(.*)$")
    private val bulletPattern = Regex("^(\\s*)([-+*])(\\s+)(.*)$")
    private val orderedPattern = Regex("^(\\s*)([0-9]{1,9}[.)])(\\s+)(.*)$")
    private val quotePattern = Regex("^ {0,3}>(\\s?)(.*)$")
    private val fenceOpeningPattern = Regex("^[ \\t]*(`{3,}|~{3,})[ \\t]*$")

    private fun parse(text: String): List<Block> {
        var insideFence = false
        return text.replace("\r\n", "\n").split('\n').map { line ->
            if (insideFence) {
                // Fenced content stays verbatim: no diff highlights inside code blocks.
                if (fenceOpeningPattern.matchEntire(line) != null) insideFence = false
                return@map Block(BlockKind.VERBATIM, "", "", line)
            }
            if (fenceOpeningPattern.matchEntire(line) != null) {
                insideFence = true
                return@map Block(BlockKind.VERBATIM, "", "", line)
            }
            when {
                line.isBlank() -> Block(BlockKind.BLANK, "", "", "", blank = true)
                else -> {
                    val heading = headingPattern.matchEntire(line)
                    val task = if (heading == null) taskPattern.matchEntire(line) else null
                    val bullet = if (heading == null && task == null) bulletPattern.matchEntire(line) else null
                    val ordered = if (heading == null && task == null && bullet == null) orderedPattern.matchEntire(line) else null
                    val quote = if (heading == null && task == null && bullet == null && ordered == null) quotePattern.matchEntire(line) else null
                    when {
                        heading != null -> Block(
                            BlockKind.HEADING, "", "${heading.groupValues[1]} ", heading.groupValues[3],
                            headingLevel = heading.groupValues[1].length,
                        )
                        task != null -> Block(
                            BlockKind.TASK, task.groupValues[1], if (task.groupValues[3] == "x") "☑ " else "☐ ",
                            task.groupValues[4], checked = task.groupValues[3] == "x",
                        )
                        bullet != null -> Block(BlockKind.BULLET, bullet.groupValues[1], "● ", bullet.groupValues[4])
                        ordered != null -> Block(
                            BlockKind.ORDERED, ordered.groupValues[1],
                            "${ordered.groupValues[2].dropLast(1)}. ", ordered.groupValues[4],
                        )
                        quote != null -> Block(BlockKind.QUOTE, "", "> ", quote.groupValues[2])
                        else -> Block(BlockKind.PARAGRAPH, "", "", line)
                    }
                }
            }
        }
    }

    /** Blocks match for alignment by content alone, so a marker-only change stays one aligned pair. */
    private fun matchKey(block: Block): String = when {
        block.blank -> "\u0000"
        else -> "${block.kindSignal()}|${block.body.trim().lowercase()}"
    }

    /** Family key: heading levels, list kinds and task states compare as one family, so a level
     * or marker change aligns into one pair instead of a delete-plus-add of the whole block. */
    private fun Block.kindSignal(): String = when (kind) {
        BlockKind.HEADING -> "h"
        BlockKind.TASK, BlockKind.BULLET, BlockKind.ORDERED -> "list"
        BlockKind.QUOTE -> "q"
        BlockKind.PARAGRAPH, BlockKind.VERBATIM -> "p"
        BlockKind.BLANK -> "b"
    }

    // ---- Line construction ----

    private fun sameLine(block: Block): MarkdownDiffLine = lineOf(block, MarkdownDiffKind.SAME, block.body)

    private fun addedLine(block: Block): MarkdownDiffLine =
        lineOf(block, MarkdownDiffKind.ADDED, block.body)

    private fun removedLine(block: Block): MarkdownDiffLine =
        lineOf(block, MarkdownDiffKind.REMOVED, block.body)

    private fun lineOf(block: Block, kind: MarkdownDiffKind, body: String): MarkdownDiffLine {
        val segments = if (body.isEmpty()) emptyList() else listOf(MarkdownDiffSegment(body, kind))
        return MarkdownDiffLine(
            indent = block.indent,
            marker = block.marker.takeUnless { block.marker.isEmpty() },
            markerKind = kind,
            headingLevel = block.headingLevel,
            segments = segments,
            blank = block.blank,
        )
    }

    /** A matched pair whose marker or body changed renders exactly that change in place. */
    private fun alignedLine(original: Block, result: Block): MarkdownDiffLine {
        // Ordered renumbering (3. → 2. after an item was deleted) is bookkeeping, not a visible
        // marker change: the new number renders without a struck old marker.
        val renumberedOnly = original.kind == BlockKind.ORDERED && result.kind == BlockKind.ORDERED &&
            original.body == result.body
        val markerChanged = (original.marker != result.marker || original.kind != result.kind) && !renumberedOnly
        val segments = com.example.speechnotes.ai.TextDiff.spans(original.body, result.body).map { span ->
            MarkdownDiffSegment(
                span.text,
                when (span.kind) {
                    com.example.speechnotes.ai.DiffKind.INSERTION -> MarkdownDiffKind.ADDED
                    com.example.speechnotes.ai.DiffKind.DELETION -> MarkdownDiffKind.REMOVED
                    com.example.speechnotes.ai.DiffKind.UNCHANGED -> MarkdownDiffKind.SAME
                },
            )
        }
        return MarkdownDiffLine(
            indent = result.indent,
            marker = result.marker.takeUnless { it.isEmpty() },
            markerKind = if (markerChanged) MarkdownDiffKind.ADDED else MarkdownDiffKind.SAME,
            headingLevel = result.headingLevel,
            segments = segments,
            removedMarker = if (markerChanged) original.marker else null,
        )
    }

    /** Fallback for enormous notes: the whole old text is removed, the new one added. */
    private fun replacementLine(originalBlocks: List<Block>, resultBlocks: List<Block>): MarkdownDiffLine {
        val oldText = originalBlocks.joinToString("\n") { it.marker + it.body }
        val newText = resultBlocks.joinToString("\n") { it.marker + it.body }
        return MarkdownDiffLine(
            "", null, MarkdownDiffKind.SAME, 0,
            listOf(
                MarkdownDiffSegment(oldText, MarkdownDiffKind.REMOVED),
                MarkdownDiffSegment("\n\n", MarkdownDiffKind.SAME),
                MarkdownDiffSegment(newText, MarkdownDiffKind.ADDED),
            ),
        )
    }

    /** Blank lines carry no styling; consecutive blanks collapse into one spacing line. */
    private fun collapseBlankLines(lines: List<MarkdownDiffLine>): List<MarkdownDiffLine> {
        val result = mutableListOf<MarkdownDiffLine>()
        for (line in lines) {
            if (line.blank && result.lastOrNull()?.blank == true) continue
            result += line
        }
        return result
    }

    // ---- Alignment ----

    /** Iterative LCS over block keys; blocks are bounded, so a plain table is fine here. */
    private fun <T> lcsMatches(a: List<T>, b: List<T>): List<Pair<Int, Int>> {
        val table = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) {
            for (j in b.indices.reversed()) {
                table[i][j] = if (a[i] == b[j]) table[i + 1][j + 1] + 1 else maxOf(table[i + 1][j], table[i][j + 1])
            }
        }
        val matches = mutableListOf<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] -> {
                    matches += i to j
                    i++
                    j++
                }
                table[i + 1][j] >= table[i][j + 1] -> i++
                else -> j++
            }
        }
        return matches
    }
}

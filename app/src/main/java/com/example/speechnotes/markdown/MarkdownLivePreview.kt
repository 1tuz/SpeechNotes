package com.example.speechnotes.markdown

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration

/** Kinds of style ranges produced by the live preview planner. */
internal enum class LiveSpanKind {
    HEADING_1, HEADING_2, HEADING_3, BOLD, ITALIC, STRIKETHROUGH, CODE, LINK_TEXT,
    LIST_BULLET, LIST_ORDERED, LIST_TASK, QUOTE, CODE_BLOCK,
}

/** Style range on the source text; [end] is exclusive. */
internal data class LiveSpan(val start: Int, val end: Int, val kind: LiveSpanKind)

/** A task checkbox the display replaces with one glyph; [start] points at the source `[`. */
internal data class TaskGlyph(val start: Int, val checked: Boolean)

/**
 * Result of planning the live preview for one (source, selection) pair. [styles] may overlap (bold
 * inside a heading); [hidden] source ranges are removed from the displayed text and are disjoint and
 * sorted; [bullets] holds the source index of every `-` / `+` / `*` list marker shown as `●`;
 * [taskGlyphs] names the hidden `[ ]` / `[x]` boxes shown as ☐ / ☑.
 */
internal data class LivePreviewPlan(
    val styles: List<LiveSpan>,
    val hidden: List<IntRange>,
    val bullets: List<Int>,
    val taskGlyphs: List<TaskGlyph> = emptyList(),
)

/** Pure planner entry point without memoisation; see [MarkdownLivePreviewPlanner] for the cached path. */
internal fun planLivePreview(source: String, selectionStart: Int, selectionEnd: Int): LivePreviewPlan =
    MarkdownLivePreviewPlanner().plan(source, selectionStart, selectionEnd)

private const val BULLET_CHARACTER = '●'
private const val TASK_OPEN_BOX = '☐'
private const val TASK_CHECKED_BOX = '☑'
private const val MAX_CACHED_LINES = 512

/**
 * Plans the live preview for a source text. Per-line analysis (spans, reveal groups, bullets, fence
 * signature) is memoised by line text in an LRU map, so cursor moves only re-evaluate the reveal
 * decision per line; no parser pass over the whole document is needed. With `revealMarkup = false`
 * nothing is revealed: the plan describes the fully rendered text (reading mode).
 */
internal class MarkdownLivePreviewPlanner {
    private val lineCache = object : LinkedHashMap<String, LineAnalysis>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LineAnalysis>): Boolean =
            size > MAX_CACHED_LINES
    }

    /** Delimiter ranges of the markup groups the last [plan] call left visible (faded by the caller). */
    var lastRevealedMarkup: List<IntRange> = emptyList()
        private set

    fun plan(source: String, selectionStart: Int, selectionEnd: Int, revealMarkup: Boolean = true): LivePreviewPlan {
        val styles = mutableListOf<LiveSpan>()
        val hidden = mutableListOf<IntRange>()
        val bullets = mutableListOf<Int>()
        val glyphs = mutableListOf<TaskGlyph>()
        val revealed = mutableListOf<IntRange>()
        val from = minOf(selectionStart, selectionEnd).coerceIn(0, source.length)
        val to = maxOf(selectionStart, selectionEnd).coerceIn(0, source.length)
        val collapsed = from == to
        var fence: Fence? = null
        var lineStart = 0
        while (lineStart <= source.length) {
            val newline = source.indexOf('\n', lineStart).let { if (it < 0) source.length else it }
            val end = if (newline > lineStart && source[newline - 1] == '\r') newline - 1 else newline
            val line = source.substring(lineStart, end)
            val analysis = lineCache.getOrPut(line) { analyzeLine(line) }
            val signature = analysis.fence
            if (fence != null || signature != null) {
                if (end > lineStart) styles += LiveSpan(lineStart, end, LiveSpanKind.CODE_BLOCK)
                if (fence == null) {
                    fence = Fence(signature!!.character, signature.length)
                } else if (signature != null && signature.character == fence.character &&
                    signature.length >= fence.length && signature.blankTail
                ) {
                    fence = null
                }
            } else {
                emitLine(analysis, lineStart, collapsed, revealMarkup, from, to, styles, hidden, bullets, glyphs, revealed)
            }
            if (newline == source.length) break
            lineStart = newline + 1
        }
        lastRevealedMarkup = revealed
        // Groups are collected per pattern, not left to right; the display walk needs source order.
        return LivePreviewPlan(styles, hidden.sortedBy { it.first }, bullets, glyphs)
    }

    private fun emitLine(
        analysis: LineAnalysis,
        lineStart: Int,
        collapsed: Boolean,
        revealMarkup: Boolean,
        selectionFrom: Int,
        selectionTo: Int,
        styles: MutableList<LiveSpan>,
        hidden: MutableList<IntRange>,
        bullets: MutableList<Int>,
        glyphs: MutableList<TaskGlyph>,
        revealed: MutableList<IntRange>,
    ) {
        for (span in analysis.styles) styles += LiveSpan(lineStart + span.start, lineStart + span.end, span.kind)
        for (bullet in analysis.bullets) bullets += lineStart + bullet
        for (group in analysis.groups) {
            val revealStart = lineStart + group.revealStart
            val revealEnd = lineStart + group.revealEnd
            val isRevealed = revealMarkup && if (collapsed) {
                if (group.revealAtLineEdges) revealStart <= selectionFrom && selectionFrom <= revealEnd
                else revealStart < selectionFrom && selectionFrom < revealEnd
            } else {
                selectionTo > revealStart && selectionFrom < revealEnd
            }
            // The checkbox group never reveals its raw marker: the box is always a real
            // M3 Checkbox rendered over the hidden range, so its state is tap-stable.
            if (group.glyph != null) {
                for (delimiter in group.delimiters) {
                    hidden += IntRange(lineStart + delimiter.first, lineStart + delimiter.last)
                }
                glyphs += TaskGlyph(lineStart + group.glyph.offset, group.glyph.checked)
                return
            }
            for (delimiter in group.delimiters) {
                if (isRevealed) revealed += IntRange(lineStart + delimiter.first, lineStart + delimiter.last)
                else hidden += IntRange(lineStart + delimiter.first, lineStart + delimiter.last)
            }
        }
    }

    private fun headingKind(level: Int): LiveSpanKind = when (level) {
        1 -> LiveSpanKind.HEADING_1
        2 -> LiveSpanKind.HEADING_2
        else -> LiveSpanKind.HEADING_3
    }

    private fun analyzeLine(line: String): LineAnalysis {
        val opening = fenceOpeningPattern.find(line)
        val signature = opening?.let {
            FenceSignature(
                it.groupValues[1].first(),
                it.groupValues[1].length,
                it.groupValues[2].all { character -> character == ' ' || character == '\t' },
            )
        }
        if (deepHeadingPattern.find(line) != null) {
            return LineAnalysis(signature, emptyList(), emptyList(), emptyList())
        }
        val styles = mutableListOf<LiveSpan>()
        val groups = mutableListOf<MarkupGroup>()
        val bullets = mutableListOf<Int>()
        val heading = headingPattern.matchEntire(line)
        val emptyHeading = emptyHeadingPattern.matchEntire(line)
        val quote = if (heading == null && emptyHeading == null) quotePattern.find(line) else null
        val list = if (heading == null && emptyHeading == null && quote == null) listPattern.find(line) else null
        when {
            heading != null -> {
                val hashes = heading.groups[1]!!.range
                val spaces = heading.groups[2]!!.range
                val content = heading.groups[3]!!.range
                if (content.last + 1 > content.first) {
                    styles += LiveSpan(content.first, content.last + 1, headingKind(hashes.count()))
                }
                groups += MarkupGroup(0, line.length, listOf(IntRange(hashes.first, spaces.last)), revealAtLineEdges = true)
                parseInline(line, content.first, content.last + 1, styles, groups)
            }
            emptyHeading != null -> {
                val markerStart = emptyHeading.value.indexOf('#')
                groups += MarkupGroup(0, line.length, listOf(IntRange(markerStart, line.length - 1)), revealAtLineEdges = true)
            }
            quote != null -> {
                val marker = quote.range.last
                styles += LiveSpan(marker, marker + 1, LiveSpanKind.QUOTE)
                parseInline(line, marker + 1, line.length, styles, groups)
            }
            list != null -> {
                val marker = list.groups[2]!!
                val spacing = list.groups[3]!!
                val task = list.groups[4]
                val markerStart = marker.range.first
                if (marker.value.first().isDigit()) {
                    styles += LiveSpan(markerStart, marker.range.last + 1, LiveSpanKind.LIST_ORDERED)
                } else if (task != null) {
                    // The `- [x]` head is hidden and shown as one ☐ / ☑ glyph; the cursor
                    // anywhere on the line reveals the raw source, keeping the box editable.
                    groups += MarkupGroup(
                        0,
                        line.length,
                        listOf(IntRange(markerStart, spacing.range.last), IntRange(task.range.first, task.range.first + 2)),
                        revealAtLineEdges = true,
                        glyph = Glyph(task.range.first, task.value[1] != ' '),
                    )
                } else {
                    styles += LiveSpan(markerStart, markerStart + 1, LiveSpanKind.LIST_BULLET)
                    bullets += markerStart
                }
                if (task != null) styles += LiveSpan(task.range.first, task.range.first + 3, LiveSpanKind.LIST_TASK)
                parseInline(line, (task ?: spacing).range.last + 1, line.length, styles, groups)
            }
            else -> parseInline(line, 0, line.length, styles, groups)
        }
        return LineAnalysis(signature, styles, groups, bullets)
    }

    private fun parseInline(
        line: String,
        from: Int,
        to: Int,
        styles: MutableList<LiveSpan>,
        groups: MutableList<MarkupGroup>,
    ) {
        if (from >= to) return
        val text = line.substring(from, to)
        val claimed = mutableListOf<IntRange>()
        fun overlaps(left: IntRange, right: IntRange): Boolean = left.first <= right.last && right.first <= left.last
        fun isFree(delimiters: List<IntRange>): Boolean =
            delimiters.none { delimiter -> claimed.any { overlaps(delimiter, it) } }
        fun accept(match: MatchResult, delimiters: List<IntRange>, contentStart: Int, contentEnd: Int, kinds: List<LiveSpanKind>) {
            for (kind in kinds) styles += LiveSpan(from + contentStart, from + contentEnd, kind)
            groups += MarkupGroup(
                from + match.range.first,
                from + match.range.last + 1,
                delimiters.map { IntRange(from + it.first, from + it.last) },
                revealAtLineEdges = false,
            )
            claimed += delimiters
        }

        for (match in inlineCodePattern.findAll(text)) {
            val opening = match.groups[1]!!.range
            val content = match.groups[2]!!.range
            val delimiters = listOf(IntRange(match.range.first, opening.last), IntRange(content.last + 1, match.range.last))
            if (!isFree(delimiters)) continue
            accept(match, delimiters, content.first, content.last + 1, listOf(LiveSpanKind.CODE))
            claimed += IntRange(match.range.first, match.range.last)
        }
        for (match in linkPattern.findAll(text)) {
            val label = match.groups[1]!!.range
            val delimiters = listOf(IntRange(match.range.first, match.range.first), IntRange(label.last + 1, match.range.last))
            if (!isFree(delimiters)) continue
            accept(match, delimiters, label.first, label.last + 1, listOf(LiveSpanKind.LINK_TEXT))
        }
        for (match in boldItalicPattern.findAll(text)) {
            val content = match.groups[1]!!.range
            val delimiters = listOf(IntRange(match.range.first, match.range.first + 2), IntRange(content.last + 1, content.last + 3))
            if (!isFree(delimiters)) continue
            accept(match, delimiters, content.first, content.last + 1, listOf(LiveSpanKind.BOLD, LiveSpanKind.ITALIC))
        }
        for (pattern in listOf(boldAsteriskPattern, boldUnderscorePattern)) {
            for (match in pattern.findAll(text)) {
                val content = match.groups[1]!!.range
                val delimiters = listOf(IntRange(match.range.first, match.range.first + 1), IntRange(content.last + 1, content.last + 2))
                if (!isFree(delimiters)) continue
                accept(match, delimiters, content.first, content.last + 1, listOf(LiveSpanKind.BOLD))
            }
        }
        for (pattern in listOf(italicAsteriskPattern, italicUnderscorePattern)) {
            for (match in pattern.findAll(text)) {
                val content = match.groups[1]!!.range
                val delimiters = listOf(IntRange(match.range.first, match.range.first), IntRange(content.last + 1, content.last + 1))
                if (!isFree(delimiters)) continue
                accept(match, delimiters, content.first, content.last + 1, listOf(LiveSpanKind.ITALIC))
            }
        }
        for (match in strikethroughPattern.findAll(text)) {
            val content = match.groups[1]!!.range
            val delimiters = listOf(IntRange(match.range.first, match.range.first + 1), IntRange(content.last + 1, content.last + 2))
            if (!isFree(delimiters)) continue
            accept(match, delimiters, content.first, content.last + 1, listOf(LiveSpanKind.STRIKETHROUGH))
        }
    }

    private class LineAnalysis(
        val fence: FenceSignature?,
        val styles: List<LiveSpan>,
        val groups: List<MarkupGroup>,
        val bullets: List<Int>,
    )

    private class MarkupGroup(
        val revealStart: Int,
        val revealEnd: Int,
        val delimiters: List<IntRange>,
        val revealAtLineEdges: Boolean,
        val glyph: Glyph? = null,
    )

    /** One hidden task box rendered as a single checkbox glyph at [offset]. */
    private class Glyph(val offset: Int, val checked: Boolean)

    private class FenceSignature(val character: Char, val length: Int, val blankTail: Boolean)
    private data class Fence(val character: Char, val length: Int)

    private companion object {
        val headingPattern = Regex("^ {0,3}(#{1,3})([ \\t]+)(.*)$")
        val emptyHeadingPattern = Regex("^ {0,3}#{1,3}[ \\t]*$")
        val deepHeadingPattern = Regex("^ {0,3}#{4,}")
        val quotePattern = Regex("^ {0,3}>")
        val listPattern = Regex("^([ \\t]*)([-+*]|[0-9]{1,9}[.)])([ \\t]+)(\\[[ xX]]([ \\t]+))?")
        val fenceOpeningPattern = Regex("^[ \\t]*(`{3,}|~{3,})(.*)$")
        val inlineCodePattern = Regex("(`+)([^`\\n]+)\\1")
        val linkPattern = Regex("\\[([^\\]\\n]+)\\]\\(([^)\\s]+)(?:\\s+[^)]*)?\\)")
        val boldItalicPattern = Regex("\\*\\*\\*(?=\\S)(.+?\\S)\\*\\*\\*")
        val boldAsteriskPattern = Regex("\\*\\*(?=\\S)(.*?\\S)\\*\\*")
        val boldUnderscorePattern = Regex("(?<![\\w_])__(?=\\S)(.*?\\S)__(?![\\w_])")
        val italicAsteriskPattern = Regex("(?<![\\w*])\\*(?!\\s)([^*\\n]+?)(?<!\\s)\\*(?![\\w*])")
        val italicUnderscorePattern = Regex("(?<![\\w_])_(?!\\s)([^_\\n]+?)(?<!\\s)_(?![\\w_])")
        val strikethroughPattern = Regex("~~(?=\\S)(.+?\\S)~~")
    }
}

/** Theme styles used by the live preview editor. */
internal data class MarkdownLivePreviewPalette(
    val heading1: SpanStyle,
    val heading2: SpanStyle,
    val heading3: SpanStyle,
    val bold: SpanStyle,
    val italic: SpanStyle,
    val strikethrough: SpanStyle,
    val code: SpanStyle,
    val link: SpanStyle,
    val marker: SpanStyle,
    val revealedMarkup: SpanStyle,
    val codeBlock: SpanStyle,
)

/**
 * Renders Markdown in place: markup characters near the cursor stay visible (faded), everything else
 * is hidden from the displayed text while the underlying text remains the canonical source.
 */
internal class MarkdownLivePreviewTransformation(
    private val selectionStart: Int,
    private val selectionEnd: Int,
    private val palette: MarkdownLivePreviewPalette,
    private val planner: MarkdownLivePreviewPlanner,
    private val revealMarkup: Boolean = true,
    private val entitySpans: List<Pair<IntRange, SpanStyle>> = emptyList(),
) : VisualTransformation {
    private var cachedSource: String? = null
    private var cachedSelectionStart: Int = Int.MIN_VALUE
    private var cachedSelectionEnd: Int = Int.MIN_VALUE
    private var cachedRevealMarkup = true
    private var cachedEntities: List<Pair<IntRange, SpanStyle>> = emptyList()
    private var cachedResult: TransformedText? = null

    override fun filter(text: AnnotatedString): TransformedText {
        val source = text.text
        val cached = cachedResult
        if (cached != null && cachedSource == source && cachedRevealMarkup == revealMarkup &&
            cachedSelectionStart == selectionStart && cachedSelectionEnd == selectionEnd &&
            cachedEntities == entitySpans
        ) {
            return cached
        }
        val plan = planner.plan(source, selectionStart, selectionEnd, revealMarkup)
        val revealedMarkup = planner.lastRevealedMarkup
        val hidden = plan.hidden
        val bullets = plan.bullets.toHashSet()
        val glyphByStart = plan.taskGlyphs.associateBy { it.start }
        val display = StringBuilder(source.length)
        val originalToTransformed = IntArray(source.length + 1)
        val transformedToOriginal = mutableListOf<Int>()
        var hiddenIndex = 0
        var offset = 0
        while (offset < source.length) {
            if (hiddenIndex < hidden.size && offset > hidden[hiddenIndex].last) {
                hiddenIndex++
                continue
            }
            if (hiddenIndex < hidden.size && offset >= hidden[hiddenIndex].first) {
                val range = hidden[hiddenIndex]
                val glyph = glyphByStart[range.first]
                if (glyph != null) {
                    // One display character stands in for the whole hidden task box.
                    transformedToOriginal += range.first
                    display.append(if (glyph.checked) TASK_CHECKED_BOX else TASK_OPEN_BOX)
                    originalToTransformed[range.first] = display.length - 1
                    for (inside in range.first + 1..range.last) originalToTransformed[inside] = display.length
                    offset = range.last + 1
                    hiddenIndex++
                    continue
                }
                val gap = display.length
                while (offset <= range.last) {
                    originalToTransformed[offset] = gap
                    offset++
                }
                hiddenIndex++
                continue
            }
            originalToTransformed[offset] = display.length
            transformedToOriginal += offset
            display.append(if (offset in bullets) BULLET_CHARACTER else source[offset])
            offset++
        }
        originalToTransformed[source.length] = display.length
        transformedToOriginal += source.length

        val annotated = buildAnnotatedString {
            append(display.toString())
            for (span in plan.styles) {
                val start = originalToTransformed[span.start.coerceIn(0, source.length)]
                val end = originalToTransformed[span.end.coerceIn(0, source.length)]
                if (end > start) addStyle(spanStyleFor(span.kind), start, end)
            }
            for (range in revealedMarkup) {
                val start = originalToTransformed[range.first.coerceIn(0, source.length)]
                val end = originalToTransformed[(range.last + 1).coerceIn(0, source.length)]
                if (end > start) addStyle(palette.revealedMarkup, start, end)
            }
            // Recognized entities sit on the visible text only: hidden markup collapses offsets.
            for ((range, style) in entitySpans) {
                val start = originalToTransformed[range.first.coerceIn(0, source.length)]
                val end = originalToTransformed[(range.last + 1).coerceIn(0, source.length)]
                if (end > start) addStyle(style, start, end)
            }
        }
        val result = TransformedText(
            annotated,
            LivePreviewOffsetMapping(originalToTransformed, transformedToOriginal.toIntArray()),
        )
        cachedSource = source
        cachedSelectionStart = selectionStart
        cachedSelectionEnd = selectionEnd
        cachedRevealMarkup = revealMarkup
        cachedEntities = entitySpans
        cachedResult = result
        return result
    }

    private fun spanStyleFor(kind: LiveSpanKind): SpanStyle = when (kind) {
        LiveSpanKind.HEADING_1 -> palette.heading1
        LiveSpanKind.HEADING_2 -> palette.heading2
        LiveSpanKind.HEADING_3 -> palette.heading3
        LiveSpanKind.BOLD -> palette.bold
        LiveSpanKind.ITALIC -> palette.italic
        LiveSpanKind.STRIKETHROUGH -> palette.strikethrough
        LiveSpanKind.CODE -> palette.code
        LiveSpanKind.LINK_TEXT -> palette.link
        LiveSpanKind.LIST_BULLET, LiveSpanKind.LIST_ORDERED, LiveSpanKind.LIST_TASK, LiveSpanKind.QUOTE -> palette.marker
        LiveSpanKind.CODE_BLOCK -> palette.codeBlock
    }
}

private class LivePreviewOffsetMapping(
    private val originalToTransformed: IntArray,
    private val transformedToOriginal: IntArray,
) : OffsetMapping {
    override fun originalToTransformed(offset: Int): Int =
        originalToTransformed[offset.coerceIn(0, originalToTransformed.lastIndex)]

    override fun transformedToOriginal(offset: Int): Int =
        transformedToOriginal[offset.coerceIn(0, transformedToOriginal.lastIndex)]
}

@Composable
internal fun rememberMarkdownLivePreviewPlanner(): MarkdownLivePreviewPlanner =
    remember { MarkdownLivePreviewPlanner() }

/** `revealMarkup = false` renders everything, e.g. while the field is not focused. */
@Composable
internal fun rememberMarkdownLivePreviewTransformation(
    planner: MarkdownLivePreviewPlanner,
    selection: TextRange,
    revealMarkup: Boolean = true,
    entitySpans: List<Pair<IntRange, SpanStyle>> = emptyList(),
): MarkdownLivePreviewTransformation {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val palette = MarkdownLivePreviewPalette(
        heading1 = typography.headlineSmall.toSpanStyle().copy(fontWeight = FontWeight.Bold, color = colors.primary),
        heading2 = typography.titleLarge.toSpanStyle().copy(fontWeight = FontWeight.Bold, color = colors.primary),
        heading3 = typography.bodyLarge.toSpanStyle().copy(fontWeight = FontWeight.Bold, color = colors.primary),
        bold = SpanStyle(fontWeight = FontWeight.Bold),
        italic = SpanStyle(fontStyle = FontStyle.Italic),
        strikethrough = SpanStyle(textDecoration = TextDecoration.LineThrough),
        code = SpanStyle(fontFamily = FontFamily.Monospace, color = colors.onTertiaryContainer, background = colors.tertiaryContainer),
        link = SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline),
        marker = SpanStyle(color = colors.onSurfaceVariant),
        revealedMarkup = SpanStyle(color = colors.onSurfaceVariant.copy(alpha = 0.45f)),
        codeBlock = SpanStyle(fontFamily = FontFamily.Monospace, background = colors.surfaceContainerHigh),
    )
    return remember(planner, selection, palette, revealMarkup, entitySpans) {
        MarkdownLivePreviewTransformation(selection.start, selection.end, palette, planner, revealMarkup, entitySpans)
    }
}

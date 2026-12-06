package com.example.speechnotes.markdown

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration

/** Theme colors used by the source editor highlighter. */
data class MarkdownHighlightPalette(
    val heading: Color,
    val emphasis: Color,
    val link: Color,
    val code: Color,
    val codeBackground: Color,
    val listMarker: Color,
)

/** Creates a source highlighter whose colors follow the active Material theme. */
@Composable
fun rememberMarkdownSourceVisualTransformation(): MarkdownSourceVisualTransformation {
    val colors = MaterialTheme.colorScheme
    val palette = MarkdownHighlightPalette(
        heading = colors.primary,
        emphasis = colors.onSurface,
        link = colors.primary,
        code = colors.onTertiaryContainer,
        codeBackground = colors.tertiaryContainer,
        listMarker = colors.secondary,
    )
    return remember(palette) { MarkdownSourceVisualTransformation(palette) }
}

/**
 * Highlights Markdown syntax in place. It never removes or replaces source characters, so IME and
 * selection offsets remain identical to the underlying source text.
 */
class MarkdownSourceVisualTransformation(
    private val palette: MarkdownHighlightPalette,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val source = text.text
        val highlighted = buildAnnotatedString {
            append(text)
            lineRanges(source).forEach { line ->
                if (line.start == line.end) return@forEach
                val content = source.substring(line.start, line.end)
                if (line.codeBlock) {
                    addStyle(codeBlockStyle, line.start, line.end)
                } else {
                    val heading = headingPattern.matchEntire(content)
                    if (heading != null) {
                        addStyle(headingStyle, line.start, line.end)
                    }
                    val marker = listPattern.find(content)
                    if (marker != null) {
                        val start = line.start + marker.groups[2]!!.range.first
                        val end = line.start + marker.groups[2]!!.range.last + 1
                        addStyle(listMarkerStyle, start, end)
                    }
                    applyInlineStyles(this, source, line.start, line.end)
                }
            }
        }
        return TransformedText(highlighted, OffsetMapping.Identity)
    }

    private fun applyInlineStyles(builder: AnnotatedString.Builder, source: String, start: Int, end: Int) {
        val line = source.substring(start, end)
        val codeRanges = inlineCode.findAll(line).map { match ->
            val range = SourceRange(start + match.range.first, start + match.range.last + 1)
            builder.addStyle(codeStyle, range.start, range.end)
            range
        }.toList()

        fun isOutsideCode(matchStart: Int, matchEnd: Int): Boolean =
            codeRanges.none { matchStart < it.end && matchEnd > it.start }

        for (match in linkPattern.findAll(line)) {
            val rangeStart = start + match.range.first
            val rangeEnd = start + match.range.last + 1
            if (isOutsideCode(rangeStart, rangeEnd)) builder.addStyle(linkStyle, rangeStart, rangeEnd)
        }
        for (pattern in listOf(boldAsterisk, boldUnderscore)) {
            for (match in pattern.findAll(line)) {
                val rangeStart = start + match.range.first
                val rangeEnd = start + match.range.last + 1
                if (isOutsideCode(rangeStart, rangeEnd)) builder.addStyle(strongStyle, rangeStart, rangeEnd)
            }
        }
        for (pattern in listOf(italicAsterisk, italicUnderscore)) {
            for (match in pattern.findAll(line)) {
                val rangeStart = start + match.range.first
                val rangeEnd = start + match.range.last + 1
                if (isOutsideCode(rangeStart, rangeEnd)) builder.addStyle(italicStyle, rangeStart, rangeEnd)
            }
        }
    }

    private val headingStyle get() = SpanStyle(color = palette.heading, fontWeight = FontWeight.Bold)
    private val strongStyle get() = SpanStyle(color = palette.emphasis, fontWeight = FontWeight.Bold)
    private val italicStyle get() = SpanStyle(color = palette.emphasis, fontStyle = FontStyle.Italic)
    private val linkStyle get() = SpanStyle(color = palette.link, textDecoration = TextDecoration.Underline)
    private val codeStyle get() = SpanStyle(color = palette.code, background = palette.codeBackground)
    private val codeBlockStyle get() = codeStyle
    private val listMarkerStyle get() = SpanStyle(color = palette.listMarker, fontWeight = FontWeight.Medium)

    private data class SourceRange(val start: Int, val end: Int)
    private data class LineRange(val start: Int, val end: Int, val codeBlock: Boolean)

    private fun lineRanges(source: String): List<LineRange> {
        val lines = mutableListOf<LineRange>()
        var start = 0
        var fence: Fence? = null
        while (start <= source.length) {
            val newline = source.indexOf('\n', start).let { if (it < 0) source.length else it }
            val end = if (newline > start && source[newline - 1] == '\r') newline - 1 else newline
            val content = source.substring(start, end)
            val opening = fenceOpening.matchEntire(content)
            val isCode = fence != null || opening != null
            lines += LineRange(start, end, isCode)
            if (fence == null && opening != null) {
                fence = Fence(opening.groupValues[1].first(), opening.groupValues[1].length)
            } else if (fence != null && isFenceClosing(content, fence)) {
                fence = null
            }
            if (newline == source.length) break
            start = newline + 1
        }
        return lines
    }

    private fun isFenceClosing(line: String, fence: Fence): Boolean {
        val close = Regex("^[ \\t]*" + Regex.escape(fence.character.toString()) + "{" + fence.length + ",}[ \\t]*$")
        return close.matches(line)
    }

    private data class Fence(val character: Char, val length: Int)

    private companion object {
        val headingPattern = Regex("^ {0,3}#{1,6}(?:[ \\t]+.*|[ \\t]*)$")
        val listPattern = Regex("^([ \\t]*)([-+*]|[0-9]{1,9}[.)])([ \\t]+)")
        val fenceOpening = Regex("^[ \\t]*(`{3,}|~{3,})(.*)$")
        val inlineCode = Regex("(`+)([^`\\n]+)\\1")
        val linkPattern = Regex("!?\\[[^]\\n]+]\\([^\\s)]+(?:\\s+[^)]*)?\\)")
        val boldAsterisk = Regex("(?<!\\*)\\*\\*(?=\\S)(.*?\\S)\\*\\*(?!\\*)")
        val boldUnderscore = Regex("(?<!_)__(?=\\S)(.*?\\S)__(?!_)")
        val italicAsterisk = Regex("(?<![\\w*])\\*(?!\\s)([^*\\n]+?)(?<!\\s)\\*(?!\\*)")
        val italicUnderscore = Regex("(?<![\\w_])_(?!\\s)([^_\\n]+?)(?<!\\s)_(?![\\w_])")
    }
}

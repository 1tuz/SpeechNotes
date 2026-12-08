package com.example.speechnotes.markdown

import com.example.speechnotes.R
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Html
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ReplacementSpan
import android.text.style.TtsSpan
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.commonmark.Extension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

/**
 * Offline CommonMark reading view with GFM strikethrough and task-list checkboxes.
 * Checkbox taps report a modified Markdown string; the supplied source is never rewritten in place.
 */
/** Display-level suppression of a first heading that repeats the note title; source stays untouched. */
fun stripLeadingHeading(markdown: String, title: String?): String {
    if (title.isNullOrBlank()) return markdown
    var offset = 0
    for (line in markdown.replace("\r\n", "\n").split('\n')) {
        if (line.isBlank()) {
            offset += line.length + 1
            continue
        }
        val heading = Regex("^ {0,3}(#{1,6})[ \\t]+(.+)$").matchEntire(line) ?: return markdown
        if (!heading.groupValues[2].trim().equals(title.trim(), ignoreCase = true)) return markdown
        return markdown.substring(offset + line.length).trimStart('\n')
    }
    return markdown
}

@Composable
fun MarkdownReadingView(
    markdown: String,
    modifier: Modifier = Modifier,
    onMarkdownChanged: ((String) -> Unit)? = null,
    /** Hide the first heading when it repeats the note title — display-level only. */
    suppressLeadingHeadingEqual: String? = null,
) {
    val context = LocalContext.current
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val linkColor = MaterialTheme.colorScheme.primary.toArgb()
    val checkedMarkColor = MaterialTheme.colorScheme.onPrimary.toArgb()
    val style = MaterialTheme.typography.bodyLarge
    val display = remember(markdown, suppressLeadingHeadingEqual) {
        stripLeadingHeading(markdown, suppressLeadingHeadingEqual)
    }
    val rendered = remember(display) { MarkdownReadingDocument.parse(display) }

    AndroidView(
        modifier = modifier,
        factory = { TextView(context).apply { movementMethod = LinkMovementMethod.getInstance() } },
        update = { view ->
            view.setTextColor(textColor)
            view.setLinkTextColor(linkColor)
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.fontSize.value)
            view.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            view.movementMethod = LinkMovementMethod.getInstance()
            view.setTextIsSelectable(onMarkdownChanged == null)
            view.highlightColor = Color.TRANSPARENT
            view.text = rendered.toSpanned(display, linkColor, checkedMarkColor, onMarkdownChanged, view.resources.displayMetrics.density, context)
        },
    )
}

/** Parsed HTML and source offsets for task markers. Kept pure so preservation behavior is unit-testable. */
internal data class MarkdownReadingDocument(
    val html: String,
    val taskMarkers: List<TaskMarker>,
    val interactiveTaskRendering: Boolean,
) {
    internal data class TaskMarker(val sourceIndex: Int, val checked: Boolean)

    fun toggleTask(source: String, taskIndex: Int): String {
        require(taskIndex in taskMarkers.indices)
        val marker = taskMarkers[taskIndex]
        val checkedIndex = marker.sourceIndex
        val currentlyChecked = source[checkedIndex].equals('x', ignoreCase = true)
        val next = if (currentlyChecked) ' ' else 'x'
        return source.replaceRange(checkedIndex, checkedIndex + 1, next.toString())
    }

    fun toSpanned(source: String, checkColor: Int, checkedMarkColor: Int, onChanged: ((String) -> Unit)?, density: Float, context: android.content.Context): Spanned {
        val parsed = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT)
        if (taskMarkers.isEmpty()) return parsed
        val result = SpannableString(parsed)
        var searchFrom = 0
        taskMarkers.forEachIndexed { index, task ->
            val position = result.indexOf(TASK_PLACEHOLDER, searchFrom)
            if (position >= 0) {
                result.setSpan(TaskCheckboxSpan(task.checked, checkColor, checkedMarkColor, density), position, position + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                result.setSpan(TtsSpan.TextBuilder(context.getString(if (task.checked) R.string.editor_checklist_undone_cd else R.string.editor_checklist_done_cd)).build(), position, position + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (onChanged != null) {
                    result.setSpan(object : ClickableSpan() {
                        override fun onClick(widget: android.view.View) {
                            onChanged(toggleTask(source, index))
                        }
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = checkColor
                            ds.isUnderlineText = false
                        }
                    }, position, position + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                searchFrom = position + 1
            }
        }
        return result
    }

    private class TaskCheckboxSpan(
        private val checked: Boolean,
        private val color: Int,
        private val checkMarkColor: Int,
        density: Float,
    ) : ReplacementSpan() {
        private val size = 20f * density
        private val strokeWidth = 2f * density
        private val cornerRadius = 3f * density

        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            return size.toInt()
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint,
        ) {
            val previousColor = paint.color
            val previousStyle = paint.style
            val previousStroke = paint.strokeWidth
            val previousCap = paint.strokeCap
            val previousJoin = paint.strokeJoin
            val metrics = paint.fontMetricsInt
            val boxTop = y + (metrics.ascent + metrics.descent - size) / 2f
            val rect = RectF(x + strokeWidth / 2, boxTop, x + size - strokeWidth / 2, boxTop + size)
            paint.color = color
            paint.style = if (checked) Paint.Style.FILL else Paint.Style.STROKE
            paint.strokeWidth = strokeWidth
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
            if (checked) {
                paint.color = checkMarkColor
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = strokeWidth
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                val check = Path().apply {
                    moveTo(x + size * 0.24f, boxTop + size * 0.52f)
                    lineTo(x + size * 0.43f, boxTop + size * 0.70f)
                    lineTo(x + size * 0.77f, boxTop + size * 0.32f)
                }
                canvas.drawPath(check, paint)
            }
            paint.color = previousColor
            paint.style = previousStyle
            paint.strokeWidth = previousStroke
            paint.strokeCap = previousCap
            paint.strokeJoin = previousJoin
        }
    }

    companion object {
        private val taskRegex = Regex("^[ \\t]*(?:[-+*]|[0-9]{1,9}[.)])[ \\t]+\\[([ xX])\\](?=[ \\t])")
        private val inputCheckboxRegex = Regex("(?i)<input\\b(?=[^>]*\\btype=['\\\"]?checkbox\\b)[^>]*>")
        private val listItemTagRegex = Regex("(?i)</?(?:li|ul|ol)\\b[^>]*>|<input\\b(?=[^>]*\\btype=['\\\"]?checkbox\\b)[^>]*>")
        private const val TASK_PLACEHOLDER = "\uFFFC"
        private val extensions: List<Extension> = listOf(
            StrikethroughExtension.create(),
            TaskListItemsExtension.create(),
        )
        private val parser: Parser = Parser.builder().extensions(extensions).build()
        private val blockMarker = Regex("^(?:#{1,6}[ \\t]+|>+[ \\t]?|(?:[-+*]|[0-9]{1,9}[.)])[ \\t]+(?:\\[[ xX]\\][ \\t]+)?)")
        private val imageMarkup = Regex("!\\[([^\\]]*)\\]\\([^)]*\\)")
        private val linkMarkup = Regex("\\[([^\\]]+)\\]\\([^)]*\\)")
        private val codeMarkup = Regex("`+([^`]*)`+")
        private val emphasisMarkup = Regex("\\*{1,3}|_{1,3}|~~")

        /** Plain text lines in order: markup stripped, blank lines dropped. Used for note previews. */
        fun plainLines(source: String): List<String> = buildList {
            var fenced = false
            source.lineSequence().map(String::trim).forEach { line ->
                if (line.startsWith("```") || line.startsWith("~~~")) {
                    fenced = !fenced
                    return@forEach
                }
                if (line.isEmpty() || line == "---" || line == "***") return@forEach
                if (fenced) {
                    add(line)
                    return@forEach
                }
                val text = emphasisMarkup.replace(codeMarkup.replace(linkMarkup.replace(imageMarkup.replace(line, "$1"), "$1"), "$1"), "")
                add(blockMarker.replace(text, "").trim())
            }
            removeAll(String::isEmpty)
        }
        private val renderer: HtmlRenderer = HtmlRenderer.builder().extensions(extensions).build()

        private fun findTaskMarkersOutsideCode(source: String): List<TaskMarker> {
            val markers = mutableListOf<TaskMarker>()
            val codeLines = MarkdownSourceStructure.codeBlockLines(source)
            var offset = 0
            source.split('\n').forEachIndexed { lineIndex, line ->
                if (!codeLines.getOrElse(lineIndex) { false }) {
                    taskRegex.find(line)?.let { match ->
                        val checkbox = match.groups[1]!!
                        markers += TaskMarker(offset + checkbox.range.first, checkbox.value.equals("x", ignoreCase = true))
                    }
                }
                offset += line.length + 1
            }
            return markers
        }

        fun parse(source: String): MarkdownReadingDocument {
            val markers = findTaskMarkersOutsideCode(source)
            val html = renderer.render(parser.parse(source))
            val inputCount = inputCheckboxRegex.findAll(html).count()
            if (markers.isEmpty() || markers.size != inputCount) {
                return MarkdownReadingDocument(html, emptyList(), false)
            }

            val stack = mutableListOf<TaskListHtmlFrame>()
            val replacements = mutableListOf<Pair<IntRange, String>>()
            var listDepth = 0
            for (tag in listItemTagRegex.findAll(html)) {
                val value = tag.value
                when {
                    value.startsWith("<ul", ignoreCase = true) || value.startsWith("<ol", ignoreCase = true) -> listDepth++
                    value.startsWith("</ul", ignoreCase = true) || value.startsWith("</ol", ignoreCase = true) -> listDepth = (listDepth - 1).coerceAtLeast(0)
                    value.startsWith("<li", ignoreCase = true) -> stack += TaskListHtmlFrame(tag.range, listDepth)
                    value.startsWith("</li", ignoreCase = true) -> {
                        val frame = stack.removeLastOrNull()
                        if (frame?.containsCheckbox == true) {
                            replacements += frame.openingRange to "<div>"
                            replacements += tag.range to "</div>"
                        }
                    }
                    else -> {
                        val frame = stack.lastOrNull()
                        if (frame != null) {
                            frame.containsCheckbox = true
                            val indent = "&nbsp;".repeat(((frame.listDepth - 1).coerceAtLeast(0)) * 4)
                            replacements += tag.range to (indent + TASK_PLACEHOLDER)
                        }
                    }
                }
            }
            if (replacements.count { it.second.endsWith(TASK_PLACEHOLDER) } != markers.size) {
                return MarkdownReadingDocument(html, emptyList(), false)
            }
            var displayHtml = html
            replacements.sortedByDescending { it.first.first }.forEach { (range, replacement) ->
                displayHtml = displayHtml.replaceRange(range.first, range.last + 1, replacement)
            }
            return MarkdownReadingDocument(displayHtml, markers, true)
        }

        private data class TaskListHtmlFrame(val openingRange: IntRange, val listDepth: Int, var containsCheckbox: Boolean = false)
    }
}

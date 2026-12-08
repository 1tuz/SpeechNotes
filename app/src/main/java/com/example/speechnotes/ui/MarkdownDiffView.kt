package com.example.speechnotes.ui

import com.example.speechnotes.R
import androidx.compose.foundation.background
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.speechnotes.markdown.MarkdownDiff
import com.example.speechnotes.markdown.MarkdownDiffKind
import com.example.speechnotes.markdown.MarkdownDiffLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Visual structural diff between the original note and the model's proposal. Blocks render with
 * their Markdown visuals (headings, list markers, checkbox glyphs); additions get a soft green
 * tonal background, removals a soft red one plus strikethrough — never color alone. A marker
 * replacement (numbered item becoming a checkbox) shows the old marker struck through next to
 * the new one, with the unchanged body staying normal.
 */
@Composable
internal fun MarkdownDiffView(original: String, result: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val addedBackground = successColor().copy(alpha = 0.22f)
    val removedBackground = scheme.error.copy(alpha = 0.14f)
    // Block alignment + word refinement on a long note is real work: off the main thread, like
    // the previous TextDiff pipeline. Nothing renders until the first plan is ready.
    val lines by produceState(emptyList<MarkdownDiffLine>(), original, result) {
        value = withContext(Dispatchers.Default) { MarkdownDiff.lines(original, result) }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DiffLegendChip(stringResource(R.string.markdown_diff_added), addedBackground, strikethrough = false)
            DiffLegendChip(stringResource(R.string.markdown_diff_removed), removedBackground, strikethrough = true)
        }
        Spacer(Modifier.height(6.dp))
        lines.forEach { line ->
            if (line.blank) {
                Spacer(Modifier.height(10.dp))
            } else {
                MarkdownDiffLineText(line, addedBackground, removedBackground)
            }
        }
    }
}

@Composable
private fun DiffLegendChip(label: String, background: androidx.compose.ui.graphics.Color, strikethrough: Boolean) {
    Text(
        label,
        modifier = Modifier
            .background(background, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 3.dp),
        style = MaterialTheme.typography.bodySmall.copy(
            textDecoration = if (strikethrough) TextDecoration.LineThrough else null,
        ),
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun MarkdownDiffLineText(line: MarkdownDiffLine, addedBackground: androidx.compose.ui.graphics.Color, removedBackground: androidx.compose.ui.graphics.Color) {
    val baseStyle = when (line.headingLevel) {
        1 -> MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        2 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        3 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        4, 5, 6 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        else -> MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    }
    val baseSpan = baseStyle.toSpanStyle()
    val markerSpan = baseSpan.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val annotated = buildAnnotatedString {
        // A marker type change renders the old marker struck through next to the new one.
        if (line.removedMarker != null) {
            withStyle(markerSpan.copy(background = removedBackground, textDecoration = TextDecoration.LineThrough)) {
                append(line.removedMarker)
            }
        }
        if (line.marker != null) {
            withStyle(
                if (line.markerKind == MarkdownDiffKind.ADDED) markerSpan.copy(background = addedBackground) else markerSpan,
            ) {
                append(line.marker)
            }
        }
        line.segments.forEach { segment ->
            when (segment.kind) {
                MarkdownDiffKind.SAME -> withStyle(baseSpan) { append(segment.text) }
                MarkdownDiffKind.ADDED -> withStyle(baseSpan.copy(background = addedBackground)) { append(segment.text) }
                MarkdownDiffKind.REMOVED -> withStyle(baseSpan.copy(background = removedBackground, textDecoration = TextDecoration.LineThrough)) {
                    append(segment.text)
                }
            }
        }
    }
    Text(
        annotated,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (line.indent.length * 8).dp),
        style = baseStyle,
    )
}

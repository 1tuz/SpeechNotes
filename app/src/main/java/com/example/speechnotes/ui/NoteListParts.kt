package com.example.speechnotes.ui

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.speechnotes.Note
import com.example.speechnotes.R
import com.example.speechnotes.markdown.MarkdownReadingDocument
import java.util.Calendar

private const val TITLE_LINE_MAX_LENGTH = 80

/**
 * One filled card: tonal surface with rounded corners holding the title (the note title or its
 * first plain line), a three-line preview, compact metadata and the card's context menu. A tap
 * navigates; while [selecting] it toggles membership instead and a 24 dp selector marks the card.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NoteRow(
    note: Note,
    previewText: String?,
    selecting: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPin: ((Boolean) -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    // Plain lines are cached per note; the localized title resolves on every composition so a
    // language switch updates rows without changing the note data.
    val plainLines = remember(note.id, note.title, note.text) { MarkdownReadingDocument.plainLines(note.text) }
    val rowTexts = noteDisplayTitle(note, plainLines) to notePreview(note, plainLines, noteDisplayTitle(note, plainLines))
    val timeLabel = remember(note.updatedAt, context) { rowTimestamp(context, note.updatedAt) }
    var menuOpen by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            // One tone below the filled SearchBar, so the cards read softer than the search field.
            .background(if (isSelected) scheme.secondaryContainer else scheme.surfaceContainerHigh)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            )
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (selecting) {
            Icon(
                painterResource(if (isSelected) R.drawable.ic_check_circle_24 else R.drawable.ic_check_circle_outline_24),
                contentDescription = null,
                tint = if (isSelected) scheme.primary else scheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    rowTexts.first,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (note.pinned) {
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        painterResource(R.drawable.ic_push_pin_24),
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            val preview = previewText?.takeIf(String::isNotBlank) ?: rowTexts.second
            if (preview.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    preview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                timeLabel,
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
        if (!selecting && (onPin != null || onShare != null || onDelete != null)) {
            Box {
                // Default IconButton: a 40 dp glyph on the full 48 dp touch target.
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        painterResource(R.drawable.ic_more_vert_24),
                        contentDescription = stringResource(R.string.list_menu_cd),
                        tint = scheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    onPin?.let { pin ->
                        DropdownMenuItem(
                            text = { Text(if (note.pinned) stringResource(R.string.list_unpin) else stringResource(R.string.list_pin)) },
                            onClick = { menuOpen = false; pin(!note.pinned) },
                            leadingIcon = {
                                Icon(
                                    painterResource(if (note.pinned) R.drawable.ic_push_pin_24 else R.drawable.ic_push_pin_outline_24),
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                        )
                    }
                    onShare?.let { share ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.common_share)) },
                            onClick = { menuOpen = false; share() },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_share_24), contentDescription = null, modifier = Modifier.size(20.dp))
                            },
                        )
                    }
                    onDelete?.let { delete ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.common_delete), color = scheme.error) },
                            onClick = { menuOpen = false; delete() },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_delete_24), contentDescription = null, tint = scheme.error, modifier = Modifier.size(20.dp))
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Centered "nothing here yet" with the dictation mark in a tonal circle. */
@Composable
internal fun EmptyNotesState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(bottom = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(60.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_shortcut_dictation),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            stringResource(R.string.home_empty_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Centered "the query matched nothing" hint. */
@Composable
internal fun SearchEmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(stringResource(R.string.home_search_empty_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.home_search_empty_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Contextual action bar replacing the title row while notes are selected. Share, copy and export
 * keep the selection; delete relies on the host's undo snackbar, so there is no confirmation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelectionTopBar(
    selected: Set<Long>,
    notes: List<Note>,
    onClose: () -> Unit,
    onPin: (pinned: Boolean) -> Unit,
    onShare: (asMarkdownFile: Boolean) -> Unit,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val selectedNotes = remember(selected, notes) { notes.filter { it.id in selected } }
    val allPinned = selectedNotes.isNotEmpty() && selectedNotes.all(Note::pinned)
    var menuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        // The root already pads the safe area.
        windowInsets = WindowInsets(0),
        title = { Text(selectionTitle(selected.size)) },
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(painterResource(R.drawable.ic_close_24), contentDescription = stringResource(R.string.list_close_selection))
            }
        },
        actions = {
            IconButton(onClick = { onPin(!allPinned) }) {
                Icon(
                    painterResource(if (allPinned) R.drawable.ic_push_pin_24 else R.drawable.ic_push_pin_outline_24),
                    contentDescription = if (allPinned) stringResource(R.string.list_unpin) else stringResource(R.string.list_pin),
                )
            }
            IconButton(onClick = { onShare(false) }) {
                Icon(painterResource(R.drawable.ic_share_24), contentDescription = stringResource(R.string.common_share))
            }
            IconButton(onClick = onCopy) {
                Icon(painterResource(R.drawable.ic_content_copy_24), contentDescription = stringResource(R.string.common_copy))
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(painterResource(R.drawable.ic_more_vert_24), contentDescription = stringResource(R.string.list_more))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.list_export_markdown)) },
                        onClick = { menuOpen = false; onExport() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.list_share_markdown_file)) },
                        onClick = { menuOpen = false; onShare(true) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onDelete() },
                    )
                }
            }
        },
    )
}

/**
 * Adds or removes [noteId] from [selected] and returns the result in the display order of
 * [visibleIds], which also drops ids of notes that are no longer visible.
 */
internal fun toggleSelection(selected: Set<Long>, noteId: Long, visibleIds: List<Long>): Set<Long> {
    val next = if (noteId in selected) selected - noteId else selected + noteId
    return visibleIds.filter { it in next }.toSet()
}

/** Localized plural title, e.g. "Selected: 7 notes". */
@Composable
private fun selectionTitle(count: Int): String = pluralStringResource(R.plurals.list_selected_count, count, count)

/** The note title, else the first plain line trimmed to a word boundary at 80 characters. */
@Composable
private fun noteDisplayTitle(note: Note, plainLines: List<String>): String {
    if (note.title.isNotBlank()) return note.title
    val firstPlainLine = plainLines.firstOrNull().orEmpty()
    if (firstPlainLine.isBlank()) return stringResource(R.string.common_untitled)
    if (firstPlainLine.length <= TITLE_LINE_MAX_LENGTH) return firstPlainLine
    val trimmed = firstPlainLine.take(TITLE_LINE_MAX_LENGTH)
    return trimmed.substringBeforeLast(' ', trimmed) + "…"
}

/**
 * Markup-stripped preview that never repeats the title: exact title lines are dropped, and when
 * the display title is a truncated prefix of the same line (an auto-generated "…"), only the
 * remaining tail is shown. A note whose whole text is already the title gets no preview line.
 */
private fun notePreview(note: Note, plainLines: List<String>, displayTitle: String): String {
    val first = plainLines.firstOrNull()
    // An auto-generated title (exact line or a "…" truncated prefix of it) never repeats in the
    // preview: only the remaining tail is shown, and a one-line note gets no preview at all.
    if (first != null && displayTitle.endsWith("…")) {
        val base = displayTitle.removeSuffix("…").trim()
        if (first.trim().startsWith(base)) {
            val tail = first.trim().removePrefix(base).trim()
            return tail
        }
    }
    val bodyLines = if (first == note.title || first == displayTitle) plainLines.drop(1) else plainLines
    return bodyLines.joinToString("\n")
}

/** Time of day for notes touched today (same calendar day), otherwise the short date. */
private fun rowTimestamp(context: Context, updatedAt: Long): String {
    val updated = Calendar.getInstance().apply { timeInMillis = updatedAt }
    val now = Calendar.getInstance()
    val sameDay = updated.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
        updated.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
    return if (sameDay) formatListTime(context, updatedAt) else formatListDate(context, updatedAt)
}

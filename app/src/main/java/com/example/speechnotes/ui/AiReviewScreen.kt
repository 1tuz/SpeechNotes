package com.example.speechnotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.speechnotes.R
import com.example.speechnotes.ai.NoteTextAction
import com.example.speechnotes.ai.TextDiff
import com.example.speechnotes.markdown.MarkdownDiff
import com.example.speechnotes.markdown.MarkdownDiffKind
import com.example.speechnotes.markdown.MarkdownDiffLine
import com.example.speechnotes.markdown.MarkdownReadingView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.annotation.StringRes

/**
 * Review of one AI operation before it touches the note. Whole-note operations open a full screen
 * with "Оригинал / Изменения / Результат"; a selection gets a compact modal bottom sheet. The
 * diff highlights only what changed: struck-through muted red for removals, green for additions.
 */
@Composable
internal fun AiReviewScreen(
    state: AiReviewUiState,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    /** Runs the operation again from scratch, discarding the previous result. */
    onRegenerate: () -> Unit,
    /** Continues an interrupted or failed operation from its saved fragments. */
    onResume: () -> Unit,
    onCancelProcessing: () -> Unit,
) {
    if (state.isSelection) {
        AiReviewSheet(state, onApply, onDismiss, onRegenerate, onResume, onCancelProcessing)
    } else {
        AiReviewFull(state, onApply, onDismiss, onRegenerate, onResume, onCancelProcessing)
    }
}

/** The three panes of the full-screen review; TITLE never changes the text, so it has no "Изменения". */
private enum class ReviewTab(@StringRes val titleRes: Int) {
    ORIGINAL(R.string.ai_tab_original),
    CHANGES(R.string.ai_tab_changes),
    RESULT(R.string.ai_tab_result),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiReviewSheet(
    state: AiReviewUiState,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    onRegenerate: () -> Unit,
    onResume: () -> Unit,
    onCancelProcessing: () -> Unit,
) {
    // While the model works a stray tap outside must not throw the operation away.
    ModalBottomSheet(onDismissRequest = { if (!state.isRunning) onDismiss() }) {
        Column(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(state.action.labelRes()), style = MaterialTheme.typography.titleLarge)
            val result = state.resultText
            when {
                state.isRunning -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            sheetProgressText(state),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        CancelProcessingButton(state.isCancelling, onCancelProcessing)
                    }
                }
                state.error != null -> {
                    Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    ReviewErrorActions(onResume, onRegenerate, onDismiss, Modifier.fillMaxWidth())
                }
                result != null -> {
                    val selection = state.selection
                    if (state.action == NoteTextAction.TITLE || selection == null) {
                        SelectionContainer {
                            Text(result, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
                        }
                    } else {
                        val spans = remember(state.originalText, result, selection) {
                            val originalFragment = state.originalText.substring(selection.first, selection.last + 1)
                            TextDiff.spans(originalFragment, resultFragment(state.originalText, result))
                        }
                        // Long replacements scroll; the sheet must stay roughly usable on any screen.
                        val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.4f).dp
                        SelectionContainer {
                            Box(
                                Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState()),
                            ) {
                                DiffText(spans, Modifier.fillMaxWidth())
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = onApply) { Text(stringResource(R.string.common_apply)) }
                    }
                }
                else -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                }
            }
        }
    }
}

@Composable
private fun AiReviewFull(
    state: AiReviewUiState,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    onRegenerate: () -> Unit,
    onResume: () -> Unit,
    onCancelProcessing: () -> Unit,
) {
    BackHandler { onDismiss() }
    val isTitle = state.action == NoteTextAction.TITLE
    val tabs = if (isTitle) listOf(ReviewTab.ORIGINAL, ReviewTab.RESULT) else ReviewTab.entries
    var tab by rememberSaveable { mutableStateOf(ReviewTab.ORIGINAL) }
    val result = state.resultText
    // Once there is something to review, show what changed rather than the untouched original.
    LaunchedEffect(result) {
        when {
            // A new operation starts from «Оригинал» even if the previous one ended on «Результат».
            result == null -> tab = ReviewTab.ORIGINAL
            tab == ReviewTab.ORIGINAL -> tab = if (isTitle) ReviewTab.RESULT else ReviewTab.CHANGES
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(state.action.labelRes()), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = onDismiss) {
                    Icon(painterResource(R.drawable.ic_arrow_back_24), contentDescription = stringResource(R.string.common_back))
                }
            },
            // Дублирующий статус в углу убран: состояние видно в нижней панели действий.
            windowInsets = WindowInsets(0),
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            tabs.forEachIndexed { index, reviewTab ->
                // Изменения и Результат активируются, когда есть пригодный результат; Оригинал
                // остаётся доступным всю обработку.
                SegmentedButton(
                    selected = tab == reviewTab,
                    onClick = { tab = reviewTab },
                    enabled = reviewTab == ReviewTab.ORIGINAL || result != null,
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = tabs.size),
                    label = { Text(stringResource(reviewTab.titleRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
        Crossfade(targetState = tab, modifier = Modifier.weight(1f), label = "review-pane") { current ->
            SelectionContainer {
                when (current) {
                    ReviewTab.ORIGINAL -> Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 16.dp),
                    ) {
                        MarkdownReadingView(
                            markdown = state.originalText,
                            suppressLeadingHeadingEqual = state.noteTitle,
                        )
                    }
                    ReviewTab.CHANGES -> Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 16.dp),
                    ) {
                        if (result != null) {
                            MarkdownDiffView(original = state.originalText, result = result)
                        }
                    }
                    ReviewTab.RESULT -> Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 16.dp),
                    ) {
                        if (result != null) {
                            if (isTitle) {
                                Text(result, style = MaterialTheme.typography.headlineSmall)
                            } else {
                                MarkdownReadingView(
                                    markdown = result,
                                    suppressLeadingHeadingEqual = state.noteTitle,
                                )
                            }
                        }
                    }
                }
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    state.isRunning -> {
                        val progress = state.progress
                        val loading = progress == null || progress.modelLoading
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                painterResource(if (loading) R.drawable.ic_memory_24 else R.drawable.ic_sparkles_24),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (loading) stringResource(R.string.ai_progress_preparing) else stringResource(state.action.runningLabelRes()),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    if (loading) stringResource(R.string.ai_progress_loading) else stringResource(R.string.ai_progress_ondevice),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            CancelProcessingButton(state.isCancelling, onCancelProcessing)
                        }
                        // Determinate only with the actual fragment count; no invented percentages.
                        val determinate = !loading && progress != null && progress.totalChunks > 0
                        if (determinate) {
                            LinearProgressIndicator(
                                progress = { progress.completedChunks / progress.totalChunks.toFloat() },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                stringResource(R.string.ai_progress_chunks, progress.completedChunks, progress.totalChunks),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    state.error != null -> {
                        Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        ReviewErrorActions(onResume, onRegenerate, onDismiss, Modifier.fillMaxWidth())
                    }
                    result != null -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                painterResource(R.drawable.ic_check_24),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = successColor(),
                            )
                            Text(stringResource(R.string.ai_result_ready), style = MaterialTheme.typography.titleSmall)
                        }
                        if (state.unchangedChunks > 0) {
                            Text(
                                stringResource(R.string.ai_unchanged_chunks, state.unchangedChunks),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                            Spacer(Modifier.width(8.dp))
                            Button(onClick = onApply) { Text(stringResource(R.string.common_apply)) }
                        }
                    }
                    else -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
                        TextButton(onClick = onResume) { Text(stringResource(R.string.common_continue)) }
                    }
                }
            }
        }
    }
}

/** «Отмена» while processing; disabled with «Отмена…» once cancellation has been requested. */
@Composable
private fun CancelProcessingButton(isCancelling: Boolean, onCancelProcessing: () -> Unit) {
    TextButton(onClick = onCancelProcessing, enabled = !isCancelling) {
        Text(if (isCancelling) stringResource(R.string.common_canceling) else stringResource(R.string.common_cancel))
    }
}

/** «Продолжить» resumes from the fragments already processed, «Повторить» starts over. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewErrorActions(onResume: () -> Unit, onRegenerate: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        TextButton(onClick = onResume) { Text(stringResource(R.string.common_continue)) }
        TextButton(onClick = onRegenerate) { Text(stringResource(R.string.common_retry)) }
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
    }
}

/** «Загрузка модели Qwen…» until the first fragment is done, then «Обработано N из M…». */
@Composable
private fun sheetProgressText(state: AiReviewUiState): String {
    val progress = state.progress
    return if (progress == null || progress.modelLoading) {
        stringResource(R.string.ai_loading_qwen)
    } else {
        stringResource(R.string.ai_progress_chunks_more, progress.completedChunks, progress.totalChunks)
    }
}

/**
 * The part of [resultText] that replaced the selection: the middle between the longest common
 * prefix and the longest common suffix with the original, so untouched edges never appear in the diff.
 */
private fun resultFragment(originalText: String, resultText: String): String {
    val prefixLength = resultText.commonPrefixWith(originalText).length
    val suffixLength = resultText.substring(prefixLength).commonSuffixWith(originalText.substring(prefixLength)).length
    return resultText.substring(prefixLength, resultText.length - suffixLength)
}

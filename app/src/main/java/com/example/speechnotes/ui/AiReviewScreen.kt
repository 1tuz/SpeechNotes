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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.speechnotes.R
import com.example.speechnotes.ai.DiffSpan
import com.example.speechnotes.ai.NoteTextAction
import com.example.speechnotes.ai.TextDiff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
private enum class ReviewTab(val title: String) {
    ORIGINAL("Оригинал"),
    CHANGES("Изменения"),
    RESULT("Результат"),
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
            Text(state.action.label(), style = MaterialTheme.typography.titleLarge)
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
                        TextButton(onClick = onDismiss) { Text("Отмена") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = onApply) { Text("Применить") }
                    }
                }
                else -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Отмена") }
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
        if (result != null && tab == ReviewTab.ORIGINAL) tab = if (isTitle) ReviewTab.RESULT else ReviewTab.CHANGES
    }
    // A whole-note diff of a long dictation is real work: keep it off the main thread.
    val spans by produceState<List<DiffSpan>>(emptyList(), state.originalText, result) {
        if (result != null) value = withContext(Dispatchers.Default) { TextDiff.spans(state.originalText, result) }
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(state.action.label(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = onDismiss) {
                    Icon(painterResource(R.drawable.ic_arrow_back_24), contentDescription = "Назад")
                }
            },
            actions = { ReviewStatusText(state, Modifier.padding(end = 16.dp)) },
            // The root already pads by safeDrawing; the bar must not add the status bar twice.
            windowInsets = WindowInsets(0),
        )
        SegmentedTabs(
            options = tabs,
            selected = tab,
            onSelect = { tab = it },
            modifier = Modifier.padding(horizontal = 16.dp),
            label = { it.title },
        )
        Crossfade(targetState = tab, modifier = Modifier.weight(1f), label = "review-pane") { current ->
            SelectionContainer {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                ) {
                    when (current) {
                        ReviewTab.ORIGINAL -> Text(
                            state.originalText,
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        ReviewTab.CHANGES -> if (result == null) {
                            ReviewProgressPlaceholder(state)
                        } else {
                            DiffText(spans, Modifier.fillMaxWidth(), collapseUnchanged = true)
                        }
                        ReviewTab.RESULT -> if (result == null) {
                            ReviewProgressPlaceholder(state)
                        } else if (isTitle) {
                            Text(
                                result,
                                modifier = Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.headlineSmall,
                            )
                        } else {
                            Text(result, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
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
                        if (progress == null || progress.totalChunks <= 0) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(
                                progress = { progress.completedChunks / progress.totalChunks.toFloat() },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            processingProgressText(state),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            CancelProcessingButton(state.isCancelling, onCancelProcessing)
                        }
                    }
                    state.error != null -> {
                        Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        ReviewErrorActions(onResume, onRegenerate, onDismiss, Modifier.fillMaxWidth())
                    }
                    result != null -> {
                        if (state.unchangedChunks > 0) {
                            Text(
                                "Фрагментов оставлено без изменений: ${state.unchangedChunks}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = onDismiss) { Text("Отмена") }
                            Spacer(Modifier.width(8.dp))
                            Button(onClick = onApply) { Text("Применить") }
                        }
                    }
                    else -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDismiss) { Text("Закрыть") }
                        TextButton(onClick = onResume) { Text("Продолжить") }
                    }
                }
            }
        }
    }
}

/** "Готово" / "Обработка…" / "Ошибка" at the end of the top bar. */
@Composable
private fun ReviewStatusText(state: AiReviewUiState, modifier: Modifier = Modifier) {
    val status = TextStyle(fontSize = 14.sp)
    when {
        state.isRunning -> Text("Обработка…", modifier = modifier, style = status)
        state.resultText != null -> Text("Готово", modifier = modifier, style = status, color = successColor())
        state.error != null -> Text("Ошибка", modifier = modifier, style = status, color = MaterialTheme.colorScheme.error)
        // Stopped before anything was produced; the fragments already done stay resumable.
        else -> Text("Остановлено", modifier = modifier, style = status, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Indicator plus the same wording the bottom bar shows, used while the diff panes have no result yet. */
@Composable
private fun ReviewProgressPlaceholder(state: AiReviewUiState) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
        Text(
            processingProgressText(state),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.progress == null || state.progress.modelLoading) {
            Text(
                "Первый запуск занимает до минуты — модель остаётся на устройстве.",
                modifier = Modifier.padding(horizontal = 24.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** «Отмена» while processing; disabled with «Отмена…» once cancellation has been requested. */
@Composable
private fun CancelProcessingButton(isCancelling: Boolean, onCancelProcessing: () -> Unit) {
    TextButton(onClick = onCancelProcessing, enabled = !isCancelling) {
        Text(if (isCancelling) "Отмена…" else "Отмена")
    }
}

/** «Продолжить» resumes from the fragments already processed, «Повторить» starts over. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewErrorActions(onResume: () -> Unit, onRegenerate: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        TextButton(onClick = onResume) { Text("Продолжить") }
        TextButton(onClick = onRegenerate) { Text("Повторить") }
        TextButton(onClick = onDismiss) { Text("Закрыть") }
    }
}

/** «Загрузка модели Qwen…» until the first fragment is done, then «Обработано N из M…». */
private fun sheetProgressText(state: AiReviewUiState): String {
    val progress = state.progress
    return if (progress == null || progress.modelLoading) {
        "Загрузка модели Qwen…"
    } else {
        "Обработано ${progress.completedChunks} из ${progress.totalChunks}…"
    }
}

/** The full-screen wording: model loading, chunk preparation or the fragment count. */
private fun processingProgressText(state: AiReviewUiState): String {
    val progress = state.progress
    return when {
        progress == null || progress.modelLoading -> "Загрузка модели Qwen…"
        progress.totalChunks <= 0 -> "Подготовка фрагментов…"
        else -> "Обработано ${progress.completedChunks} из ${progress.totalChunks} фрагментов"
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

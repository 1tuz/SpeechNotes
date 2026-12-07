package com.example.speechnotes.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.speechnotes.R
import com.example.speechnotes.speech.languages.RecognitionLanguages
import com.example.speechnotes.speech.languages.SpeechLanguageStatus
import kotlinx.coroutines.delay

/** Coral tonal pill under the timer: a pulsing dot plus the current dictation phase. */
@Composable
internal fun StatusChip(state: DictationUiState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val label = when {
        state.isFinishing && state.isCancelling -> "Отмена…"
        state.isFinishing -> "Сохранение…"
        state.isPaused -> "Пауза"
        else -> "Идёт запись"
    }
    val recording = !state.isPaused && !state.isFinishing
    val dotColor = if (recording) recordingColor() else scheme.onSurfaceVariant
    val pulse = rememberInfiniteTransition(label = "recordDot")
    val dotAlpha by pulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_000, easing = LinearEasing), RepeatMode.Reverse),
        label = "dotAlpha",
    )
    Surface(
        modifier,
        shape = CircleShape,
        color = if (recording) recordingColor().copy(alpha = 0.14f) else scheme.surfaceContainerHighest,
        contentColor = if (recording) recordingColor() else scheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor.copy(alpha = if (recording) dotAlpha else 1f)))
            Text(label, style = TextStyle(fontSize = 14.sp, lineHeight = 18.sp), maxLines = 1)
        }
    }
}

/** Rounded chip that opens the recognition language sheet; disabled once saving has started. */
@Composable
internal fun LanguageChip(label: String, enabled: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    AssistChip(
        onClick = onOpen,
        modifier = modifier.heightIn(min = 32.dp).semantics { contentDescription = "Языки распознавания" },
        enabled = enabled,
        label = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelLarge) },
        leadingIcon = {
            Icon(painterResource(R.drawable.ic_language_24), contentDescription = null, modifier = Modifier.size(16.dp))
        },
        trailingIcon = {
            Icon(painterResource(R.drawable.ic_expand_more_24), contentDescription = null, modifier = Modifier.size(16.dp))
        },
    )
}

/**
 * Compact secondary line under the dictation timer: the language actually being recognized right
 * now. The whitelist chip above shows what is allowed; this line shows what was measured, from
 * waiting through detection to the confirmed language. The fixed line height keeps the crossfade
 * from shifting the layout.
 */
@Composable
internal fun LanguageStatusLine(
    status: SpeechLanguageStatus,
    modifier: Modifier = Modifier,
    centered: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    Crossfade(
        targetState = status,
        animationSpec = tween(220),
        modifier = modifier.height(20.dp),
        label = "languageStatus",
    ) { value ->
        Row(
            Modifier.fillMaxWidth().height(20.dp),
            horizontalArrangement = if (centered) Arrangement.Center else Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_translate_24),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                when (value) {
                    SpeechLanguageStatus.WaitingForSpeech -> "Ожидание речи"
                    SpeechLanguageStatus.Detecting -> "Определение языка…"
                    SpeechLanguageStatus.Auto -> "Автоопределение"
                    is SpeechLanguageStatus.Detected -> RecognitionLanguages.nativeName(value.tag)
                },
                style = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/**
 * Rounded tonal transcript container ("Транскрипция") with the copy action in its top-right
 * corner, enabled only while there is text. The text scrolls, supports selection and follows the
 * newest words via auto-scroll, which a long press suspends and a plain tap resumes, so reading or
 * copying back does not fight the scroller.
 */
@Composable
internal fun TranscriptWindow(
    state: DictationUiState,
    modifier: Modifier = Modifier,
    entitySpans: List<Pair<IntRange, androidx.compose.ui.text.SpanStyle>> = emptyList(),
) {
    val scheme = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    val partialColor = scheme.onSurfaceVariant
    val annotated = remember(state.committedText, state.partialText, partialColor, entitySpans) {
        // The committed text is the annotated string's prefix, so recognition ranges apply as-is.
        val base = liveTranscript(state.committedText, state.partialText, partialColor)
        androidx.compose.ui.text.buildAnnotatedString {
            append(base)
            for ((range, style) in entitySpans) {
                if (range.last < state.committedText.length) addStyle(style, range.first, range.last + 1)
            }
        }
    }
    var copied by remember { mutableStateOf(false) }
    var autoScroll by remember { mutableStateOf(true) }
    val scroll = rememberScrollState()
    LaunchedEffect(state.liveText) {
        if (!autoScroll) return@LaunchedEffect
        // Let the new text be measured before moving the viewport to the newest words.
        withFrameNanos { }
        if (!autoScroll || scroll.isScrollInProgress) return@LaunchedEffect
        scroll.scrollTo(scroll.maxValue)
    }
    // The copy acknowledgement shows for a moment, then fades away.
    LaunchedEffect(copied) {
        if (!copied) return@LaunchedEffect
        delay(1_600)
        copied = false
    }
    Column(
        modifier
            .fillMaxSize()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainer),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Транскрипция", style = MaterialTheme.typography.titleSmall, color = scheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(
                visible = copied,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
            ) {
                Text("Скопировано", style = MaterialTheme.typography.labelMedium, color = successColor())
            }
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(state.liveText))
                    copied = true
                },
                enabled = state.liveText.isNotBlank(),
                modifier = Modifier.semantics { contentDescription = "Скопировать текст" },
            ) {
                Icon(
                    painterResource(if (copied) R.drawable.ic_check_24 else R.drawable.ic_content_copy_24),
                    contentDescription = null,
                    tint = if (copied) successColor() else scheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                .pointerInput(Unit) {
                    detectTapGestures(onLongPress = { autoScroll = false }, onTap = { autoScroll = true })
                },
        ) {
            when {
                state.isFinishing && state.isCancelling ->
                    Text(
                        "Запись отменяется…",
                        Modifier.fillMaxSize(),
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                        color = scheme.onSurfaceVariant,
                    )
            state.liveText.isBlank() -> Column(Modifier.fillMaxSize()) {
                Text(
                    if (state.isPaused) "Запись на паузе" else "Начните говорить…",
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (state.isPaused) "Продолжите, чтобы надиктовать ещё" else "Текст появится автоматически",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
                else -> SelectionContainer {
                    Text(
                        annotated,
                        Modifier.fillMaxSize().verticalScroll(scroll),
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                        color = scheme.onSurface,
                    )
                }
            }
        }
    }
}

/** 48 dp circular tonal icon button with a caption, flanking the 80 dp record button. */
@Composable
internal fun RoundControlButton(
    iconRes: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = CircleShape,
            color = scheme.surfaceContainerHighest,
            contentColor = scheme.onSurface,
            modifier = Modifier.size(48.dp).semantics { contentDescription = label },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(painterResource(iconRes), contentDescription = null, modifier = Modifier.size(24.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f),
        )
    }
}

/** Finalized text takes the base colour; the still-partial tail is rendered in [partialColor]. */
private fun liveTranscript(committed: String, partial: String, partialColor: Color): AnnotatedString =
    buildAnnotatedString {
        append(committed)
        if (partial.isNotBlank()) {
            if (committed.isNotBlank()) append(" ")
            withStyle(SpanStyle(color = partialColor)) { append(partial) }
        }
    }

/** The 72 dp coral stop button with a breathing halo while the recording is live. */
@Composable
internal fun RecordButton(state: DictationUiState, onSave: () -> Unit, modifier: Modifier = Modifier) {
    val ring = rememberInfiniteTransition(label = "recordRing")
    val ringAlpha by ring.animateFloat(
        initialValue = 0f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(1_100, easing = LinearEasing), RepeatMode.Reverse),
        label = "ringAlpha",
    )
    Box(modifier, contentAlignment = Alignment.Center) {
        if (!state.isPaused && !state.isFinishing) {
            Box(Modifier.size(80.dp).clip(CircleShape).background(recordingColor().copy(alpha = ringAlpha)))
        }
        if (state.isFinishing) {
            CircularProgressIndicator(modifier = Modifier.size(32.dp))
        } else {
            Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(recordingColor())
                    .clickable(onClick = onSave)
                    .semantics { contentDescription = "Остановить и сохранить" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_stop_24), contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
            }
        }
    }
}

/** Pause while recording, resume while paused; the label doubles as the state description. */
@Composable
internal fun PauseResumeButton(
    isPaused: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = if (isPaused) onResume else onPause,
        enabled = enabled,
        modifier = modifier.semantics { contentDescription = if (isPaused) "Продолжить запись" else "Приостановить запись" },
    ) {
        Icon(
            painterResource(if (isPaused) R.drawable.ic_play_24 else R.drawable.ic_pause_24),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(if (isPaused) "Продолжить" else "Пауза")
    }
}

package com.example.speechnotes.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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

/** Coral tonal pill under the timer: a pulsing dot plus the current dictation phase. */
@Composable
internal fun StatusChip(state: DictationUiState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val label = when {
        state.isFinishing && state.isCancelling -> stringResource(R.string.common_canceling)
        state.isFinishing -> stringResource(R.string.dict_status_saving)
        state.isPaused -> stringResource(R.string.dict_button_pause)
        else -> stringResource(R.string.dict_status_recording)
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
    val languagesDescription = stringResource(R.string.dict_languages_cd)
    AssistChip(
        onClick = onOpen,
        modifier = modifier.heightIn(min = 32.dp).semantics { contentDescription = languagesDescription },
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
                    SpeechLanguageStatus.WaitingForSpeech -> stringResource(R.string.lang_waiting)
                    SpeechLanguageStatus.Detecting -> stringResource(R.string.lang_detecting)
                    SpeechLanguageStatus.Auto -> stringResource(R.string.lang_auto)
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
 * Rounded tonal transcript container (stringResource(R.string.transcript_title)) with the session speaker-separation toggle
 * and the copy action in its top-right corner, copy enabled only while there is text. The text
 * scrolls, supports selection and follows the newest words via auto-scroll, which a long press
 * suspends and a plain tap resumes, so reading or copying back does not fight the scroller.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranscriptWindow(
    state: DictationUiState,
    modifier: Modifier = Modifier,
    entitySpans: List<Pair<IntRange, androidx.compose.ui.text.SpanStyle>> = emptyList(),
    speakerTranscript: com.example.speechnotes.speech.diarization.SpeakerTranscript? = state.liveSpeakerTranscript,
    onToggleDiarization: (Boolean) -> Unit = {},
    onCopy: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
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
    var autoScroll by remember { mutableStateOf(true) }
    val scroll = rememberScrollState()
    LaunchedEffect(state.liveText, speakerTranscript) {
        if (!autoScroll) return@LaunchedEffect
        // Let the new text be measured before moving the viewport to the newest words.
        withFrameNanos { }
        if (!autoScroll || scroll.isScrollInProgress) return@LaunchedEffect
        scroll.scrollTo(scroll.maxValue)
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
            Text(stringResource(R.string.transcript_title), style = MaterialTheme.typography.titleSmall, color = scheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            if (state.diarizationAvailable) SpeakerToggle(state.diarizationActive, onToggleDiarization)
            val copyDescription = stringResource(R.string.transcript_copy_cd)
            IconButton(
                onClick = onCopy,
                enabled = state.liveText.isNotBlank(),
                modifier = Modifier.semantics { contentDescription = copyDescription },
            ) {
                Icon(
                    painterResource(R.drawable.ic_content_copy_24),
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp)
                .pointerInput(Unit) {
                    detectTapGestures(onLongPress = { autoScroll = false }, onTap = { autoScroll = true })
                },
        ) {
            when {
                state.isFinishing && state.isCancelling ->
                    Text(
                        stringResource(R.string.dict_canceling_body),
                        Modifier.fillMaxSize(),
                        style = MaterialTheme.typography.bodyLarge,
                        color = scheme.onSurfaceVariant,
                    )
            state.liveText.isBlank() -> Column(Modifier.fillMaxSize()) {
                Text(
                    if (state.isPaused) stringResource(R.string.dict_paused_title) else stringResource(R.string.dict_start_hint),
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (state.isPaused) stringResource(R.string.dict_paused_hint) else stringResource(R.string.dict_start_hint_sub),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
                else -> SelectionContainer {
                    // Without separation the utterances merge into one continuous text; with it,
                    // speaker turns keep their compact header (timecode or name) and 8 dp gaps.
                    val matchingTranscript = speakerTranscript?.takeIf {
                        state.diarizationActive && it.text == state.committedText && it.blocks.isNotEmpty()
                    }
                    val textLength = state.committedText.length
                    // Which block renders last decides where the not-yet-analyzed tail and the
                    // partial tail join inline instead of starting detached paragraphs.
                    var analyzedUntil = 0
                    var lastRenderedIndex = -1
                    matchingTranscript?.blocks?.forEachIndexed { index, block ->
                        val start = block.startOffset.coerceIn(analyzedUntil, textLength)
                        val end = block.endOffset.coerceIn(start, textLength)
                        if (end > start) {
                            analyzedUntil = end
                            lastRenderedIndex = index
                        }
                    }
                    if (matchingTranscript == null || lastRenderedIndex == -1) {
                        Text(
                            annotated,
                            Modifier.fillMaxSize().verticalScroll(scroll),
                            style = MaterialTheme.typography.bodyLarge,
                            color = scheme.onSurface,
                        )
                    } else {
                        Column(
                            Modifier.fillMaxSize().verticalScroll(scroll),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            var renderedUntil = 0
                            matchingTranscript.blocks.forEachIndexed { index, block ->
                                val start = block.startOffset.coerceIn(renderedUntil, textLength)
                                val end = block.endOffset.coerceIn(start, textLength)
                                if (start > renderedUntil) {
                                    Text(
                                        transcriptPart(state.committedText, renderedUntil, start, entitySpans),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = scheme.onSurface,
                                    )
                                }
                                if (end > start) {
                                    Column {
                                        SpeakerLine(matchingTranscript, block)
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            blockTranscript(state, start, end, index == lastRenderedIndex, analyzedUntil, entitySpans, partialColor),
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = scheme.onSurface,
                                        )
                                    }
                                    renderedUntil = end
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * "Спикер 1 · 00:11" header line of one utterance. A determined speaker shows the name; a span
 * that diarization has not reached yet renders as a bare timecode until the label arrives, and
 * only an analyzed span without a confident match says "Спикер не определён".
 */
@Composable
private fun SpeakerLine(
    transcript: com.example.speechnotes.speech.diarization.SpeakerTranscript,
    block: com.example.speechnotes.speech.diarization.SpeakerBlock,
) {
    val scheme = MaterialTheme.colorScheme
    val color = scheme.onSurfaceVariant
    val time = formatTranscriptTime(block.startMs)
    val labelState = transcript.labelState(block)
    if (labelState == com.example.speechnotes.speech.diarization.SpeakerLabelState.Pending) {
        Text(time, style = MaterialTheme.typography.bodySmall, color = color.copy(alpha = 0.7f))
        return
    }
    val name = when (labelState) {
        com.example.speechnotes.speech.diarization.SpeakerLabelState.Undefined -> stringResource(R.string.speaker_undefined)
        else -> block.speakerId?.let { transcript.names[it] ?: stringResource(R.string.speaker_name, it + 1) } ?: stringResource(R.string.speaker_undefined)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.labelMedium, color = color)
        Text(" · $time", style = MaterialTheme.typography.bodySmall, color = color.copy(alpha = 0.7f))
    }
}

/** 40 dp tonal circle (48 dp touch target): group on secondaryContainer when on, person off. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeakerToggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    val separationDescription = stringResource(R.string.diarization_title)
    val stateLabel = stringResource(if (checked) R.string.diarization_state_on else R.string.diarization_state_off)
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(stringResource(R.string.diarization_title)) } },
        state = rememberTooltipState(),
    ) {
        FilledTonalIconToggleButton(
            checked = checked,
            onCheckedChange = onChange,
            shape = CircleShape,
            colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
            modifier = Modifier.semantics {
                contentDescription = separationDescription
                stateDescription = stateLabel
            },
        ) {
            Icon(
                painterResource(if (checked) R.drawable.ic_group_24 else R.drawable.ic_person_24),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

private fun transcriptPart(
    text: String,
    start: Int,
    end: Int,
    entitySpans: List<Pair<IntRange, SpanStyle>>,
): AnnotatedString = buildAnnotatedString {
    append(text.substring(start, end))
    entitySpans.forEach { (range, style) ->
        val clippedStart = maxOf(start, range.first)
        val clippedEnd = minOf(end, range.last + 1)
        if (clippedStart < clippedEnd) addStyle(style, clippedStart - start, clippedEnd - start)
    }
}

/**
 * One utterance's text in the separated mode. For the last rendered block the not-yet-analyzed
 * committed tail and the still-partial recognition flow inline, so new speech reads as a
 * continuation of that utterance instead of a detached paragraph.
 */
private fun blockTranscript(
    state: DictationUiState,
    start: Int,
    end: Int,
    isLastRendered: Boolean,
    analyzedUntil: Int,
    entitySpans: List<Pair<IntRange, SpanStyle>>,
    partialColor: Color,
): AnnotatedString = buildAnnotatedString {
    append(state.committedText.substring(start, end))
    val textEnd = if (isLastRendered) analyzedUntil.coerceAtLeast(end) else end
    if (isLastRendered && analyzedUntil > end) append(state.committedText.substring(end, analyzedUntil))
    if (isLastRendered && state.partialText.isNotBlank()) {
        append(" ")
        withStyle(SpanStyle(color = partialColor)) { append(state.partialText) }
    }
    val spanLimit = if (isLastRendered) textEnd else end
    entitySpans.forEach { (range, style) ->
        val clippedStart = maxOf(start, range.first)
        val clippedEnd = minOf(spanLimit, range.last + 1)
        if (clippedStart < clippedEnd) addStyle(style, clippedStart - start, clippedEnd - start)
    }
}

private fun formatTranscriptTime(timeMs: Long): String {
    val seconds = timeMs.coerceAtLeast(0L) / 1_000L
    return "%02d:%02d".format(seconds / 60L, seconds % 60L)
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
                            val stopDescription = stringResource(R.string.dict_stop_cd)
                Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(recordingColor())
                    .clickable(onClick = onSave)
                    .semantics { contentDescription = stopDescription },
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
    val pauseDescription = stringResource(if (isPaused) R.string.dict_resume_cd else R.string.dict_pause_cd)
    TextButton(
        onClick = if (isPaused) onResume else onPause,
        enabled = enabled,
        modifier = modifier.semantics { contentDescription = pauseDescription },
    ) {
        Icon(
            painterResource(if (isPaused) R.drawable.ic_play_24 else R.drawable.ic_pause_24),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(if (isPaused) stringResource(R.string.common_continue) else stringResource(R.string.dict_button_pause))
    }
}

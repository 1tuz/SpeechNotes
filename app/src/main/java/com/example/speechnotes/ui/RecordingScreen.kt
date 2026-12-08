package com.example.speechnotes.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.speechnotes.R
import com.example.speechnotes.entities.EntitySystemAction
import com.example.speechnotes.speech.WaveformMeter
import kotlinx.coroutines.delay

/**
 * Dictation screen: a compact top bar with the language chip, centred 32 sp timer over a coral
 * status pill, the live waveform, the tonal transcript container and a symmetric control row
 * (Cancel · Save · Pause) — driven only by the active speech engine callbacks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecordingScreen(
    state: DictationUiState,
    waveform: WaveformMeter,
    error: String?,
    /** Screen-scoped host: confirmations sit over the transcript, never over the record controls. */
    snackbarHostState: SnackbarHostState,
    onOpenLanguages: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    /** Opens the stringResource(R.string.dict_fix_recognition) sheet for the last finalized piece. */
    onCorrectRecognition: () -> Unit,
    /** Entity actions (calendar, reminders, links) recognized in the stabilized transcript. */
    onEntityAction: (EntitySystemAction) -> Unit,
    /** Turns speaker separation on or off for this recording. */
    onToggleDiarization: (Boolean) -> Unit,
    /** One transient confirmation through the shared snackbar pipeline. */
    onMessage: (String) -> Unit,
) {
    BackHandler { if (!state.isFinishing) onSave() }
    val context = LocalContext.current
    // Android 13+ acknowledges copies with the system overlay; older versions need our snackbar.
    val copyTranscript: () -> Unit = {
        val text = state.liveText
        if (text.isNotBlank()) {
            val clip = ClipData.newPlainText(context.getString(R.string.dict_title), text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Private speech must not surface in the system clip preview or clipboard editors.
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) onMessage(context.getString(R.string.transcript_copied_snackbar))
        }
    }
    // Entities are recognized from the finalized pieces only, so partials never flicker the row.
    val entities = rememberDetectedEntities(state.committedText)
    val entitySpans = rememberEntitySpans(entities)
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.dict_title)) },
            navigationIcon = {
                IconButton(onClick = onCancel, enabled = !state.isFinishing) {
                    Icon(painterResource(R.drawable.ic_arrow_back_24), contentDescription = stringResource(R.string.dict_cancel_record_cd))
                }
            },
            windowInsets = WindowInsets(0),
            actions = {
                LanguageChip(
                    // Compact codes ("RU + EN") keep the top bar light; the sheet shows full names.
                    label = state.languages.allowed.joinToString(" + ") { it.substringBefore('-').uppercase() },
                    enabled = !state.isFinishing,
                    onOpen = onOpenLanguages,
                    modifier = Modifier.padding(end = 8.dp),
                )
            },
        )
        Column(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(10.dp))
            StatusChip(state)
            Spacer(Modifier.height(8.dp))
            ElapsedTimer(
                startedAtElapsedMillis = state.startedAtElapsedMillis,
                isPaused = state.isPaused,
                isFinishing = state.isFinishing,
            )
            LanguageStatusLine(
                status = state.languageStatus,
                modifier = Modifier.padding(top = 2.dp),
            )
            AudioWaveform(
                meter = waveform,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                color = recordingColor(),
                // Paused recordings freeze the frame clock, so the wave holds still.
                active = !state.isPaused && !state.isFinishing,
                height = 64.dp,
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                TranscriptWindow(
                    state,
                    Modifier.fillMaxSize(),
                    entitySpans = entitySpans,
                    speakerTranscript = state.liveSpeakerTranscript,
                    onToggleDiarization = onToggleDiarization,
                    onCopy = copyTranscript,
                )
                // Overlays the transcript's lower edge without shifting it or covering the controls.
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                )
            }
            error?.let {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_error_outline_24),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }
            // Recognition fixing is contextual: it appears only while there is transcript to fix.
            AnimatedVisibility(visible = state.liveText.isNotBlank() && state.pieces.isNotEmpty() && !state.isFinishing) {
                TextButton(
                    onClick = onCorrectRecognition,
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_spellcheck_24), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.dict_fix_recognition))
                }
            }
            // Contextual actions for what has already been recognized, above the recording controls.
            EntityContextBar(
                text = state.committedText,
                entities = entities,
                noteId = null,
                onSystemAction = onEntityAction,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.BottomCenter) {
                    RoundControlButton(
                        iconRes = R.drawable.ic_close_24,
                        label = stringResource(R.string.common_cancel),
                        enabled = !state.isFinishing,
                        onClick = onCancel,
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    RecordButton(state, onSave)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (state.isFinishing) stringResource(R.string.dict_status_saving) else stringResource(R.string.common_save),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.BottomCenter) {
                    RoundControlButton(
                        iconRes = if (state.isPaused) R.drawable.ic_play_24 else R.drawable.ic_pause_24,
                        label = if (state.isPaused) stringResource(R.string.common_continue) else stringResource(R.string.dict_button_pause),
                        enabled = !state.isFinishing,
                        onClick = if (state.isPaused) onResume else onPause,
                    )
                }
            }
        }
    }
}

/** Centred elapsed time in 32 sp tabular figures; paused stretches are subtracted. */
@Composable
private fun ElapsedTimer(
    startedAtElapsedMillis: Long,
    isPaused: Boolean,
    isFinishing: Boolean,
    modifier: Modifier = Modifier,
) {
    var elapsedSeconds by remember(startedAtElapsedMillis) { mutableLongStateOf(0L) }
    var pausedMillis by remember(startedAtElapsedMillis) { mutableLongStateOf(0L) }
    var pauseStartedAt by remember(startedAtElapsedMillis) { mutableStateOf<Long?>(null) }
    LaunchedEffect(isPaused, startedAtElapsedMillis) {
        val now = SystemClock.elapsedRealtime()
        if (isPaused) pauseStartedAt = now
        else pauseStartedAt?.let { started ->
            pausedMillis += now - started
            pauseStartedAt = null
        }
    }
    LaunchedEffect(startedAtElapsedMillis, isFinishing) {
        while (!isFinishing) {
            val pausedNow = pauseStartedAt?.let { SystemClock.elapsedRealtime() - it } ?: 0L
            elapsedSeconds =
                (SystemClock.elapsedRealtime() - startedAtElapsedMillis - pausedMillis - pausedNow)
                    .coerceAtLeast(0L) / 1_000L
            delay(250L)
        }
    }
    Text(
        formatDuration(elapsedSeconds),
        modifier = modifier,
        style = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/** mm:ss, switching to h:mm:ss after an hour. */
private fun formatDuration(totalSeconds: Long): String {
    val hours = totalSeconds / 3_600
    val minutes = totalSeconds / 60 % 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%02d:%02d".format(minutes, seconds)
}

package com.example.speechnotes.ui

import android.os.Build
import com.example.speechnotes.Note
import com.example.speechnotes.R
import com.example.speechnotes.markdown.MarkdownReadingDocument
import com.example.speechnotes.markdown.MarkdownReadingView
import com.example.speechnotes.markdown.EditorState
import com.example.speechnotes.markdown.MarkdownListEditor
import com.example.speechnotes.markdown.MarkdownListType
import com.example.speechnotes.markdown.rememberMarkdownLivePreviewPlanner
import com.example.speechnotes.markdown.rememberMarkdownLivePreviewTransformation
import com.example.speechnotes.ai.NoteTextAction
import com.example.speechnotes.ai.TextProcessingProgress
import com.example.speechnotes.speech.NoteDictationTargetSnapshot
import com.example.speechnotes.speech.PendingNoteDictationInsertion
import com.example.speechnotes.speech.NoteDictationInsertion
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.window.DialogProperties
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.layout.defaultMinSize

/** Model onboarding dialog and the theme/model colour helpers shared by settings screens. */
@Composable
internal fun ModelOnboardingDialog(
    cards: List<ModelCardUi>,
    allModelsInstalled: Boolean,
    onDownloadAll: () -> Unit,
    onStart: () -> Unit,
    onSkip: () -> Unit,
    themeMode: SpeechNotesThemeMode,
    palette: SpeechNotesPalette,
    dynamicColorEnabled: Boolean,
    onThemeModeChange: (SpeechNotesThemeMode) -> Unit,
    onPaletteChange: (SpeechNotesPalette) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
) {
    val busy = cards.any { it.progress != null || it.checking }
    val speech = cards.first()
    val totalBytes = cards.filter { !it.optional && !it.installed }.sumOf { it.expectedSizeBytes ?: 0L }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (allModelsInstalled) stringResource(R.string.onboarding_title_installed) else stringResource(R.string.onboarding_title_download)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (allModelsInstalled) stringResource(R.string.onboarding_subtitle_ready)
                    else stringResource(R.string.onboarding_subtitle_offline),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                cards.forEach { card ->
                    ModelOnboardingRow(card, enabled = !busy)
                    ModelSetupHint(card)
                }
                if (!allModelsInstalled) {
                    TextButton(onClick = onDownloadAll, enabled = !busy) {
                        Text(stringResource(R.string.onboarding_action_download_all, formatModelBytes(totalBytes)))
                    }
                }
                androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Text(stringResource(R.string.settings_section_appearance), style = MaterialTheme.typography.titleSmall)
                ThemeModeControls(themeMode, onThemeModeChange)
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_dynamic_colors)) },
                    supportingContent = { Text(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stringResource(R.string.settings_dynamic_colors_sub) else stringResource(R.string.settings_dynamic_colors_a12)) },
                    trailingContent = { Switch(checked = dynamicColorEnabled, onCheckedChange = onDynamicColorChange, enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
                if (!dynamicColorEnabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    PaletteStrip(palette, onPaletteChange)
                }
            }
        },
        confirmButton = {
            if (speech.installed) Button(onClick = onStart, enabled = !busy) { Text(stringResource(R.string.onboarding_action_start)) }
            else Button(onClick = speech.onDownload, enabled = !busy) {
                Text(if (busy) stringResource(R.string.home_models_downloading) else stringResource(R.string.mt_speech_only))
            }
        },
        dismissButton = { TextButton(onClick = onSkip, enabled = !busy) { Text(stringResource(R.string.common_later)) } },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    )
}

@Composable
internal fun ModelSetupHint(card: ModelCardUi) {
    if (!card.showInSetup) return
    if (card.installed || card.progress != null) return
    Text(stringResource(R.string.mt_setup), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One model in the onboarding dialog: what it costs and exactly where its installation stands. */
@Composable
private fun ModelOnboardingRow(card: ModelCardUi, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(card.icon), contentDescription = null, modifier = Modifier.size(24.dp), tint = modelCategoryColor(card.icon))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(card.title, style = MaterialTheme.typography.titleSmall)
            val statusText = when {
                card.installed -> stringResource(R.string.models_status_installed)
                card.checking -> stringResource(R.string.models_status_checking)
                card.progress != null && card.showInSetup -> stringResource(R.string.mt_installing, card.progress)
                card.progress != null -> if (card.progress >= 99) stringResource(R.string.models_status_checking) else stringResource(R.string.models_status_downloading, card.progress)
                card.queued -> stringResource(R.string.models_status_queued)
                card.error != null -> card.error
                else -> stringResource(R.string.models_status_not_installed)
            }
            Text(
                listOfNotNull(statusText, (card.installedSizeBytes ?: card.expectedSizeBytes)?.let(::formatModelBytes)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    card.installed -> modelSuccessColor()
                    card.queued -> MaterialTheme.colorScheme.onSurfaceVariant
                    card.error != null -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = if (card.error != null) Int.MAX_VALUE else 1,
            )
            if (card.checking) {
                androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
            } else if (!card.installed && card.progress != null) {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { card.progress / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                )
            }
        }
        when {
            card.installed -> Icon(
                painterResource(R.drawable.ic_check_24), contentDescription = null,
                modifier = Modifier.size(20.dp), tint = modelSuccessColor(),
            )
            card.progress == null && !card.checking && !card.queued -> TextButton(
                onClick = card.onDownload,
                enabled = enabled,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
            ) {
                Text(if (card.error != null) stringResource(R.string.common_retry) else stringResource(R.string.common_download), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThemeModeControls(themeMode: SpeechNotesThemeMode, onThemeModeChange: (SpeechNotesThemeMode) -> Unit) {
    val modes = listOf(SpeechNotesThemeMode.System, SpeechNotesThemeMode.Light, SpeechNotesThemeMode.Dark)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        modes.forEachIndexed { index, mode ->
            SegmentedButton(selected = themeMode == mode, onClick = { onThemeModeChange(mode) }, shape = SegmentedButtonDefaults.itemShape(index, modes.size)) { Text(mode.label(), maxLines = 1) }
        }
    }
}
@Composable
internal fun modelCategoryColor(icon: Int): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    // Four distinct muted hues: blue for TinyASR, lavender for Qwen, green for embeddings,
    // sandy for OCR — shared by the storage diagram, its legend and the card icons.
    val base = when (icon) {
        R.drawable.ic_shortcut_dictation -> if (dark) Color(0xFFA3C4DB) else Color(0xFF3B6480)
        R.drawable.ic_abc_24 -> if (dark) Color(0xFFD3BC8D) else Color(0xFF8C7434)
        R.drawable.ic_search_24 -> if (dark) Color(0xFFA6C4AE) else Color(0xFF3F684C)
        else -> if (dark) Color(0xFFC6B4DF) else Color(0xFF665982)
    }
    return androidx.compose.ui.graphics.lerp(base, MaterialTheme.colorScheme.primary, 0.1f)
}

@Composable
internal fun modelSuccessColor(): Color = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFF8EBFA5) else Color(0xFF386B50)
internal fun formatModelBytes(bytes: Long): String = "${Math.round(bytes / 1_000_000.0)} MB"

@Composable
private fun SpeechNotesThemeMode.label(): String = when (this) {
    SpeechNotesThemeMode.System -> stringResource(R.string.settings_theme_system)
    SpeechNotesThemeMode.Light -> stringResource(R.string.settings_theme_light)
    SpeechNotesThemeMode.Dark -> stringResource(R.string.settings_theme_dark)
}

package com.example.speechnotes.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.speechnotes.R
import com.example.speechnotes.ai.DiffKind
import com.example.speechnotes.ai.DiffSpan
import com.example.speechnotes.ai.NoteTextAction
import com.example.speechnotes.speech.dictionary.DictionaryRule
import com.example.speechnotes.speech.dictionary.RecognitionCorrector
import com.example.speechnotes.speech.languages.LanguageSelection
import com.example.speechnotes.speech.languages.RecognitionLanguages
import java.util.Date

enum class SaveStatus { SAVED, SAVING, ERROR }

/** Semantic success colour: a quiet green that stays readable on light and dark surfaces. */
@Composable
internal fun successColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFF93C0A6) else Color(0xFF3F6C50)

/** Material Symbols Rounded icon of the operation; auto_awesome stays the generic AI marker. */
internal fun NoteTextAction.iconRes(): Int = when (this) {
    NoteTextAction.PROOFREAD -> R.drawable.ic_spellcheck_24
    NoteTextAction.STRUCTURE -> R.drawable.ic_list_tree_24
    NoteTextAction.CHECKLIST -> R.drawable.ic_checklist_24
    NoteTextAction.SHORTEN -> R.drawable.ic_short_text_24
    NoteTextAction.TITLE -> R.drawable.ic_title_24
}

/** The operation named as it runs («Создаём чек-лист…») for progress surfaces. */
internal fun NoteTextAction.runningLabelRes(): Int = when (this) {
    NoteTextAction.PROOFREAD -> R.string.ai_progress_fixing
    NoteTextAction.STRUCTURE -> R.string.ai_progress_structuring
    NoteTextAction.CHECKLIST -> R.string.ai_progress_checklist
    NoteTextAction.SHORTEN -> R.string.ai_progress_shortening
    NoteTextAction.TITLE -> R.string.ai_progress_titling
}

/** Recording accent: a muted coral for the live indicator, the record button and the waveform. */
@Composable
internal fun recordingColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFFE5A18D) else Color(0xFFB95847)

/** Review diff colours: muted red for removals and green for additions, as tinted text backgrounds. */
internal data class DiffColors(
    val deletion: Color,
    val deletionBackground: Color,
    val insertion: Color,
    val insertionBackground: Color,
)

@Composable
internal fun diffColors(): DiffColors {
    val scheme = MaterialTheme.colorScheme
    val success = successColor()
    return DiffColors(
        deletion = lerp(scheme.onSurface, scheme.error, 0.7f),
        deletionBackground = scheme.errorContainer.copy(alpha = 0.38f),
        insertion = success,
        insertionBackground = success.copy(alpha = 0.16f),
    )
}

/** Date and time in the device locale and the user's 12/24-hour preference. */
internal fun formatListDate(context: Context, millis: Long): String =
    DateFormat.getDateFormat(context).format(Date(millis))

internal fun formatListTime(context: Context, millis: Long): String =
    DateFormat.getTimeFormat(context).format(Date(millis))

internal fun NoteTextAction.labelRes(): Int = when (this) {
    NoteTextAction.PROOFREAD -> R.string.ai_action_fix
    NoteTextAction.STRUCTURE -> R.string.ai_action_structure
    NoteTextAction.CHECKLIST -> R.string.ai_action_checklist
    NoteTextAction.SHORTEN -> R.string.ai_action_shorten
    NoteTextAction.TITLE -> R.string.ai_action_title
}

/** Small tonal capsule with an icon and 14 sp text: the editor's one indicator of whether the note is saved. */
@Composable
internal fun SaveStatusCapsule(status: SaveStatus, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val success = successColor()
    val container: Color
    val content: Color
    val label: String
    when (status) {
        SaveStatus.SAVED -> {
            container = lerp(scheme.surface, success, 0.16f)
            content = success
            label = stringResource(R.string.editor_save_state_saved)
        }
        SaveStatus.SAVING -> {
            container = scheme.secondaryContainer
            content = scheme.onSecondaryContainer
            label = stringResource(R.string.editor_save_state_saving)
        }
        SaveStatus.ERROR -> {
            container = scheme.errorContainer
            content = scheme.onErrorContainer
            label = stringResource(R.string.editor_save_state_error)
        }
    }
    Surface(modifier, shape = CircleShape, color = container) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (status) {
                SaveStatus.SAVING -> CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = content)
                SaveStatus.SAVED -> Icon(painterResource(R.drawable.ic_check_circle_24), contentDescription = null, modifier = Modifier.size(16.dp), tint = content)
                SaveStatus.ERROR -> Icon(painterResource(R.drawable.ic_error_outline_24), contentDescription = null, modifier = Modifier.size(16.dp), tint = content)
            }
            Text(label, style = TextStyle(fontSize = 14.sp, lineHeight = 18.sp), color = content, maxLines = 1)
        }
    }
}

/**
 * Compact Material 3 segmented control; the options are kept in the given order.
 */
@Composable
internal fun <T> SegmentedTabs(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    label: @Composable (T) -> String,
) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
            ) {
                Text(label(option), maxLines = 1)
            }
        }
    }
}

/** Text with review highlights: struck-through muted red for removals, green for additions. */
@Composable
internal fun DiffText(spans: List<DiffSpan>, modifier: Modifier = Modifier, collapseUnchanged: Boolean = false) {
    val colors = diffColors()
    val annotated = remember(spans, colors, collapseUnchanged) {
        buildAnnotatedString {
            fun deleted(start: Int, end: Int) {
                addStyle(SpanStyle(color = colors.deletion, background = colors.deletionBackground, textDecoration = TextDecoration.LineThrough), start, end)
            }
            fun inserted(start: Int, end: Int) {
                addStyle(SpanStyle(color = colors.insertion, background = colors.insertionBackground), start, end)
            }
            spans.forEach { span ->
                val text = span.text
                val pieces: List<Pair<String, DiffKind>> = if (collapseUnchanged && span.kind == DiffKind.UNCHANGED && text.length > COLLAPSE_AFTER) {
                    listOf(
                        text.take(COLLAPSE_KEEP) to DiffKind.UNCHANGED,
                        " … " to DiffKind.UNCHANGED,
                        text.takeLast(COLLAPSE_KEEP) to DiffKind.UNCHANGED,
                    )
                } else listOf(text to span.kind)
                pieces.forEach { (piece, kind) ->
                    val start = length
                    append(piece)
                    when (kind) {
                        DiffKind.DELETION -> deleted(start, length)
                        DiffKind.INSERTION -> inserted(start, length)
                        DiffKind.UNCHANGED -> Unit
                    }
                }
            }
        }
    }
    Text(annotated, modifier = modifier, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
}

private const val COLLAPSE_AFTER = 420
private const val COLLAPSE_KEEP = 120

/**
 * Allowed recognition languages and the start language. Unchecking the last language is ignored, so
 * one language always stays active; the start language is hidden while only one is allowed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanguageSelectionForm(
    selection: LanguageSelection,
    supported: List<String>,
    onChange: (LanguageSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.recognition_languages_allowed), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            supported.forEach { code ->
                val checked = code in selection.allowed
                FilterChip(
                    selected = checked,
                    onClick = {
                        val next = if (checked) selection.allowed - code else selection.allowed + code
                        if (next.isNotEmpty()) onChange(LanguageSelection.resolve(next, selection.startLanguage, supported))
                    },
                    label = { Text("${RecognitionLanguages.displayName(code)} · $code") },
                    leadingIcon = if (checked) ({
                        Icon(painterResource(R.drawable.ic_check_24), contentDescription = null, modifier = Modifier.size(18.dp))
                    }) else null,
                )
            }
        }
        if (!selection.single) {
            Text(stringResource(R.string.recognition_start_language), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            SegmentedTabs(
                options = selection.allowed,
                selected = selection.startLanguage,
                onSelect = { onChange(selection.copy(startLanguage = it)) },
                label = { RecognitionLanguages.displayName(it) },
            )
        }
    }
}

/** Language whitelist for one recording: a Material bottom sheet over [LanguageSelectionForm]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LanguagePickerSheet(
    selection: LanguageSelection,
    supported: List<String>,
    onChange: (LanguageSelection) -> Unit,
    onDismiss: () -> Unit,
    note: String? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.dict_languages_cd), style = MaterialTheme.typography.titleLarge)
            note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            LanguageSelectionForm(selection, supported, onChange)
        }
    }
}

/**
 * One recognition fix. By default only the chosen fragment changes; "Запомнить" also adds a rule to
 * the user dictionary for future dictation, "Заменить все" touches every match in the current text.
 * [onApply] returns an error text to show inline, or null when the fix was applied (sheet closes).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecognitionFixSheet(
    initialSource: String,
    existingRules: List<DictionaryRule>,
    onApply: (source: String, replacement: String, remember: Boolean, replaceAll: Boolean) -> String?,
    onDismiss: () -> Unit,
) {
    var source by rememberSaveable { mutableStateOf(initialSource) }
    var replacement by rememberSaveable { mutableStateOf("") }
    var rememberFix by rememberSaveable { mutableStateOf(true) }
    var replaceAll by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val normalizedSource = RecognitionCorrector.normalizePhrase(source)
    val normalizedReplacement = RecognitionCorrector.normalizePhrase(replacement)
    val ready = normalizedSource != null && normalizedReplacement != null && normalizedSource != normalizedReplacement

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.dict_fix_recognition), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = source,
                onValueChange = {
                    source = it
                    error = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.fix_recognized_label)) },
                minLines = 1,
                maxLines = 3,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            OutlinedTextField(
                value = replacement,
                onValueChange = {
                    replacement = it
                    error = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.fix_correct_label)) },
                minLines = 1,
                maxLines = 3,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            CheckboxRow(
                title = stringResource(R.string.fix_remember),
                checked = rememberFix,
                onCheckedChange = {
                    rememberFix = it
                    error = null
                },
            )
            CheckboxRow(
                title = stringResource(R.string.fix_replace_all_matches),
                checked = replaceAll,
                onCheckedChange = { replaceAll = it },
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = ready,
                    onClick = {
                        val fixedSource = normalizedSource
                        val fixedReplacement = normalizedReplacement
                        if (fixedSource != null && fixedReplacement != null && fixedSource != fixedReplacement) {
                            error = onApply(fixedSource, fixedReplacement, rememberFix, replaceAll)
                            if (error == null) onDismiss()
                        }
                    },
                ) { Text(stringResource(R.string.fix_action_apply)) }
            }
        }
    }
}

@Composable
private fun CheckboxRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        trailingContent = { Checkbox(checked = checked, onCheckedChange = onCheckedChange) },
        modifier = Modifier.clickable { onCheckedChange(!checked) },
    )
}

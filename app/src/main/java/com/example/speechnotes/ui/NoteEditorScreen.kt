package com.example.speechnotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.speechnotes.Note
import com.example.speechnotes.R
import com.example.speechnotes.ai.NoteTextAction
import com.example.speechnotes.entities.DetectedEntity
import com.example.speechnotes.entities.ContextChip
import com.example.speechnotes.entities.EntityCacheEntry
import com.example.speechnotes.entities.EntityLabels
import com.example.speechnotes.entities.EntitySystemAction
import com.example.speechnotes.markdown.EditorState
import com.example.speechnotes.markdown.MarkdownInlineStyles
import com.example.speechnotes.markdown.MarkdownListEditor
import com.example.speechnotes.markdown.MarkdownListType
import com.example.speechnotes.markdown.TaskGlyph

import com.example.speechnotes.markdown.rememberMarkdownLivePreviewPlanner
import com.example.speechnotes.markdown.rememberMarkdownLivePreviewTransformation
import com.example.speechnotes.speech.NoteDictationInsertion
import com.example.speechnotes.speech.NoteDictationTargetSnapshot
import com.example.speechnotes.speech.PendingNoteDictationInsertion
import com.example.speechnotes.speech.dictionary.DictionaryRule
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val AUTOSAVE_DELAY_MS = 650L
private const val UNDO_HISTORY_LIMIT = 32

/** Lines the list indent/outdent buttons apply to, as recognised by [MarkdownListEditor]. */
private val listItemLine = Regex("^([ \\t]*)([-+*]|[0-9]{1,9}[.)])( +)")

/**
 * The one Markdown editor every way of creating a note ends in. It is always editable and renders
 * Markdown through the live preview; the top app bar carries the save status capsule, pin, share and
 * overflow; the formatting toolbar is compact and contextual.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoteEditorScreen(
    note: Note,
    isTemporaryDraft: Boolean,
    aiAvailable: Boolean,
    dictationAvailable: Boolean,
    dictionaryRules: List<DictionaryRule>,
    dictationInsertion: PendingNoteDictationInsertion?,
    canRestoreAiOriginal: Boolean,
    /** Persisted entity recognition beside the note text; keeps relative dates frozen. */
    entityCache: EntityCacheEntry?,
    onEntityAction: (EntitySystemAction) -> Unit,
    onEntitiesResolved: (Long, String, List<DetectedEntity>) -> Unit,
    onBack: () -> Boolean,
    onSave: (String, String) -> Boolean,
    onPinChange: (Boolean) -> Unit,
    onShare: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onImproveText: (NoteTextAction, Int, Int) -> Unit,
    onStartRecordingInNote: (NoteDictationTargetSnapshot) -> Unit,
    onCompleteDictationInsertion: (Long, Long, String, String) -> Boolean,
    onConsumeDictationInsertion: (Long) -> Unit,
    /** Adds a dictionary rule; returns an error text to show inline, or null on success. */
    onAddDictionaryRule: (String, String) -> String?,
    onRestoreAiOriginal: () -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    var title by rememberSaveable(note.id) { mutableStateOf(note.title) }
    var body by rememberSaveable(note.id, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(note.text)) }
    // What was last sent to onSave; note values that differ from it were changed by the host.
    var lastSentTitle by remember(note.id) { mutableStateOf(note.title) }
    var lastSentText by remember(note.id) { mutableStateOf(note.text) }
    val undoHistory = remember(note.id) { mutableStateListOf(body) }
    var undoPosition by remember(note.id) { mutableIntStateOf(0) }
    val bodyFocusRequester = remember(note.id) { FocusRequester() }
    val livePreviewPlanner = rememberMarkdownLivePreviewPlanner()
    var bodyFocused by remember(note.id) { mutableStateOf(false) }

    // ---- Recognized entities ----
    // The persisted cache answers instantly and keeps "завтра" frozen from the note's own context;
    // the debounced live pass only runs once the text no longer matches what was cached.
    val cachedEntities = entityCache?.takeIf { it.matches(body.text) }?.entities
    val liveEntities = rememberDetectedEntities(body.text, enabled = cachedEntities == null)
    val entities = cachedEntities ?: liveEntities
    LaunchedEffect(entities, body.text) {
        if (entities.isNotEmpty()) {
            delay(500)
            onEntitiesResolved(note.id, body.text, entities)
        }
    }
    var tappedEntity by remember(note.id) { mutableStateOf<DetectedEntity?>(null) }
    val entitySpans = rememberEntitySpans(entities)
    val editorScope = rememberCoroutineScope()

    // Rebuilt whenever the caret moves or the field gains/loses focus: markup beside the caret stays
    // visible only while typing here, the rest is rendered.
    val livePreview = rememberMarkdownLivePreviewTransformation(
        livePreviewPlanner,
        body.selection,
        revealMarkup = bodyFocused,
        entitySpans = entitySpans,
    )
    // Checkbox glyphs rendered away from the caret are tap targets that flip `[ ]` / `[x]` in the source.
    val glyphPlan = remember(body.text, body.selection, bodyFocused) {
        livePreviewPlanner.plan(body.text, body.selection.start, body.selection.end, revealMarkup = bodyFocused)
    }
    var bodyLayout by remember(note.id) { mutableStateOf<TextLayoutResult?>(null) }
    val bodyScroll = rememberScrollState()

    var saveStatus by remember(note.id) { mutableStateOf(SaveStatus.SAVED) }
    var overflowOpen by remember(note.id) { mutableStateOf(false) }
    var deleteOpen by remember(note.id) { mutableStateOf(false) }
    var improveOpen by remember(note.id) { mutableStateOf(false) }
    var linkOpen by remember(note.id) { mutableStateOf(false) }
    var recognitionFixOpen by remember(note.id) { mutableStateOf(false) }

    val dirty = title != note.title || body.text != note.text
    val compact = LocalConfiguration.current.screenWidthDp < 600
    val showCapsule = !(isTemporaryDraft && note.title.isBlank() && note.text.isBlank())
    val caret = body.selection.start.coerceIn(0, body.text.length)
    val hasSelection = body.selection.length > 0
    val selectedText = body.text.substring(
        body.selection.min.coerceIn(0, body.text.length),
        body.selection.max.coerceIn(0, body.text.length),
    )
    val caretLine = body.text.substring(lineStart(body.text, caret), lineEnd(body.text, caret))
    val caretOnListItem = listItemLine.containsMatchIn(caretLine)

    fun changeBody(value: TextFieldValue) {
        if (value.text != body.text) {
            while (undoHistory.lastIndex > undoPosition) undoHistory.removeAt(undoHistory.lastIndex)
            undoHistory.add(value.copy(composition = null))
            if (undoHistory.size > UNDO_HISTORY_LIMIT) undoHistory.removeAt(0)
            undoPosition = undoHistory.lastIndex
        }
        body = value
    }

    /** [state] may differ from the field, e.g. the text right before an inserted line break. */
    fun applyEditOn(state: EditorState, edit: (EditorState) -> EditorState) {
        val result = edit(state)
        changeBody(body.copy(text = result.text, selection = TextRange(result.selectionStart, result.selectionEnd), composition = null))
    }

    fun applyEdit(edit: (EditorState) -> EditorState) =
        applyEditOn(EditorState(body.text, body.selection.start, body.selection.end), edit)

    fun saveIfDirty(): Boolean {
        if (!dirty) return true
        saveStatus = SaveStatus.SAVING
        val saved = onSave(title, body.text)
        lastSentTitle = title
        lastSentText = body.text
        saveStatus = if (saved) SaveStatus.SAVED else SaveStatus.ERROR
        return saved
    }

    fun goBack() {
        if (saveIfDirty() && !onBack()) saveStatus = SaveStatus.ERROR
    }

    fun insertLink(url: String) {
        val start = body.selection.min.coerceIn(0, body.text.length)
        val end = body.selection.max.coerceIn(0, body.text.length)
        val selected = body.text.substring(start, end)
        val label = selected.ifEmpty { "Текст" }
        val inserted = "[$label]($url)"
        val selection = if (selected.isEmpty()) TextRange(start + 1, start + 1 + label.length) else TextRange(start + inserted.length)
        changeBody(body.copy(text = body.text.replaceRange(start, end, inserted), selection = selection, composition = null))
    }

    /** Adds a checklist item at the end of the note from the entity "Создать задачу" flow. */
    fun insertTaskLine(taskTitle: String, dueMillis: Long?) {
        if (taskTitle.isBlank()) return
        val dueLabel = dueMillis?.let { millis ->
            val zone = java.time.ZoneId.systemDefault()
            val moment = java.time.Instant.ofEpochMilli(millis).atZone(zone)
            // Show the clock part only when the user actually picked a time, not midnight.
            val showTime = moment.hour != 0 || moment.minute != 0
            " (до " + EntityLabels.describe(millis, showTime, System.currentTimeMillis(), zone) + ")"
        } ?: ""
        val line = "- [ ] $taskTitle$dueLabel"
        val newText = if (body.text.isBlank()) line else body.text.trimEnd('\n', ' ') + "\n\n" + line
        changeBody(TextFieldValue(newText, TextRange(newText.length)))
        // The new line lands at the very end: give visible feedback and bring it into view,
        // otherwise a repeated creation looks like nothing happened.
        editorScope.launch {
            bodyScroll.animateScrollTo(Int.MAX_VALUE)
            snackbarHostState.showSnackbar("Задача добавлена в конец заметки")
        }
    }

    // The note parameter also changes after our own saves; adopt only genuine host-side updates
    // (a title made by the model, an AI change undone). A field with edits of its own that are not
    // saved yet keeps them: what the person is typing right now always wins.
    LaunchedEffect(note.title, note.text) {
        if (note.title != lastSentTitle && title == lastSentTitle) {
            title = note.title
            lastSentTitle = note.title
        }
        if (note.text != lastSentText && body.text == lastSentText) {
            val adoptedCaret = body.selection.min.coerceIn(0, note.text.length)
            changeBody(TextFieldValue(note.text, TextRange(adoptedCaret)))
            lastSentText = note.text
            // The host replaced the text wholesale; stale history would undo into the old body.
            undoHistory.clear()
            undoHistory.add(body)
            undoPosition = 0
        }
    }

    LaunchedEffect(title, body.text, note.title, note.text) {
        if (title == note.title && body.text == note.text) {
            saveStatus = SaveStatus.SAVED
        } else {
            saveStatus = SaveStatus.SAVING
            delay(AUTOSAVE_DELAY_MS)
            lastSentTitle = title
            lastSentText = body.text
            saveStatus = if (onSave(title, body.text)) SaveStatus.SAVED else SaveStatus.ERROR
        }
    }

    LaunchedEffect(dictationInsertion?.token, note.id) {
        val pending = dictationInsertion?.takeIf { it.target.noteId == note.id } ?: return@LaunchedEffect
        val result = NoteDictationInsertion.apply(pending.target, pending.transcript)
        if (result != null && title == pending.target.title && body.text == pending.target.body &&
            note.title == pending.target.title && note.text == pending.target.body &&
            onCompleteDictationInsertion(pending.token, note.id, pending.target.title, result.body)) {
            title = pending.target.title
            changeBody(TextFieldValue(result.body, TextRange(result.cursor)))
            lastSentTitle = pending.target.title
            lastSentText = result.body
            saveStatus = SaveStatus.SAVED
        }
        onConsumeDictationInsertion(pending.token)
    }

    LaunchedEffect(note.id) {
        if (isTemporaryDraft && note.title.isBlank() && note.text.isBlank()) bodyFocusRequester.requestFocus()
    }

    BackHandler { goBack() }

    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        TopAppBar(
            title = { if (showCapsule) SaveStatusCapsule(saveStatus) },
            // AppRoot already applies the safe-drawing insets; the bar must not add its own.
            windowInsets = WindowInsets(0, 0, 0, 0),
            navigationIcon = {
                IconButton(onClick = { goBack() }) {
                    Icon(painterResource(R.drawable.ic_arrow_back_24), contentDescription = "Назад")
                }
            },
            actions = {
                if (!compact) {
                    IconButton(onClick = { onPinChange(!note.pinned) }) {
                        Icon(
                            painterResource(if (note.pinned) R.drawable.ic_push_pin_24 else R.drawable.ic_push_pin_outline_24),
                            contentDescription = if (note.pinned) "Открепить заметку" else "Закрепить заметку",
                        )
                    }
                    IconButton(onClick = onShare) {
                        Icon(painterResource(R.drawable.ic_share_24), contentDescription = "Поделиться заметкой")
                    }
                }
                Box {
                    IconButton(onClick = { overflowOpen = true }) {
                        Icon(painterResource(R.drawable.ic_more_vert_24), contentDescription = "Дополнительные действия")
                    }
                    DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                        if (compact) {
                            DropdownMenuItem(
                                text = { Text(if (note.pinned) "Открепить заметку" else "Закрепить заметку") },
                                onClick = { overflowOpen = false; onPinChange(!note.pinned) },
                            )
                            DropdownMenuItem(
                                text = { Text("Поделиться заметкой") },
                                onClick = { overflowOpen = false; onShare() },
                            )
                        }
                        if (hasSelection) {
                            DropdownMenuItem(
                                text = { Text("Исправить распознавание") },
                                onClick = { overflowOpen = false; recognitionFixOpen = true },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Экспорт Markdown") },
                            onClick = { overflowOpen = false; onExport() },
                        )
                        if (canRestoreAiOriginal) {
                            DropdownMenuItem(
                                text = { Text("Восстановить оригинал") },
                                onClick = { overflowOpen = false; onRestoreAiOriginal() },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Удалить заметку", color = MaterialTheme.colorScheme.error) },
                            onClick = { overflowOpen = false; deleteOpen = true },
                        )
                    }
                }
            },
        )
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(start = 16.dp, end = 16.dp),
        ) {
            BasicTextField(
                value = title,
                onValueChange = { title = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                textStyle = MaterialTheme.typography.headlineSmall.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { inner ->
                    Box {
                        if (title.isEmpty()) {
                            Text(
                                "Название заметки",
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    }
                },
            )
            Spacer(Modifier.height(12.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
            BasicTextField(
                value = body,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                visualTransformation = livePreview,
                onTextLayout = { bodyLayout = it },
                onValueChange = { value ->
                    // Enter on a list item continues the list, even when the keyboard committed an
                    // autocorrect fix in the same edit. While the keyboard is still composing, its
                    // edit is applied untouched.
                    val current = EditorState(body.text, body.selection.start, body.selection.end)
                    val anchor = if (value.composition == null) {
                        MarkdownListEditor.lineBreakAnchor(current, value.text, value.selection.start, value.selection.end)
                    } else null
                    when {
                        anchor != null -> applyEditOn(anchor, MarkdownListEditor::enter)
                        value.composition == null && MarkdownListEditor.isEnterReplacement(current, value.text) ->
                            applyEdit(MarkdownListEditor::enter)
                        else -> changeBody(value)
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .focusRequester(bodyFocusRequester)
                    .onFocusChanged { bodyFocused = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Tab) {
                            applyEdit(if (event.isShiftPressed) MarkdownListEditor::outdent else MarkdownListEditor::indent)
                            true
                        } else false
                    }
                    .verticalScroll(bodyScroll)
                    .padding(top = 2.dp, bottom = 12.dp),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth()) {
                        if (body.text.isEmpty()) {
                            Text(
                                "Текст заметки",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    }
                },
            )
            // Invisible tap areas exactly over the rendered checkbox glyphs; tapping flips the box
            // in the source. Everything outside the glyphs reaches the text field untouched.
            val density = LocalDensity.current
            val layout = bodyLayout
            if (layout != null) {
                glyphPlan.taskGlyphs.forEach { glyph ->
                    // Hidden markup before the glyph shrinks the displayed text: map source → display.
                    val skippedBefore = glyphPlan.hidden
                        .filter { it.last < glyph.start }
                        .sumOf { it.last - it.first + 1 }
                    val transformedOffset = glyph.start - skippedBefore
                    if (transformedOffset >= layout.layoutInput.text.length) return@forEach
                    val rect = layout.getBoundingBox(transformedOffset)
                    val tapWidth = maxOf(with(density) { rect.width.toDp() }, 32.dp)
                    val tapHeight = maxOf(with(density) { rect.height.toDp() }, 32.dp)
                    Box(
                        Modifier
                            .offset {
                                IntOffset(
                                    (rect.center.x - with(density) { tapWidth.toPx() } / 2).roundToInt(),
                                    (rect.center.y - with(density) { tapHeight.toPx() } / 2 - bodyScroll.value).roundToInt(),
                                )
                            }
                            .size(tapWidth, tapHeight)
                            .semantics {
                                role = Role.Checkbox
                                contentDescription = if (glyph.checked) "Снять выполнение" else "Отметить выполненной"
                            }
                            .clickable {
                                applyEdit { state -> MarkdownListEditor.toggleTaskBox(state, glyph.start) ?: state }
                            },
                    )
                }
            }
            // Reading-mode tap targets over recognized entities, mirroring the checkbox glyphs.
            // While the field is focused they stay away: caret, selection and IME behave as usual,
            // and the chip row above the toolbar carries the actions instead.
            if (!bodyFocused && layout != null) {
                entities.forEach { entity ->
                    val skippedAt = { sourceOffset: Int ->
                        glyphPlan.hidden.filter { it.last < sourceOffset }.sumOf { it.last - it.first + 1 }
                    }
                    val displayStart = entity.start - skippedAt(entity.start)
                    val displayEnd = entity.end - skippedAt(entity.end)
                    if (displayEnd <= displayStart || displayEnd > layout.layoutInput.text.length) return@forEach
                    val startLine = layout.getLineForOffset(displayStart)
                    val endLine = layout.getLineForOffset((displayEnd - 1).coerceAtLeast(displayStart))
                    for (line in startLine..endLine) {
                        val left = layout.getLineLeft(line)
                        val right = layout.getLineRight(line)
                        val top = if (line == startLine) layout.getLineTop(startLine) else layout.getLineTop(line)
                        val bottom = if (line == endLine) layout.getLineBottom(endLine) else layout.getLineBottom(line)
                        val tapWidth = with(density) { (right - left).toDp() }.coerceAtLeast(32.dp)
                        val tapHeight = with(density) { (bottom - top).toDp() }.coerceAtLeast(28.dp)
                        val tapX = left * density.density
                        val tapY = top * density.density
                        Box(
                            Modifier
                                .offset {
                                    IntOffset(tapX.roundToInt(), (tapY - bodyScroll.value).roundToInt())
                                }
                                .size(tapWidth, tapHeight)
                                .semantics {
                                    contentDescription = "Распознано: " + entity.text.take(40) + ". Открыть действия"
                                }
                                .clickable { tappedEntity = entity },
                        )
                    }
                }
            }
            }
            if (hasSelection) {
                TextButton(onClick = { recognitionFixOpen = true }) {
                    Icon(painterResource(R.drawable.ic_spellcheck_24), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Исправить распознавание")
                }
            }
            // Contextual entity chips live right above the formatting toolbar; the editor column
            // already carries the IME insets, so the row appears above the keyboard.
            EntityContextBar(
                text = body.text,
                entities = entities,
                noteId = note.id,
                onSystemAction = onEntityAction,
                onCreateTask = ::insertTaskLine,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Formatting tools scroll; AI and dictation stay pinned outside the scroll so
                // neither of them is ever clipped by the viewport edge.
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                IconButton(onClick = { if (undoPosition > 0) body = undoHistory[--undoPosition] }, enabled = undoPosition > 0) {
                    Icon(painterResource(R.drawable.ic_undo_24), contentDescription = "Отменить")
                }
                IconButton(
                    onClick = { if (undoPosition < undoHistory.lastIndex) body = undoHistory[++undoPosition] },
                    enabled = undoPosition < undoHistory.lastIndex,
                ) {
                    Icon(painterResource(R.drawable.ic_redo_24), contentDescription = "Повторить")
                }
                // Text styles and lists live in two compact menus, keeping the bar on one row.
                Box {
                    var stylesMenuOpen by remember { mutableStateOf(false) }
                    IconButton(onClick = { stylesMenuOpen = true }) {
                        Icon(painterResource(R.drawable.ic_format_size_24), contentDescription = "Текстовые стили")
                    }
                    androidx.compose.material3.DropdownMenu(expanded = stylesMenuOpen, onDismissRequest = { stylesMenuOpen = false }) {
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Заголовок") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_format_size_24), contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { stylesMenuOpen = false; applyEdit(MarkdownInlineStyles::cycleHeading) },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Жирный") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_format_bold_24), contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { stylesMenuOpen = false; applyEdit { MarkdownInlineStyles.toggleInline(it.text, it.selectionStart, it.selectionEnd, "**") } },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Курсив") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_format_italic_24), contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { stylesMenuOpen = false; applyEdit { MarkdownInlineStyles.toggleInline(it.text, it.selectionStart, it.selectionEnd, "*") } },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Зачёркнутый") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_strikethrough_24), contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { stylesMenuOpen = false; applyEdit { MarkdownInlineStyles.toggleInline(it.text, it.selectionStart, it.selectionEnd, "~~") } },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Цитата") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_format_quote_24), contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { stylesMenuOpen = false; applyEdit(MarkdownInlineStyles::toggleQuote) },
                        )
                    }
                }
                Box {
                    var listsMenuOpen by remember { mutableStateOf(false) }
                    IconButton(onClick = { listsMenuOpen = true }) {
                        Icon(painterResource(R.drawable.ic_format_list_bulleted_24), contentDescription = "Списки")
                    }
                    androidx.compose.material3.DropdownMenu(expanded = listsMenuOpen, onDismissRequest = { listsMenuOpen = false }) {
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Маркированный") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_format_list_bulleted_24), contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { listsMenuOpen = false; applyEdit { MarkdownInlineStyles.toggleList(it, MarkdownListType.BULLET) } },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Нумерованный") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_format_list_numbered_24), contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { listsMenuOpen = false; applyEdit { MarkdownInlineStyles.toggleList(it, MarkdownListType.ORDERED) } },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Чек-лист") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_checklist_24), contentDescription = null, modifier = Modifier.size(20.dp)) },
                            onClick = { listsMenuOpen = false; applyEdit { MarkdownInlineStyles.toggleList(it, MarkdownListType.TASK) } },
                        )
                    }
                }
                IconButton(onClick = { linkOpen = true }) {
                    Icon(painterResource(R.drawable.ic_link_24), contentDescription = "Вставить ссылку")
                }
                if (caretOnListItem) {
                    IconButton(onClick = { applyEdit(MarkdownListEditor::outdent) }) {
                        Icon(painterResource(R.drawable.ic_outdent_24), contentDescription = "Уменьшить отступ")
                    }
                    IconButton(onClick = { applyEdit(MarkdownListEditor::indent) }) {
                        Icon(painterResource(R.drawable.ic_indent_24), contentDescription = "Увеличить отступ")
                    }
                }
                }
                if (aiAvailable) {
                    IconButton(onClick = { improveOpen = true }) {
                        Icon(painterResource(R.drawable.ic_sparkles_24), contentDescription = "Улучшить")
                    }
                }
                if (dictationAvailable) {
                    IconButton(onClick = {
                        if (saveIfDirty()) {
                            onStartRecordingInNote(
                                NoteDictationTargetSnapshot(note.id, title, body.text, body.selection.start, body.selection.end),
                            )
                        }
                    }) {
                        Icon(painterResource(R.drawable.ic_shortcut_dictation), contentDescription = "Диктовать в заметку")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (improveOpen) {
        ModalBottomSheet(onDismissRequest = { improveOpen = false }) {
            Text(
                if (hasSelection) "Улучшить выделенный текст" else "Улучшить заметку",
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleLarge,
            )
            NoteTextAction.entries.forEach { action ->
                ListItem(
                    headlineContent = { Text(action.label(), style = MaterialTheme.typography.bodyLarge) },
                    leadingContent = {
                        Icon(painterResource(action.iconRes()), contentDescription = null, modifier = Modifier.size(24.dp))
                    },
                    modifier = Modifier
                        .heightIn(min = 56.dp)
                        .clickable {
                            improveOpen = false
                            if (saveIfDirty()) {
                                onImproveText(
                                    action,
                                    if (hasSelection) body.selection.min else 0,
                                    if (hasSelection) body.selection.max else 0,
                                )
                            }
                        },
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(R.drawable.ic_sparkles_24),
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "Обработка на устройстве",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (recognitionFixOpen) {
        RecognitionFixSheet(
            initialSource = selectedText,
            existingRules = dictionaryRules,
            onApply = { source, replacement, rememberFix, replaceAll ->
                if (rememberFix) onAddDictionaryRule(source, replacement)?.let { return@RecognitionFixSheet it }
                val start = body.selection.min.coerceIn(0, body.text.length)
                val end = body.selection.max.coerceIn(0, body.text.length)
                val selection = body.text.substring(start, end)
                // The sheet's "Распознано" may be a shorter phrase of the selection; only that phrase changes.
                val target = source.trim().ifEmpty { selection }
                val corrected = if (selection.contains(target)) selection.replace(target, replacement) else replacement
                val updatedText = if (replaceAll) body.text.replace(target, replacement) else body.text.replaceRange(start, end, corrected)
                val newCaret = if (replaceAll) {
                    body.text.indexOf(target).let { if (it < 0) caret else it + replacement.length }
                } else {
                    start + corrected.length
                }
                changeBody(body.copy(text = updatedText, selection = TextRange(newCaret), composition = null))
                null
            },
            onDismiss = { recognitionFixOpen = false },
        )
    }
    if (linkOpen) {
        var linkUrl by rememberSaveable { mutableStateOf("") }
        var linkError by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { linkOpen = false },
            title = { Text("Вставить ссылку") },
            text = {
                OutlinedTextField(
                    value = linkUrl,
                    onValueChange = {
                        linkUrl = it
                        linkError = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Адрес ссылки") },
                    singleLine = true,
                    isError = linkError,
                    supportingText = if (linkError) ({ Text("Введите адрес ссылки") }) else null,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (linkUrl.isBlank()) {
                        linkError = true
                    } else {
                        linkOpen = false
                        insertLink(linkUrl)
                    }
                }) { Text("Добавить") }
            },
            dismissButton = { TextButton(onClick = { linkOpen = false }) { Text("Отмена") } },
        )
    }
    if (deleteOpen) AlertDialog(
        onDismissRequest = { deleteOpen = false },
        title = { Text("Удалить заметку?") },
        text = { Text("Заметка будет удалена. Её можно будет восстановить сразу после удаления.") },
        confirmButton = {
            TextButton(onClick = { deleteOpen = false; onDelete() }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { deleteOpen = false }) { Text("Отмена") } },
    )
    // A tap on an entity inside the reading-mode text opens the same sheet as its chip.
    tappedEntity?.let { entity ->
        EntityActionSheet(
            chip = ContextChip(entity, chipHeadline(entity), chipDetail(entity, System.currentTimeMillis()), null),
            noteId = note.id,
            onCreateTask = ::insertTaskLine,
            onDismiss = { tappedEntity = null },
            onSystemAction = onEntityAction,
            onCopy = { tappedEntity = null },
        )
    }
}

private fun lineStart(text: String, position: Int): Int = if (position == 0) 0 else text.lastIndexOf('\n', position - 1) + 1

private fun lineEnd(text: String, position: Int): Int = text.indexOf('\n', position).let { if (it < 0) text.length else it }

package com.example.speechnotes.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.speechnotes.R
import com.example.speechnotes.speech.dictionary.DictionaryRule
import com.example.speechnotes.speech.dictionary.RecognitionCorrector
import com.example.speechnotes.speech.languages.LanguageSelection
import com.example.speechnotes.speech.languages.RecognitionLanguages

/** Settings entry point: one Material 3 list with the logical sections, technical details one level down. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsHomeScreen(
    themeMode: SpeechNotesThemeMode,
    onThemeModeChange: (SpeechNotesThemeMode) -> Unit,
    dynamicColorEnabled: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
    palette: SpeechNotesPalette,
    creationBehavior: CreationBehavior,
    onCreationBehaviorChange: (CreationBehavior) -> Unit,
    recognition: LanguageSelection,
    dictionaryCount: Int,
    /** Already formatted, e.g. "2 из 3 установлены · 690 MB". */
    modelSummary: String,
    onOpen: (SettingsPage) -> Unit,
    onBack: () -> Unit,
    onPinDictation: () -> Unit,
    onPinNote: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        SettingsTopBar(title = "Настройки", onBack = onBack)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            SettingsSection("Оформление") {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    ThemeModeControls(themeMode, onThemeModeChange)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SettingsRow(
                        headline = "Динамичные цвета",
                        supporting = "Цвета системы Android",
                        trailing = { Switch(checked = dynamicColorEnabled, onCheckedChange = onDynamicColorChange) },
                    )
                }
                SettingsRow(
                    headline = "Палитра",
                    leading = R.drawable.ic_palette_24,
                    onClick = { onOpen(SettingsPage.Palettes) },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PaletteMiniature(palette)
                            Spacer(Modifier.width(12.dp))
                            Chevron()
                        }
                    },
                )
            }
            SettingsSection("Создание заметок") {
                CreationBehavior.entries.forEach { behavior ->
                    ListItem(
                        headlineContent = { Text(behavior.label()) },
                        trailingContent = { RadioButton(selected = creationBehavior == behavior, onClick = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable { onCreationBehaviorChange(behavior) },
                    )
                }
            }
            SettingsSection("Распознавание речи") {
                SettingsRow(
                    headline = RecognitionLanguages.label(recognition.allowed),
                    supporting = "Начальный язык: ${RecognitionLanguages.displayName(recognition.startLanguage)}",
                    leading = R.drawable.ic_language_24,
                    onClick = { onOpen(SettingsPage.Recognition) },
                    trailing = { Chevron() },
                )
            }
            SettingsSection("Словарь") {
                SettingsRow(
                    headline = "Исправления распознавания",
                    supporting = "Правил: $dictionaryCount",
                    leading = R.drawable.ic_menu_book_24,
                    onClick = { onOpen(SettingsPage.Dictionary) },
                    trailing = { Chevron() },
                )
            }
            SettingsSection("Локальные модели") {
                SettingsRow(
                    headline = "Модели",
                    supporting = modelSummary.takeIf(String::isNotBlank),
                    leading = R.drawable.ic_memory_24,
                    onClick = { onOpen(SettingsPage.Models) },
                    trailing = { Chevron() },
                )
            }
            SettingsSection("Быстрые действия") {
                SettingsRow(
                    headline = "Закрепить ярлык диктовки",
                    supporting = "Начать диктовку из меню значка приложения",
                    leading = R.drawable.ic_shortcut_dictation,
                    onClick = onPinDictation,
                )
                SettingsRow(
                    headline = "Закрепить ярлык новой заметки",
                    supporting = "Создать заметку из меню значка приложения",
                    leading = R.drawable.ic_edit_note_24,
                    onClick = onPinNote,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PaletteSelectionScreen(selected: SpeechNotesPalette, onSelect: (SpeechNotesPalette) -> Unit, onBack: () -> Unit) {
    // The grid scrolls itself; a scrollable Column around a lazy grid would measure it with infinite height.
    Column(Modifier.fillMaxSize()) {
        SettingsTopBar(title = "Палитра", onBack = onBack)
        PaletteGrid(selected = selected, onSelect = onSelect, modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp))
    }
}

/** "Распознавание речи": allowed languages and the start language, applied by the decoder itself. */
@Composable
internal fun RecognitionSettingsScreen(
    selection: LanguageSelection,
    supported: List<String>,
    onChange: (LanguageSelection) -> Unit,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        SettingsTopBar(title = "Распознавание речи", onBack = onBack)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            LanguageSelectionForm(selection, supported, onChange)
            Text(
                "Распознаватель работает только с разрешёнными языками. Изменение применяется к следующей записи.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "Словарь": recognition fixes with search, add, edit, enable/disable, delete, import and export. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DictionaryScreen(
    rules: List<DictionaryRule>,
    /** Return an error text to show inline, or null on success. */
    onAdd: (String, String) -> String?,
    onUpdate: (Long, String, String) -> String?,
    onRemove: (Long) -> Unit,
    onSetEnabled: (Long, Boolean) -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onBack: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<DictionaryRule?>(null) }
    var adding by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            SettingsTopBar(
                title = "Словарь",
                onBack = onBack,
                actions = {
                    IconButton(onClick = onImport) {
                        Icon(painterResource(R.drawable.ic_folder_open_24), contentDescription = "Импорт словаря")
                    }
                    IconButton(onClick = onExport) {
                        Icon(painterResource(R.drawable.ic_save_alt_24), contentDescription = "Экспорт словаря")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { adding = true }) {
                Icon(painterResource(R.drawable.ic_edit_note_24), contentDescription = "Добавить правило")
            }
        },
        // AppRoot already pads safe drawing insets; the FAB sits above the list's bottom content padding.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("Поиск по словарю") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_search_24), contentDescription = null) },
                singleLine = true,
            )
            val filtered = if (query.isBlank()) rules else rules.filter { rule ->
                rule.source.contains(query, ignoreCase = true) || rule.replacement.contains(query, ignoreCase = true)
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                if (filtered.isEmpty()) {
                    item {
                        Text(
                            if (rules.isEmpty()) "В словаре пока нет правил" else "Ничего не найдено",
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    items(filtered, key = { it.id }) { rule ->
                        ListItem(
                            headlineContent = { Text(rule.source) },
                            supportingContent = { Text("→ ${rule.replacement}") },
                            trailingContent = { Switch(checked = rule.enabled, onCheckedChange = { onSetEnabled(rule.id, it) }) },
                            modifier = Modifier.clickable { editing = rule },
                            colors = if (rule.enabled) {
                                ListItemDefaults.colors(containerColor = Color.Transparent)
                            } else {
                                ListItemDefaults.colors(
                                    containerColor = Color.Transparent,
                                    headlineColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    supportingColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
    if (adding || editing != null) {
        DictionaryRuleDialog(
            editing = editing,
            rules = rules,
            onAdd = onAdd,
            onUpdate = onUpdate,
            onRemove = onRemove,
            onDismiss = {
                adding = false
                editing = null
            },
        )
    }
}

/** "Локальные модели": what is really in use, real sizes and states, and a muted storage bar. */
@Composable
internal fun ModelManagementScreen(cards: List<ModelCardUi>, onBack: () -> Unit) {
    val busy = cards.any { it.progress != null || it.checking }
    val occupiedBytes = cards.sumOf { it.installedSizeBytes ?: 0L }
    Column(Modifier.fillMaxSize()) {
        SettingsTopBar(title = "Локальные модели", onBack = onBack)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (cards.any { it.installed }) ModelStorageSummary(cards, occupiedBytes)
            cards.forEach { card -> ModelCard(card, busy) }
        }
    }
}

/** Total occupied size with one segmented bar; every category keeps its muted model colour. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ModelStorageSummary(cards: List<ModelCardUi>, occupiedBytes: Long) {
    val installedCards = cards.filter { (it.installedSizeBytes ?: 0L) > 0L }
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Занято на устройстве · ${formatModelBytes(occupiedBytes)}",
                style = MaterialTheme.typography.titleSmall,
            )
            Row(
                Modifier.fillMaxWidth().height(8.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp)),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                installedCards.forEach { card ->
                    val bytes = card.installedSizeBytes ?: 0L
                    Box(
                        Modifier
                            .weight((bytes.coerceAtLeast(1L)).toFloat())
                            .fillMaxHeight()
                            .background(modelCategoryColor(card.icon)),
                    )
                }
            }
            // The legend wraps to extra lines on narrow screens instead of truncating a model name.
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                installedCards.forEach { card ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(8.dp).background(modelCategoryColor(card.icon), androidx.compose.foundation.shape.CircleShape))
                        Text(
                            card.category.orEmpty().substringBefore("·").trim(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** Common settings bar: back navigation, optional actions; insets come from AppRoot's safe drawing padding. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_arrow_back_24), contentDescription = "Назад")
            }
        },
        actions = actions,
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}

/** One settings group: a small primary label over one tonal container holding its items. */
@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(
            title,
            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Column(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainer),
            content = content,
        )
    }
}

/** Transparent list row inside a [SettingsSection] container, optionally clickable with a trailing widget. */
@Composable
private fun SettingsRow(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leading: Int? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = if (supporting != null) ({ Text(supporting) }) else null,
        leadingContent = if (leading != null) ({ Icon(painterResource(leading), contentDescription = null) }) else null,
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = if (onClick != null) modifier.clickable(onClick = onClick) else modifier,
    )
}

@Composable
private fun Chevron() {
    Icon(painterResource(R.drawable.ic_chevron_right_24), contentDescription = null)
}

/** Add/edit dialog of the dictionary; [editing] selects the edit mode. */
@Composable
private fun DictionaryRuleDialog(
    editing: DictionaryRule?,
    rules: List<DictionaryRule>,
    onAdd: (String, String) -> String?,
    onUpdate: (Long, String, String) -> String?,
    onRemove: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var source by remember(editing) { mutableStateOf(editing?.source.orEmpty()) }
    var replacement by remember(editing) { mutableStateOf(editing?.replacement.orEmpty()) }
    var dialogError by remember(editing) { mutableStateOf<String?>(null) }

    fun submit() {
        val localError = RecognitionCorrector.validate(source, replacement, rules, editing?.id)
        if (localError != null) {
            dialogError = localError
            return
        }
        val callbackError = if (editing != null) onUpdate(editing.id, source, replacement) else onAdd(source, replacement)
        if (callbackError == null) onDismiss() else dialogError = callbackError
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing == null) "Добавить правило" else "Изменить правило") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = source,
                    onValueChange = {
                        source = it
                        dialogError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Распознано") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = replacement,
                    onValueChange = {
                        replacement = it
                        dialogError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Правильно") },
                    singleLine = true,
                )
                dialogError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = { submit() }) { Text("Сохранить") } },
        dismissButton = {
            Row {
                if (editing != null) {
                    TextButton(onClick = { onRemove(editing.id); onDismiss() }) {
                        Text("Удалить", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Отмена") }
            }
        },
    )
}

/** One compact model card: identity, muted at-a-glance state; deletion lives in the overflow menu. */
@Composable
private fun ModelCard(card: ModelCardUi, busy: Boolean) {
    var confirmDelete by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(start = 16.dp, end = 4.dp, top = 14.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                painterResource(card.icon),
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = modelCategoryColor(card.icon),
            )
            Column(Modifier.weight(1f)) {
                Text(card.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!card.category.isNullOrBlank()) {
                    Text(
                        card.category,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (card.installed) {
                Box {
                    var menuOpen by remember { mutableStateOf(false) }
                    IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_more_vert_24), contentDescription = "Меню модели")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                            onClick = { menuOpen = false; confirmDelete = true },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_delete_24), contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                            },
                        )
                    }
                }
            } else {
                Button(
                    onClick = card.onDownload,
                    // One download at a time: while another model is busy the button would do nothing.
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 44.dp),
                ) {
                    Text("Скачать")
                }
            }
        }
        ModelCardStatus(card)
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Удалить «${card.title}»?") },
            text = {
                if (card.effectWhenRemoved.isNotBlank()) {
                    Text(card.effectWhenRemoved, style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; card.onDelete() }) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Отмена") } },
        )
    }
}

/** Current installation state of a model, told with one icon plus one muted line. */
@Composable
private fun ModelCardStatus(card: ModelCardUi) {
    when {
        card.installed -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
                painterResource(R.drawable.ic_check_circle_24),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = modelSuccessColor(),
            )
            Text(
                listOfNotNull("Установлено", card.installedSizeBytes?.let(::formatModelBytes)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        card.progress != null -> {
            Text(
                "Скачивание… ${card.progress} %",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinearProgressIndicator(progress = { card.progress / 100f }, modifier = Modifier.fillMaxWidth())
        }
        card.checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("Проверка файла…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        card.queued -> Text("В очереди", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        card.error != null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
                painterResource(R.drawable.ic_error_outline_24),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.error,
            )
            Text(card.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        else -> Text(
            card.expectedSizeBytes?.let { "Не установлено · ${formatModelBytes(it)} для загрузки" } ?: "Не установлено",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

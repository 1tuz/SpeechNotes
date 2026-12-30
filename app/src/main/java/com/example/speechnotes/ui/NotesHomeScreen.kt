package com.example.speechnotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.speechnotes.Note
import com.example.speechnotes.R

/** Selection ids survive configuration changes; the saver keeps the set bundle-friendly. */
private val selectionSaver = listSaver<Set<Long>, Long>(save = { it.toList() }, restore = { it.toSet() })

/**
 * Notes list with search and the creation menu. Pinned notes stay on top (the list arrives in
 * display order). A long press starts Android-style contextual selection: the top app bar then
 * shows the count and the actions, and the creation menu hides until selection ends.
 */
@Composable
internal fun NotesHomeScreen(
    notes: List<Note>,
    searchResults: List<Note>?,
    searchPreviews: Map<Long, String>,
    onSearchNotes: (String, Boolean) -> Unit,
    searchFocusRequest: Int,
    onSearchFocusConsumed: () -> Unit,
    creationBehavior: CreationBehavior,
    dictationAvailable: Boolean,
    importAvailable: Boolean,
    missingModels: List<String>,
    allModelsMissing: Boolean,
    modelsBusy: Boolean,
    onMenu: (() -> Unit)?,
    onTranslate: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenModels: () -> Unit,
    onStartDictation: () -> Unit,
    onCreateNote: () -> Unit,
    onImportImage: () -> Unit,
    onImportAudio: () -> Unit,
    onCaptureImage: () -> Unit = {},
    onSelectNote: (Long) -> Unit,
    onPinNotes: (List<Long>, Boolean) -> Unit,
    onShareNotes: (List<Long>, asMarkdownFile: Boolean) -> Unit,
    onCopyNotes: (List<Long>) -> Unit,
    onExportNotes: (List<Long>) -> Unit,
    onDeleteNotes: (List<Long>) -> Unit,
    snackbarHostState: androidx.compose.material3.SnackbarHostState,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    /** «По смыслу» re-ranks with EmbeddingGemma; «Точное совпадение» keeps the instant text hits. */
    var semanticSearch by rememberSaveable { mutableStateOf(true) }
    var selected by rememberSaveable(stateSaver = selectionSaver) { mutableStateOf(emptySet<Long>()) }
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(searchFocusRequest) {
        if (searchFocusRequest > 0) {
            searchFocus.requestFocus()
            onSearchFocusConsumed()
        }
    }
    BackHandler(enabled = selected.isNotEmpty()) { selected = emptySet() }
    // Notes deleted or filtered out elsewhere leave the selection with their row.
    LaunchedEffect(notes, selected) {
        val stale = selected.any { id -> notes.none { it.id == id } }
        if (stale) selected = selected.filter { id -> notes.any { it.id == id } }.toSet()
    }

    val visibleNotes = searchResults ?: notes
    val visibleIds = remember(visibleNotes) { visibleNotes.map(Note::id) }
    val selecting = selected.isNotEmpty()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            if (selecting) {
                SelectionTopBar(
                    selected = selected,
                    notes = notes,
                    onClose = { selected = emptySet() },
                    onPin = { pinned -> onPinNotes(selected.toList(), pinned) },
                    onShare = { asMarkdownFile -> onShareNotes(selected.toList(), asMarkdownFile) },
                    onCopy = { onCopyNotes(selected.toList()) },
                    onExport = { onExportNotes(selected.toList()) },
                    onDelete = {
                        onDeleteNotes(selected.toList())
                        selected = emptySet()
                    },
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onMenu != null) {
                        IconButton(onClick = onMenu) {
                            Icon(painterResource(R.drawable.ic_menu_24), stringResource(R.string.mt_menu))
                        }
                    }
                    val settingsDescription = stringResource(R.string.home_settings_cd)
                    Text("SpeechNotes", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.semantics { contentDescription = settingsDescription },
                    ) {
                        Icon(painterResource(R.drawable.ic_settings_24), contentDescription = null)
                    }
                }
                Spacer(Modifier.height(8.dp))
                // Filled Material SearchBar: tonal surface without an outline.
                val searchContainer = MaterialTheme.colorScheme.surfaceContainerHighest
                TextField(
                    value = searchQuery,
                    onValueChange = { query ->
                        searchQuery = query
                        onSearchNotes(query, semanticSearch)
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(searchFocus),
                    placeholder = { Text(stringResource(R.string.home_search_hint)) },
                    leadingIcon = {
                        Icon(
                            painterResource(R.drawable.ic_search_24),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingIcon = if (searchQuery.isNotEmpty()) ({
                        IconButton(onClick = { searchQuery = ""; onSearchNotes("", false) }) {
                            Icon(painterResource(R.drawable.ic_close_24), contentDescription = stringResource(R.string.home_search_clear))
                        }
                    }) else null,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = searchContainer,
                        unfocusedContainerColor = searchContainer,
                        focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        disabledIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    ),
                    shape = RoundedCornerShape(28.dp),
                    singleLine = true,
                )
                // Search mode chips, per the semantic-search concept: meaning-ordered or exact only.
                if (searchQuery.isNotBlank()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = semanticSearch,
                            onClick = {
                                semanticSearch = true
                                onSearchNotes(searchQuery, true)
                            },
                            label = { Text(stringResource(R.string.home_search_semantic)) },
                            leadingIcon = if (semanticSearch) ({
                                Icon(painterResource(R.drawable.ic_check_24), contentDescription = null, modifier = Modifier.size(18.dp))
                            }) else null,
                        )
                        FilterChip(
                            selected = !semanticSearch,
                            onClick = {
                                semanticSearch = false
                                onSearchNotes(searchQuery, false)
                            },
                            label = { Text(stringResource(R.string.home_search_exact)) },
                            leadingIcon = if (!semanticSearch) ({
                                Icon(painterResource(R.drawable.ic_check_24), contentDescription = null, modifier = Modifier.size(18.dp))
                            }) else null,
                        )
                    }
                }
                // Offline features stay reachable without models; this is the only pointer to where they are switched on.
                if (missingModels.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (allModelsMissing) stringResource(R.string.home_models_disabled_title) else stringResource(R.string.home_models_disabled_many, missingModels.joinToString(", ")),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    when {
                                        allModelsMissing -> stringResource(R.string.home_models_hint_many)
                                        missingModels.size == 1 -> stringResource(R.string.home_models_hint_one)
                                        else -> stringResource(R.string.home_models_hint_few)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = onOpenModels, enabled = !modelsBusy) { Text(if (modelsBusy) stringResource(R.string.home_models_downloading) else stringResource(R.string.common_download)) }
                        }
                    }
                }
            }
            if (visibleNotes.isEmpty()) {
                if (searchQuery.isNotBlank() && searchResults != null) {
                    SearchEmptyState(Modifier.weight(1f))
                } else {
                    EmptyNotesState(Modifier.weight(1f))
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(top = 16.dp, bottom = 140.dp),
                ) {
                    items(visibleNotes, key = { it.id }) { note ->
                        NoteRow(
                            note = note,
                            previewText = searchPreviews[note.id],
                            selecting = selecting,
                            isSelected = note.id in selected,
                            onClick = {
                                if (selecting) selected = toggleSelection(selected, note.id, visibleIds)
                                else onSelectNote(note.id)
                            },
                            onLongClick = {
                                if (!selecting) selected = setOf(note.id)
                                else if (note.id !in selected) selected = toggleSelection(selected, note.id, visibleIds)
                            },
                            onPin = { pinned -> onPinNotes(listOf(note.id), pinned) },
                            onShare = { onShareNotes(listOf(note.id), false) },
                            onDelete = { onDeleteNotes(listOf(note.id)) },
                        )
                    }
                }
            }
        }
        if (!selecting) {
            NoteCreationMenu(
                onWrite = onCreateNote,
                onRecord = onStartDictation,
                onTranslate = onTranslate,
                behavior = if (!dictationAvailable && creationBehavior == CreationBehavior.DICTATE) CreationBehavior.CHOOSE else creationBehavior,
                recordAvailable = dictationAvailable,
                importAvailable = importAvailable,
                onImportImage = onImportImage,
                onImportAudio = onImportAudio,
                captureAvailable = true,
                onCapture = onCaptureImage,
            )
        }
    }
}

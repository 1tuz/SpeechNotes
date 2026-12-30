package com.example.speechnotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.speechnotes.R

/**
 * Root of every screen. The activity owns the state and the actions; this composable only decides
 * which screen is on top, routes Back, and hosts the snackbar and the app-wide dialogs.
 */
@Composable
fun SpeechNotesApp(state: AppUiState, actions: AppActions) {
    SpeechNotesTheme(mode = state.themeMode, palette = state.palette, dynamicColor = state.dynamicColorEnabled) {
        val snackbarHostState = remember { SnackbarHostState() }
        val message = state.message
        LaunchedEffect(message?.id) {
            val current = message ?: return@LaunchedEffect
            // A newer confirmation replaces the visible one instead of queuing behind it.
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = if (current.actionLabel != null) {
                snackbarHostState.showSnackbar(message = current.text, actionLabel = current.actionLabel, duration = SnackbarDuration.Long)
            } else {
                snackbarHostState.showSnackbar(message = current.text, duration = SnackbarDuration.Short)
            }
            if (result == SnackbarResult.ActionPerformed) current.onAction?.invoke()
            actions.consumeMessage()
        }

        val note = state.selectedNoteId?.let { id -> state.notes.firstOrNull { it.id == id } }
        var translating by rememberSaveable { mutableStateOf(false) }
        val screen: String = when {
            state.audioImport != null -> "audio-import"
            state.imageImport != null -> "image-import"
            state.dictation != null -> "dictation"
            state.aiReview != null && !state.aiReview.isSelection -> "ai"
            state.settingsPage != null -> "settings:${state.settingsPage.name}"
            note != null -> "note"
            translating -> "translate"
            else -> "home"
        }
        BackHandler(enabled = state.settingsPage != null) {
            actions.openSettings(if (state.settingsPage == SettingsPage.Main) null else SettingsPage.Main)
        }
        BackHandler(enabled = state.languagePickerOpen) { actions.closeLanguagePicker() }
        // Back from a full-screen review leaves it; the fragments already processed stay resumable.
        BackHandler(enabled = state.aiReview?.isSelection == false) { actions.dismissAiReview() }
        BackHandler(enabled = state.audioImport != null) { actions.dismissAudioImport() }

        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                AnimatedContent(
                    targetState = screen,
                    transitionSpec = {
                        (fadeIn(tween(220)) + slideInHorizontally(tween(260)) { it / 10 })
                            .togetherWith(fadeOut(tween(120)))
                    },
                    label = "screen",
                ) { key ->
                    when {
                        key == "audio-import" -> state.audioImport?.let { audio ->
                            AudioFileImportScreen(
                                languages = state.languages.allowed,
                                startLanguage = state.languages.startLanguage,
                                correctionRules = state.dictionaryRules,
                                incomingUri = audio.uri,
                                onTranscript = actions::saveAudioTranscript,
                                onClose = actions::dismissAudioImport,
                                onEntityAction = actions::handleEntityAction,
                            )
                        }
                        key == "image-import" -> state.imageImport?.let { image ->
                            ImageImportScreen(
                                state = image,
                                ocrAvailable = state.ocrModelInstalled,
                                qwenAvailable = state.aiModelInstalled,
                                onEntityAction = actions::handleEntityAction,
                                onRotate = actions::rotateImportedImage,
                                onApplyCrop = actions::applyImportedImageCrop,
                                onChooseAnother = actions::chooseImageFromGallery,
                                onRetryOcr = actions::recognizeImportedImage,
                                onTextChange = actions::updateRecognizedImageText,
                                onImprovedTextChange = actions::updateImprovedImageText,
                                onImprove = actions::improveImportedImageText,
                                onCancelImprove = actions::cancelImportedImageImprovement,
                                onAcceptImprovement = actions::acceptImprovedImageText,
                                onRestoreOriginal = actions::restoreOriginalImageText,
                                onSave = actions::saveRecognizedImageNote,
                                onDismiss = actions::dismissImageImport,
                                onOpenModels = { actions.openSettings(SettingsPage.Models) },
                            )
                        }
                        key == "dictation" -> state.dictation?.let { dictation ->
                            RecordingScreen(
                                state = dictation,
                                waveform = state.waveform,
                                error = state.dictationError,
                                snackbarHostState = snackbarHostState,
                                onOpenLanguages = actions::openLanguagePicker,
                                onSave = actions::stopRecording,
                                onCancel = actions::cancelRecording,
                                onPause = actions::pauseRecording,
                                onResume = actions::resumeRecording,
                                onCorrectRecognition = actions::requestRecognitionFix,
                                onEntityAction = actions::handleEntityAction,
                                onToggleDiarization = actions::setSessionDiarization,
                                onMessage = actions::showMessage,
                            )
                        }
                        key == "ai" -> state.aiReview?.let { review ->
                            AiReviewScreen(
                                state = review,
                                onApply = actions::applyAiReview,
                                onDismiss = actions::dismissAiReview,
                                onRegenerate = actions::regenerateAiReview,
                                onResume = actions::resumeAiReview,
                                onCancelProcessing = actions::cancelAiProcessing,
                            )
                        }
                        key.startsWith("settings:") -> when (state.settingsPage) {
                            SettingsPage.Main -> SettingsHomeScreen(
                                themeMode = state.themeMode,
                                onThemeModeChange = actions::setThemeMode,
                                dynamicColorEnabled = state.dynamicColorEnabled,
                                onDynamicColorChange = actions::setDynamicColor,
                                palette = state.palette,
                                creationBehavior = state.creationBehavior,
                                onCreationBehaviorChange = actions::setCreationBehavior,
                                appLanguage = state.appLanguage,
                                onAppLanguageChange = actions::setAppLanguage,
                                recognition = state.languages,
                                dictionaryCount = state.dictionaryRules.count { it.enabled },
                                modelSummary = modelSummary(state.modelCards),
                                onOpen = actions::openSettings,
                                onBack = { actions.openSettings(null) },
                                onPinDictation = actions::pinDictationShortcut,
                                onPinNote = actions::pinNoteShortcut,
                            )
                            SettingsPage.Palettes -> PaletteSelectionScreen(selected = state.palette, onSelect = actions::setPalette, onBack = { actions.openSettings(SettingsPage.Main) })
                            SettingsPage.Recognition -> RecognitionSettingsScreen(
                                selection = state.languages,
                                supported = state.supportedLanguages,
                                onChange = actions::setLanguages,
                                diarizationInstalled = state.diarizationInstalled,
                                diarizationDownloadProgress = state.diarizationDownloadProgress,
                                diarizationError = state.diarizationError,
                                diarizationExpectedSize = state.diarizationExpectedSize,
                                onDownloadDiarization = actions::downloadDiarizationModel,
                                onCancelDiarizationDownload = actions::cancelDiarizationDownload,
                                onBack = { actions.openSettings(SettingsPage.Main) },
                            )
                            SettingsPage.Dictionary -> DictionaryScreen(
                                rules = state.dictionaryRules,
                                onAdd = actions::dictionaryAdd,
                                onUpdate = actions::dictionaryUpdate,
                                onRemove = actions::dictionaryRemove,
                                onSetEnabled = actions::dictionarySetEnabled,
                                onImport = actions::dictionaryImport,
                                onExport = actions::dictionaryExport,
                                onBack = { actions.openSettings(SettingsPage.Main) },
                            )
                            SettingsPage.Models -> ModelManagementScreen(cards = state.modelCards, onBack = { actions.openSettings(SettingsPage.Main) })
                            null -> Unit
                        }
                        key == "note" -> note?.let { current ->
                            NoteEditorScreen(
                                note = current,
                                isTemporaryDraft = current.id == state.temporaryDraftId,
                                aiAvailable = state.aiModelInstalled,
                                dictationAvailable = state.speechModelInstalled,
                                dictionaryRules = state.dictionaryRules,
                                dictationInsertion = state.dictationInsertion,
                                canRestoreAiOriginal = state.canRestoreAiOriginal && state.aiReview == null,
                                entityCache = state.entityCache,
                                speakerTranscript = state.speakerTranscript?.takeIf { it.text == current.text },
                                speakerProcessing = state.speakerProcessingNoteId == current.id,
                                onRenameSpeaker = { speakerId, name -> actions.renameSpeaker(current.id, speakerId, name) },
                                onAssignSpeaker = { blockIndex, speakerId -> actions.assignSpeaker(current.id, blockIndex, speakerId) },
                                onNewSpeaker = { blockIndex -> actions.newSpeaker(current.id, blockIndex) },
                                onMergeSpeakers = { sourceId, targetId -> actions.mergeSpeakers(current.id, sourceId, targetId) },
                                onSplitSpeakerBlock = { blockIndex, offset -> actions.splitSpeakerBlock(current.id, blockIndex, offset) },
                                onSeekSpeakerAudio = actions::seekSpeakerAudio,
                                onEntityAction = actions::handleEntityAction,
                                onEntitiesResolved = actions::persistEntities,
                                onBack = actions::backFromEditor,
                                onSave = { title, text -> actions.saveNote(current.id, title, text) },
                                onPinChange = { actions.setNotePinned(current.id, it) },
                                onShare = { actions.shareNote(current.id) },
                                onExport = { actions.exportNote(current.id) },
                                onDelete = { actions.deleteNote(current.id) },
                                onImproveText = { action, start, end -> actions.improveText(current.id, action, start, end) },
                                onStartRecordingInNote = actions::startRecordingInNote,
                                onCompleteDictationInsertion = actions::completeDictationInsertion,
                                onConsumeDictationInsertion = actions::consumeDictationInsertion,
                                onAddDictionaryRule = actions::dictionaryAdd,
                                onRestoreAiOriginal = actions::restoreAiOriginal,
                                snackbarHostState = snackbarHostState,
                            )
                        }
                        key == "translate" -> TranslationScreen(
                            state = state,
                            actions = actions,
                            onClose = { translating = false },
                        )
                        key == "home" -> HomeNavigation(
                            onTranslate = { translating = true },
                            onModels = { actions.openSettings(SettingsPage.Models) },
                            onSettings = { actions.openSettings(SettingsPage.Main) },
                        ) { openMenu ->
                            NotesHomeScreen(
                                onMenu = openMenu,
                                onTranslate = { translating = true },
                                notes = state.notes,
                                searchResults = state.searchResults,
                                searchPreviews = state.searchPreviews,
                                onSearchNotes = actions::searchNotes,
                                searchFocusRequest = state.searchFocusRequest,
                                onSearchFocusConsumed = actions::consumeSearchFocus,
                                creationBehavior = state.creationBehavior,
                                dictationAvailable = state.speechModelInstalled,
                                importAvailable = true,
                                missingModels = state.modelCards.filter { !it.optional && !it.installed }.map { it.title },
                                allModelsMissing = state.modelCards.any { !it.optional } && state.modelCards.none { !it.optional && it.installed },
                                modelsBusy = state.modelCards.any { !it.optional && (it.progress != null || it.checking) },
                                onOpenSettings = { actions.openSettings(SettingsPage.Main) },
                                onOpenModels = { actions.openSettings(SettingsPage.Models) },
                                onStartDictation = actions::startDictation,
                                onCreateNote = actions::createNote,
                                onImportImage = actions::importImage,
                                onImportAudio = actions::importAudio,
                                onCaptureImage = actions::captureImage,
                                onSelectNote = actions::selectNote,
                                onPinNotes = actions::pinNotes,
                                onShareNotes = actions::shareNotes,
                                onCopyNotes = actions::copyNotes,
                                onExportNotes = actions::exportNotes,
                                onDeleteNotes = actions::deleteNotes,
                                snackbarHostState = snackbarHostState,
                            )
                        }
                    }
                }

                // Sheets over whatever screen is on top.
                state.aiReview?.takeIf { it.isSelection }?.let { review ->
                    AiReviewScreen(
                        state = review,
                        onApply = actions::applyAiReview,
                        onDismiss = actions::dismissAiReview,
                        onRegenerate = actions::regenerateAiReview,
                        onResume = actions::resumeAiReview,
                        onCancelProcessing = actions::cancelAiProcessing,
                    )
                }
                if (state.languagePickerOpen && state.dictation != null) {
                    LanguagePickerSheet(
                        selection = state.dictation.languages,
                        supported = state.dictation.supportedLanguages,
                        onChange = actions::setLanguages,
                        onDismiss = actions::closeLanguagePicker,
                        note = stringResource(R.string.lang_picker_note),
                    )
                }
                state.recognitionFix?.takeIf { state.dictation != null }?.let { fix ->
                    RecognitionFixSheet(
                        initialSource = fix.initialSource,
                        existingRules = state.dictionaryRules,
                        onApply = actions::applyRecognitionFix,
                        onDismiss = actions::dismissRecognitionFix,
                    )
                }

                // On the dictation screen the host lives inside RecordingScreen, over the transcript.
                if (screen != "dictation") {
                    SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
                }
            }
        }

        if (state.dictationSetupOpen) {
            var playback by rememberSaveable { mutableStateOf(false) }
            var diarization by rememberSaveable { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = actions::dismissDictationSetup,
                title = { Text(stringResource(R.string.dict_source_title)) },
                text = {
                    Column {
                        Row(Modifier.fillMaxWidth().clickable { playback = false }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = !playback, onClick = { playback = false })
                            Text(stringResource(R.string.dict_source_microphone), Modifier.padding(start = 8.dp))
                        }
                        if (state.playbackCaptureAvailable) {
                            Row(Modifier.fillMaxWidth().clickable { playback = true }, verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = playback, onClick = { playback = true })
                                Text(stringResource(R.string.dict_source_playback), Modifier.padding(start = 8.dp))
                            }
                        }
                        if (playback) {
                            Text(
                                stringResource(R.string.dict_playback_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (state.diarizationInstalled) {
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.diarization_title), Modifier.weight(1f))
                                Switch(checked = diarization, onCheckedChange = { diarization = it })
                            }
                        } else {
                            TextButton(onClick = actions::openDictationModels) {
                                Text(stringResource(R.string.dict_source_get_diarization))
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { actions.confirmDictationSetup(playback, diarization && state.diarizationInstalled) }) {
                        Text(stringResource(R.string.dict_source_continue))
                    }
                },
                dismissButton = { TextButton(onClick = actions::dismissDictationSetup) { Text(stringResource(R.string.common_cancel)) } },
            )
        }
        if (state.showModelOnboarding) ModelOnboardingDialog(
            cards = state.modelCards.filter { !it.optional || it.showInSetup },
            allModelsInstalled = state.modelCards.any { !it.optional } && state.modelCards.filterNot { it.optional }.all { it.installed },
            onDownloadAll = actions::downloadAllModels,
            onStart = actions::dismissModelOnboarding,
            onSkip = actions::skipModelOnboarding,
            themeMode = state.themeMode,
            palette = state.palette,
            dynamicColorEnabled = state.dynamicColorEnabled,
            onThemeModeChange = actions::setThemeMode,
            onPaletteChange = actions::setPalette,
            onDynamicColorChange = actions::setDynamicColor,
        )
        state.recoverySnapshot?.let { snapshot ->
            AlertDialog(
                onDismissRequest = {},
                title = { Text(stringResource(R.string.recovery_dialog_title)) },
                text = { Text(stringResource(R.string.recovery_dialog_text)) },
                confirmButton = { TextButton(onClick = { actions.restoreRecovery(snapshot) }) { Text(stringResource(R.string.recovery_action_restore)) } },
                dismissButton = { TextButton(onClick = { actions.discardRecovery(snapshot) }) { Text(stringResource(R.string.common_delete)) } },
            )
        }
        state.storageError?.let { error ->
            AlertDialog(
                onDismissRequest = actions::dismissStorageError,
                title = { Text(stringResource(R.string.storage_error_title)) },
                text = { Text(stringResource(R.string.storage_error_details, error)) },
                confirmButton = { TextButton(onClick = actions::dismissStorageError) { Text(stringResource(R.string.common_ok)) } },
            )
        }
    }
}

/** "2 of 3 installed · 690 MB" for the settings row; the models screen has the details. */
@Composable
internal fun modelSummary(cards: List<ModelCardUi>): String {
    val installed = cards.count { it.installed }
    val bytes = cards.sumOf { it.installedSizeBytes ?: 0L }
    return if (cards.isEmpty()) "" else {
        val count = if (installed == cards.size) stringResource(R.string.models_all_installed)
        else stringResource(R.string.models_installed_count, installed, cards.size)
        if (bytes > 0L) "$count · ${formatModelBytes(bytes)}" else count
    }
}

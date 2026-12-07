package com.example.speechnotes

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import com.example.speechnotes.ai.AiUndoSnapshot
import com.example.speechnotes.ai.AiUndoSnapshotStore
import com.example.speechnotes.ai.LocalAiRuntime
import com.example.speechnotes.ai.NoteTextAction
import com.example.speechnotes.ai.TextProcessingCheckpointMode
import com.example.speechnotes.diagnostics.Diagnostics
import com.example.speechnotes.ocr.OcrEngine
import com.example.speechnotes.ocr.OcrModelKit
import com.example.speechnotes.imageimport.ImageImportProcessor
import com.example.speechnotes.share.NoteSharing
import com.example.speechnotes.share.safeFilename
import com.example.speechnotes.speech.DictationControls
import com.example.speechnotes.speech.DictationNotifications
import com.example.speechnotes.speech.DictationService
import com.example.speechnotes.speech.NoteDictationInsertion
import com.example.speechnotes.speech.NoteDictationTargetSnapshot
import com.example.speechnotes.speech.PendingNoteDictationInsertion
import com.example.speechnotes.speech.SpeechEngine
import com.example.speechnotes.speech.TranscriptParagraphs
import com.example.speechnotes.speech.WaveformMeter
import com.example.speechnotes.speech.dictionary.DictionaryRule
import com.example.speechnotes.speech.dictionary.RecognitionCorrector
import com.example.speechnotes.speech.dictionary.UserDictionaryStore
import com.example.speechnotes.speech.languages.LanguageSelection
import com.example.speechnotes.speech.languages.RecognitionLanguageSettings
import com.example.speechnotes.speech.languages.RecognitionLanguages
import com.example.speechnotes.speech.languages.SpeechLanguageStatus
import com.example.speechnotes.speech.native.AiModelDownloadManager
import com.example.speechnotes.speech.native.AiModelDownloadManager.Model
import com.example.speechnotes.speech.native.DictationRecoveryJournal
import com.example.speechnotes.speech.native.DictationRecoverySnapshot
import com.example.speechnotes.speech.native.ModelDownloadManager
import com.example.speechnotes.speech.native.TinyAsrEngine
import com.example.speechnotes.ui.AiReviewUiState
import com.example.speechnotes.ui.AppActions
import com.example.speechnotes.ui.AppUiState
import com.example.speechnotes.ui.AudioImportUiState
import com.example.speechnotes.ui.ImageCrop
import com.example.speechnotes.ui.ImageCropSelection
import com.example.speechnotes.ui.ImageImportUiState
import com.example.speechnotes.ui.CreationBehavior
import com.example.speechnotes.ui.DictationUiState
import com.example.speechnotes.ui.ModelCardUi
import com.example.speechnotes.ui.RecognitionFixUiState
import com.example.speechnotes.ui.SettingsPage
import com.example.speechnotes.ui.SpeechNotesApp
import com.example.speechnotes.ui.SpeechNotesPalette
import com.example.speechnotes.ui.SpeechNotesThemeMode
import com.example.speechnotes.ui.TranscriptPiece
import com.example.speechnotes.ui.UiMessage
import com.example.speechnotes.ui.transcriptText
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.io.File

/** Owns every piece of durable and transient state; the composables only render it and report actions. */
class MainActivity : ComponentActivity(), AppActions {
    private companion object {
        const val STATE_SELECTED_NOTE_ID = "state_selected_note_id"
        const val STATE_SETTINGS_PAGE = "state_settings_page"
        const val STATE_IMAGE_TEXT = "state_image_text"
        const val STATE_IMAGE_ORIGINAL_TEXT = "state_image_original_text"
        const val MAX_SAVED_IMAGE_TEXT_CHARS = 40_000
        const val STATE_CAMERA_OUTPUT_FILE = "state_camera_output_file"
        const val STATE_CAPTURED_IMAGE_FILE = "state_captured_image_file"
        const val STATE_IMAGE_URI = "state_image_uri"
        const val STATE_IMAGE_ROTATION = "state_image_rotation"
        const val STATE_IMAGE_CROP = "state_image_crop"
        const val STATE_IMAGE_CROP_RECT = "state_image_crop_rect"
        const val MODEL_LOG_TAG = "SpeechNotesModels"
        /** Titles come from the model; they are capped so a runaway answer cannot become a heading. */
        const val MAX_AUTO_TITLE_CHARS = 80
        /** Notes shorter than this are not worth a model run; their first line stands in for a title. */
        const val MIN_AUTO_TITLE_CHARS = 12
        const val TITLE_SUGGESTION_DELAY_MS = 800L
        private const val NOTIFICATION_PARTIAL_UPDATE_INTERVAL_MS = 1_200L
    }

    private lateinit var repository: NoteRepository
    private lateinit var speechEngine: SpeechEngine
    private var tinyAsrEngine: TinyAsrEngine? = null
    private var usingTinyAsr = false
    private lateinit var dictationJournal: DictationRecoveryJournal
    private var recoverySnapshot by mutableStateOf<DictationRecoverySnapshot?>(null)
    private var recoveryReadFailed = false
    private var isFinishingRecording by mutableStateOf(false)
    private lateinit var engineListener: SpeechEngine.Listener
    private lateinit var modelDownloadManager: ModelDownloadManager
    private lateinit var aiModelDownloadManager: AiModelDownloadManager
    private lateinit var localAiRuntime: LocalAiRuntime
    private lateinit var ocrEngine: OcrEngine
    private lateinit var dictionaryStore: UserDictionaryStore
    private lateinit var languageSettings: RecognitionLanguageSettings
    private val searchHandler = Handler(Looper.getMainLooper())
    private val titleHandler = Handler(Looper.getMainLooper())
    private var titleRequest: Runnable? = null
    private var searchGeneration = 0
    private var searchFocusRequest by mutableIntStateOf(0)
    private var searchResults by mutableStateOf<List<Note>?>(null)
    private var searchPreviews by mutableStateOf<Map<Long, String>>(emptyMap())
    /** Explains the meaning-ordered mode once, the first time semantic results actually arrive. */
    private var semanticSearchAnnounced = false
    private var aiUndoBefore by mutableStateOf<Note?>(null)
    private var aiUndoAfter by mutableStateOf<Note?>(null)
    private lateinit var aiUndoSnapshotStore: AiUndoSnapshotStore
    private var aiReview by mutableStateOf<AiReviewUiState?>(null)
    private var aiJobId: String? = null
    private var aiGeneration = 0
    private var titleGeneration = 0
    private val appPreferences by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private var modelInstalled by mutableStateOf(false)
    private var modelDownloadProgress by mutableStateOf<Int?>(null)
    private var modelDownloadError by mutableStateOf<String?>(null)
    private var qwenInstalled by mutableStateOf(false)
    private var embeddingInstalled by mutableStateOf(false)
    private var speechModelBytes by mutableStateOf<Long?>(null)
    private var qwenModelBytes by mutableStateOf<Long?>(null)
    private var embeddingModelBytes by mutableStateOf<Long?>(null)
    private var ocrInstalled by mutableStateOf(false)
    private var ocrModelBytes by mutableStateOf<Long?>(null)
    private val modelSizeExecutor = Executors.newSingleThreadExecutor { Thread(it, "model-size-check") }
    private var aiProgress by mutableStateOf<Map<Model, Int>>(emptyMap())
    private var aiErrors by mutableStateOf<Map<Model, String>>(emptyMap())
    private var recoveringModels by mutableStateOf<Set<Model>>(emptySet())
    /** True while "Скачать все" still has models to install one after another. */
    private var modelChainRunning by mutableStateOf(false)
    private var currentThemeMode by mutableStateOf(SpeechNotesThemeMode.System)
    private var themePalette by mutableStateOf(SpeechNotesPalette.Metal)
    private var dynamicColorEnabled by mutableStateOf(false)
    private var noteCreationBehavior by mutableStateOf(CreationBehavior.CHOOSE)
    private var showModelOnboarding by mutableStateOf(false)
    private var settingsPage by mutableStateOf<SettingsPage?>(null)
    private var message by mutableStateOf<UiMessage?>(null)
    private var messageId = 0L

    private var notes by mutableStateOf<List<Note>>(emptyList())
    private var draftId: Long? = null
    private var selectedId by mutableStateOf<Long?>(null)
    private var pendingDictationInsertion by mutableStateOf<PendingNoteDictationInsertion?>(null)
    private var dictationInsertionToken = 0L
    /** Notes still to save one after another through the system "create file" picker. */
    private var exportQueue: List<Note> = emptyList()

    // Recognition settings: what the decoder may output, and the rules applied to finalized text.
    private var languageSelection by mutableStateOf(LanguageSelection.DEFAULT)
    private var supportedLanguages by mutableStateOf(RecognitionLanguages.KNOWN)
    private var dictionaryRules by mutableStateOf<List<DictionaryRule>>(emptyList())
    /** Fixes made during the current recording; they also survive a later "replace" of the transcript. */
    private val sessionCorrections = mutableListOf<DictionaryRule>()
    private var sessionCorrectionId = -1L

    // The live dictation. Finalized pieces are what gets saved; [partialText] is still being revised.
    private var dictationPieces by mutableStateOf<List<TranscriptPiece>>(emptyList())
    private var partialText by mutableStateOf("")
    private var dictationError by mutableStateOf<String?>(null)
    private var isRecording by mutableStateOf(false)
    private var isCancellingRecording by mutableStateOf(false)
    private var recordingPaused by mutableStateOf(false)
    private var recordingStartedAtElapsedMillis by mutableStateOf(0L)
    private var voiceActivity by mutableStateOf(false)
    private var languagePickerOpen by mutableStateOf(false)
    private var recognitionFix by mutableStateOf<RecognitionFixUiState?>(null)
    private var recognitionFixCounter = 0L
    /** Languages of the recording in progress; settings changes apply to the next one. */
    private var recordingLanguages = LanguageSelection.DEFAULT
    /** Stabilized spoken-language state of the live recording, reported by the active engine. */
    private var dictationLanguageStatus by mutableStateOf<SpeechLanguageStatus>(SpeechLanguageStatus.WaitingForSpeech)
    /** Paused stretches of the live recording; the notification chronometer shifts by their total. */
    private var recordingPausedTotalMillis = 0L
    /** Throttle for live shade updates: partial results arrive every ~100 ms. */
    private var lastNotificationPartialUpdate = 0L
    private var recordingPausedAtElapsed: Long? = null
    /** Wall-clock anchor of the recording start: the notification chronometer counts from it. */
    private var recordingStartedAtWallMillis = 0L
    private var recordingTarget: NoteDictationTargetSnapshot? = null
    // One spike per 250 ms of audio: with a 7 dp pitch the wave streams right-to-left at a calm
    // ~28 dp/s, so it flows smoothly instead of twitching when the user speaks continuously.
    private val waveform = WaveformMeter()
    private var recordingStartHapticSent = false
    private var storageError by mutableStateOf<String?>(null)
    private var imageImport by mutableStateOf<ImageImportUiState?>(null)
    private var imageSourcePickerOpen by mutableStateOf(false)
    private var audioImport by mutableStateOf<AudioImportUiState?>(null)
    private var cameraOutputFile: File? = null
    private var imageImportGeneration = 0
    private var imageImproveJobId: String? = null
    private val imageImportExecutor = Executors.newSingleThreadExecutor { Thread(it, "image-import") }
    private lateinit var imagePickerLauncher: androidx.activity.result.ActivityResultLauncher<androidx.activity.result.PickVisualMediaRequest>
    private lateinit var audioImportLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private lateinit var cameraLauncher: androidx.activity.result.ActivityResultLauncher<Uri>
    private var capturedImageFile: File? = null

    // Recognized entities: the persisted cache beside the note text and the reminder planner.
    private lateinit var entityIndexStore: com.example.speechnotes.entities.EntityIndexStore
    private lateinit var reminderStore: com.example.speechnotes.entities.ReminderStore
    private var entityCache by mutableStateOf<com.example.speechnotes.entities.EntityCacheEntry?>(null)
    private val entityPersistHandler = Handler(Looper.getMainLooper())
    private var entityPersistRequest: Runnable? = null

    // The picker keeps its last directory, so several notes take one "Сохранить" each in that place.
    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument(NoteSharing.MARKDOWN_MIME),
    ) { uri -> onExportTargetChosen(uri) }

    private fun onExportTargetChosen(uri: Uri?) {
        val note = exportQueue.firstOrNull()
        // Cancelling one file cancels the rest of the queue.
        exportQueue = if (uri == null) emptyList() else exportQueue.drop(1)
        if (uri != null && note != null) exportTo(listOf(uri), listOf(note))
        exportQueue.firstOrNull()?.let { exportLauncher.launch("${safeFilename(it.title)}.md") }
    }

    private val dictionaryImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("Не удалось открыть файл")
        }.onSuccess { text ->
            val result = dictionaryStore.importText(text, merge = true)
            refreshDictionary()
            showMessage("Добавлено правил: ${result.added}, дубликатов: ${result.duplicates}, некорректных строк: ${result.invalid}")
        }.onFailure { showMessage("Не удалось импортировать словарь: ${it.message.orEmpty()}") }
    }

    private val dictionaryExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) runCatching {
            contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(dictionaryStore.exportText()) }
                ?: error("Не удалось открыть выбранный файл")
        }.onSuccess { showMessage("Словарь экспортирован") }
            .onFailure { showMessage("Не удалось экспортировать словарь: ${it.message.orEmpty()}") }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) startRecording() else {
            recordingTarget = null
            announceDictationIssue("Разрешите доступ к микрофону для диктовки")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraOutputFile = savedInstanceState?.getString(STATE_CAMERA_OUTPUT_FILE)?.let(::cacheImageFile)
        capturedImageFile = savedInstanceState?.getString(STATE_CAPTURED_IMAGE_FILE)?.let(::cacheImageFile)
        savedInstanceState?.getString(STATE_IMAGE_URI)?.let { uri ->
            val crop = runCatching { ImageCrop.valueOf(savedInstanceState.getString(STATE_IMAGE_CROP) ?: ImageCrop.Original.name) }.getOrDefault(ImageCrop.Original)
            val rect = savedInstanceState.getFloatArray(STATE_IMAGE_CROP_RECT)?.takeIf { it.size == 4 }?.let { ImageCropSelection(it[0], it[1], it[2], it[3]) }
            val restoredText = savedInstanceState.getString(STATE_IMAGE_TEXT)
            imageImport = ImageImportUiState(
                uri = Uri.parse(uri),
                rotation = savedInstanceState.getInt(STATE_IMAGE_ROTATION),
                crop = crop,
                cropSelection = rect,
                recognizing = restoredText == null,
                recognizedText = restoredText,
                originalRecognizedText = savedInstanceState.getString(STATE_IMAGE_ORIGINAL_TEXT) ?: restoredText,
            )
        }
        imagePickerLauncher = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) beginImageImport(uri)
        }
        // "Из аудиофайла" opens the system picker immediately; the import screen appears with a
        // real file and starts transcribing right away, no intermediate "choose a file" step.
        audioImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) audioImport = AudioImportUiState(uri)
        }
        cameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            val file = cameraOutputFile
            val uri = file?.let { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) }
            if (success && uri != null) {
                capturedImageFile?.delete()
                capturedImageFile = file
                beginImageImport(uri)
            } else file?.delete()
            cameraOutputFile = null
        }
        enableEdgeToEdge()
        Diagnostics.maybeRun(applicationContext, intent)
        repository = NoteRepository(this)
        dictationJournal = DictationRecoveryJournal(this)
        aiUndoSnapshotStore = AiUndoSnapshotStore(this)
        entityIndexStore = com.example.speechnotes.entities.EntityIndexStore(this)
        reminderStore = com.example.speechnotes.entities.ReminderStore(this)
        com.example.speechnotes.entities.ReminderStore.ensureChannel(applicationContext)
        dictionaryStore = UserDictionaryStore(this)
        languageSettings = RecognitionLanguageSettings(this)
        languageSelection = languageSettings.load()
        dictionaryRules = dictionaryStore.rules()
        val loaded = repository.loadWithStatus()
        notes = loaded.notes
        val restoredDraft = loaded.draft
        storageError = loaded.errorMessage
        refreshDictationRecovery()
        if (restoredDraft != null && notes.none { it.id == restoredDraft.id }) {
            draftId = restoredDraft.id
            notes = listOf(restoredDraft) + notes
        } else if (restoredDraft != null) runCatching { repository.clearDraft() }
        restoreStoredAiUndo()
        selectedId = savedInstanceState?.let { state ->
            if (state.containsKey(STATE_SELECTED_NOTE_ID)) {
                state.getLong(STATE_SELECTED_NOTE_ID).takeIf { id -> notes.any { it.id == id } }
            } else null
        } ?: restoredDraft?.id
        selectedId?.let(::loadEntityCache)
        settingsPage = savedInstanceState?.getString(STATE_SETTINGS_PAGE)?.let { name ->
            SettingsPage.entries.firstOrNull { it.name == name }
        }
        modelDownloadManager = ModelDownloadManager(this)
        aiModelDownloadManager = AiModelDownloadManager(this)
        localAiRuntime = LocalAiRuntime(this)
        modelInstalled = modelDownloadManager.isInstalled()
        qwenInstalled = aiModelDownloadManager.isInstalled(Model.QWEN_CORRECTION)
        embeddingInstalled = aiModelDownloadManager.isInstalled(Model.EMBEDDING_SEARCH)
        ocrInstalled = OcrModelKit.isInstalled(aiModelDownloadManager)
        ocrEngine = OcrEngine(this, aiModelDownloadManager)
        recoverFinishedDownloads()
        refreshInstalledModelSizes()
        showModelOnboarding = !appPreferences.getBoolean("model_onboarding_seen", false)
        currentThemeMode = SpeechNotesThemeMode.fromPreference(appPreferences.getString("theme_mode", "system"))
        themePalette = if (appPreferences.contains("theme_palette")) {
            SpeechNotesPalette.fromId(appPreferences.getString("theme_palette", null))
        } else {
            val isExistingInstall = notes.isNotEmpty() || appPreferences.getBoolean("model_onboarding_seen", false)
            (if (isExistingInstall) SpeechNotesPalette.Obsidium else SpeechNotesPalette.Metal).also { palette ->
                appPreferences.edit().putString("theme_palette", palette.id).apply()
            }
        }
        dynamicColorEnabled = appPreferences.getBoolean("dynamic_color", false)
        noteCreationBehavior = runCatching { CreationBehavior.valueOf(appPreferences.getString("creation_behavior", "CHOOSE") ?: "CHOOSE") }.getOrDefault(CreationBehavior.CHOOSE)
        val callbacks = object : SpeechEngine.Listener, TinyAsrEngine.Listener {
            override fun onVoiceActivityChanged(isSpeech: Boolean) {
                voiceActivity = isSpeech
            }

            override fun onAudioLevelChanged(level: Float) {
                // A plain meter read by the waveform Canvas: an audio window never recomposes.
                waveform.push(level, SystemClock.elapsedRealtime())
            }

            override fun onRecordingStarted() {
                if (isRecording && !isFinishingRecording && !recordingStartHapticSent) {
                    recordingStartHapticSent = true
                    performRecordingHaptic()
                }
            }

            override fun onPartialResult(text: String) {
                partialText = text
                dictationError = null
                // The shade text grows during continuous speech; final segments land only on pauses.
                val now = SystemClock.elapsedRealtime()
                if (now - lastNotificationPartialUpdate >= NOTIFICATION_PARTIAL_UPDATE_INTERVAL_MS) {
                    lastNotificationPartialUpdate = now
                    updateDictationNotification()
                }
            }

            override fun onFinalResult(text: String) {
                appendTranscript(text)
            }

            override fun onReplaceResult(text: String) {
                dictationPieces = splitParagraphs(corrected(text))
                partialText = ""
                dictationError = null
                updateDictationNotification()
            }

            override fun onLanguageStatusChanged(status: SpeechLanguageStatus) {
                dictationLanguageStatus = status
                DictationNotifications.setLanguageStatus(status)
                updateDictationNotification()
            }

            override fun onLanguageFallback(languageTag: String) {
                showMessage("Системное распознавание работает только на языке устройства")
            }

            override fun onError(errorCode: Int, message: String) {
                if (errorCode == SpeechRecognizer.ERROR_NO_MATCH ||
                    errorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) return
                dictationError = when (errorCode) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет доступа к микрофону"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "Сервис распознавания недоступен. Проверьте подключение или офлайн-модель."
                    else -> "Ошибка распознавания: $message"
                }
                if (errorCode == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
                    errorCode == SpeechRecognizer.ERROR_CLIENT) stopRecording()
            }
        }
        engineListener = callbacks
        speechEngine = SpeechEngine(this, callbacks)
        if (TinyAsrEngine.isAvailable() && modelInstalled) {
            createTinyAsrEngine()
            probeEngineLanguages()
        }

        setContent {
            val isDark = when (currentThemeMode) {
                SpeechNotesThemeMode.System -> isSystemInDarkTheme()
                SpeechNotesThemeMode.Light -> false
                SpeechNotesThemeMode.Dark -> true
            }
            SideEffect {
                val systemBarColor = if (dynamicColorEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (if (isDark) dynamicDarkColorScheme(this@MainActivity) else dynamicLightColorScheme(this@MainActivity)).surface.toArgb()
                } else {
                    (if (isDark) themePalette.dark else themePalette.light).background.toArgb()
                }
                @Suppress("DEPRECATION")
                window.statusBarColor = systemBarColor
                @Suppress("DEPRECATION")
                window.navigationBarColor = systemBarColor
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                }
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
            SpeechNotesApp(state = uiState(), actions = this)
        }
        val hasRestoredDraft = draftId != null
        modelSizeExecutor.execute { runCatching { ShortcutNavigation.setDraftShortcutAvailable(applicationContext, hasRestoredDraft) } }
        if (savedInstanceState == null) {
            if (!routeIncomingImage(intent) && !routeReminder(intent)) routeShortcut(intent)
        } else if (imageImport?.recognizedText == null) {
            // If no compact OCR result was saved, restart only after the OCR engine and models exist.
            recognizeImportedImage()
        }
    }

    /** A reminder tap routes straight into the note the reminder came from. */
    private fun routeReminder(intent: Intent?): Boolean {
        if (intent?.action != com.example.speechnotes.entities.ReminderReceiver.ACTION_OPEN_REMINDER) return false
        val noteId = intent.getLongExtra(com.example.speechnotes.entities.ReminderReceiver.EXTRA_NOTE_ID, -1L)
        if (noteId >= 0 && notes.any { it.id == noteId }) {
            selectedId = noteId
            settingsPage = null
        }
        return true
    }

    private fun uiState() = AppUiState(
        notes = notes,
        selectedNoteId = selectedId,
        temporaryDraftId = draftId,
        dictation = if (isRecording) DictationUiState(
            pieces = dictationPieces,
            partialText = partialText,
            isFinishing = isFinishingRecording,
            isCancelling = isCancellingRecording,
            startedAtElapsedMillis = recordingStartedAtElapsedMillis,
            voiceActivity = voiceActivity,
            isPaused = recordingPaused,
            languages = recordingLanguages,
            supportedLanguages = supportedLanguages,
            languageStatus = dictationLanguageStatus,
        ) else null,
        dictationError = dictationError,
        languagePickerOpen = languagePickerOpen,
        settingsPage = settingsPage,
        aiReview = aiReview,
        recognitionFix = recognitionFix,
        message = message,
        dictionaryRules = dictionaryRules,
        languages = languageSelection,
        supportedLanguages = supportedLanguages,
        modelCards = modelCards(),
        speechModelInstalled = modelInstalled && TinyAsrEngine.isAvailable(),
        ocrModelInstalled = ocrInstalled && OcrModelKit.isSupported(),
        aiModelInstalled = qwenInstalled,
        showModelOnboarding = showModelOnboarding,
        themeMode = currentThemeMode,
        palette = themePalette,
        dynamicColorEnabled = dynamicColorEnabled,
        creationBehavior = noteCreationBehavior,
        searchResults = searchResults,
        searchPreviews = searchPreviews,
        searchFocusRequest = searchFocusRequest,
        dictationInsertion = pendingDictationInsertion,
        canRestoreAiOriginal = aiUndoAfter?.let { after ->
            selectedId == after.id && notes.any { it.id == after.id && it.title == after.title && it.text == after.text }
        } == true,
        recoverySnapshot = recoverySnapshot,
        storageError = storageError,
        waveform = waveform,
        imageImport = imageImport,
        imageSourcePickerOpen = imageSourcePickerOpen,
        audioImport = audioImport,
        entityCache = entityCache,
    )

    private fun showMessage(text: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        message = UiMessage(++messageId, text, actionLabel, onAction)
    }

    override fun consumeMessage() {
        message = null
    }

    private fun createTinyAsrEngine() {
        tinyAsrEngine?.release()
        tinyAsrEngine = TinyAsrEngine(
            this,
            engineListener as TinyAsrEngine.Listener,
            languages = languageSelection.allowed,
            startLanguage = languageSelection.startLanguage,
            correctionRules = activeCorrectionRules(),
        )
    }

    /** Asks the installed model which languages it really decodes, so the settings never offer more. */
    private fun probeEngineLanguages() {
        tinyAsrEngine?.probeLanguages { reported ->
            if (isFinishing || isDestroyed) return@probeLanguages
            Log.i(MODEL_LOG_TAG, "model decodes: ${reported.joinToString(",")}")
            val known = RecognitionLanguages.KNOWN
            val decoded = if (reported.isEmpty()) known else reported
            supportedLanguages = known.filter(decoded::contains) + decoded.filterNot(known::contains)
            languageSelection = LanguageSelection.resolve(
                languageSelection.allowed.filter(supportedLanguages::contains),
                languageSelection.startLanguage,
                supportedLanguages,
            )
        }
    }

    private fun activeCorrectionRules(): List<DictionaryRule> = dictionaryRules + sessionCorrections

    private fun refreshDictionary() {
        dictionaryRules = dictionaryStore.rules()
        tinyAsrEngine?.updateCorrectionRules(activeCorrectionRules())
    }

    /** The tinyasr path corrects before journaling; the system recognizer is corrected here. */
    private fun corrected(text: String): String =
        if (usingTinyAsr) text else RecognitionCorrector.apply(text, activeCorrectionRules())

    private fun splitParagraphs(text: String): List<TranscriptPiece> = TranscriptParagraphs.paragraphs(text)
        .mapIndexed { index, paragraph -> TranscriptPiece(paragraph, newParagraph = index > 0) }

    /** Adds one finalized segment; tinyasr marks a new paragraph with a leading separator. */
    private fun appendTranscript(text: String) {
        val paragraphs = TranscriptParagraphs.paragraphs(corrected(text))
        if (paragraphs.isEmpty()) return
        val startsParagraph = dictationPieces.isNotEmpty() && text.startsWith(TranscriptParagraphs.SEPARATOR)
        dictationPieces = dictationPieces + paragraphs.mapIndexed { index, paragraph ->
            TranscriptPiece(paragraph, newParagraph = startsParagraph || index > 0)
        }
        dictationError = null
        updateDictationNotification()
    }

    private fun copyToClipboard(text: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Диктовка", text))
    }

    // ---- Home ----

    override fun selectNote(id: Long) {
        selectedId = id
        loadEntityCache(id)
    }

    /** The cached recognition is what makes relative dates stable between note visits. */
    private fun loadEntityCache(noteId: Long) {
        entityCache = entityIndexStore.load(noteId)
    }

    override fun createNote() {
        if (!finishPendingDraft()) return
        val now = System.currentTimeMillis()
        val id = maxOf(now, (notes.maxOfOrNull(Note::id) ?: 0L) + 1L)
        notes = listOf(Note(id, "", "", now)) + notes
        draftId = id
        selectedId = id
        entityCache = null
        settingsPage = null
        aiReview = null
    }

    override fun startDictation() = requestRecording()

    override fun importImage() = chooseImageFromGallery()
    override fun chooseImageFromGallery() {
        imageSourcePickerOpen = false
        imagePickerLauncher.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    override fun captureImage() {
        imageSourcePickerOpen = false
        runCatching {
            val directory = File(cacheDir, "image-import").apply { mkdirs() }
            val file = File.createTempFile("capture-", ".jpg", directory)
            cameraOutputFile = file
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            cameraLauncher.launch(uri)
        }.onFailure {
            cameraOutputFile?.delete()
            cameraOutputFile = null
            showMessage("Не удалось открыть камеру: ${it.message.orEmpty()}")
        }
    }
    override fun rotateImportedImage() {
        val current = imageImport ?: return
        cancelImageImprovement()
        imageImportGeneration++
        imageImport = current.copy(
            rotation = (current.rotation + 90) % 360, crop = ImageCrop.Original, cropSelection = null,
            recognizing = false, recognizedText = null, originalRecognizedText = null, improvedText = null,
            error = null, improvementError = null,
        )
        recognizeImportedImage()
    }
    override fun applyImportedImageCrop(selection: ImageCropSelection, rotation: Int) {
        val current = imageImport ?: return
        cancelImageImprovement()
        imageImportGeneration++
        imageImport = current.copy(
            rotation = rotation, crop = ImageCrop.Custom, cropSelection = selection, recognizing = false,
            recognizedText = null, originalRecognizedText = null, improvedText = null, error = null, improvementError = null,
        )
        recognizeImportedImage()
    }
    override fun updateRecognizedImageText(text: String) {
        cancelImageImprovement()
        imageImportGeneration++
        imageImport = imageImport?.copy(recognizedText = text, improving = false, improvementProgress = null, improvedText = null, improvementError = null, error = null)
    }
    override fun recognizeImportedImage() {
        val current = imageImport ?: return
        cancelImageImprovement()
        imageImportGeneration++
        if (!OcrModelKit.isSupported()) {
            imageImport = current.copy(recognizing = false, error = "Эта сборка не умеет распознавать текст")
            return
        }
        if (!ocrInstalled) {
            imageImport = current.copy(recognizing = false, error = "Загрузите комплект распознавания текста в настройках")
            return
        }
        val generation = imageImportGeneration
        imageImport = current.copy(recognizing = true, recognizedText = null, originalRecognizedText = null, improvedText = null, error = null, improvementError = null)
        imageImportExecutor.execute {
            val result = runCatching { ImageImportProcessor.load(contentResolver, current.uri, current.rotation, current.crop, current.cropSelection) }
            runOnUiThread {
                if (generation != imageImportGeneration) { result.getOrNull()?.recycle(); return@runOnUiThread }
                result.onSuccess { bitmap ->
                    ocrEngine.recognize(bitmap) { recognized ->
                        // The QR payload joins the recognized text so one engine sees both sources.
                        val qrPayload = runCatching { com.example.speechnotes.imageimport.QrDecoder.decode(bitmap) }.getOrNull()
                        bitmap.recycle()
                        if (generation != imageImportGeneration) return@recognize
                        val ocrText = recognized.getOrNull()?.text.orEmpty()
                        val combined = when {
                            qrPayload.isNullOrBlank() -> ocrText
                            ocrText.contains(qrPayload) -> ocrText
                            ocrText.isBlank() -> "QR-код: $qrPayload"
                            else -> "$ocrText\n\nQR-код: $qrPayload"
                        }
                        imageImport = imageImport?.copy(
                            recognizing = false,
                            recognizedText = combined,
                            originalRecognizedText = combined,
                            error = if (combined.isBlank()) recognized.exceptionOrNull()?.message else null,
                        )
                    }
                }.onFailure { error -> imageImport = imageImport?.copy(recognizing = false, error = error.message ?: "Не удалось открыть изображение") }
            }
        }
    }

    override fun improveImportedImageText() {
        val current = imageImport ?: return
        val source = current.recognizedText?.takeIf(String::isNotBlank) ?: return
        if (!qwenInstalled) {
            imageImport = current.copy(improvementError = "Загрузите Qwen в настройках моделей")
            return
        }
        cancelImageImprovement()
        val generation = ++imageImportGeneration
        val jobId = "ocr-proofread-${System.currentTimeMillis()}-${source.hashCode()}"
        imageImproveJobId = jobId
        imageImport = current.copy(improving = true, improvementProgress = null, improvementError = null, improvedText = null)
        localAiRuntime.processNoteText(
            source,
            NoteTextAction.PROOFREAD,
            jobId,
            onProgress = { progress ->
                if (generation == imageImportGeneration) imageImport = imageImport?.copy(improvementProgress = progress)
            },
        ) { result ->
            if (generation != imageImportGeneration) return@processNoteText
            imageImproveJobId = null
            val latest = imageImport ?: return@processNoteText
            result.onSuccess { suggestion ->
                if (latest.recognizedText != source || suggestion.sourceSnapshot != source) {
                    imageImport = latest.copy(improving = false, improvementProgress = null, improvementError = "Текст изменился. Запустите улучшение ещё раз.")
                } else {
                    imageImport = latest.copy(improving = false, improvementProgress = null, improvementError = null, improvedText = suggestion.suggestedText)
                }
            }.onFailure { error ->
                imageImport = latest.copy(improving = false, improvementProgress = null, improvementError = error.message ?: "Не удалось улучшить текст")
            }
        }
    }

    override fun cancelImportedImageImprovement() {
        cancelImageImprovement()
        imageImportGeneration++
        imageImport = imageImport?.copy(improving = false, improvementProgress = null)
    }

    override fun updateImprovedImageText(text: String) { imageImport = imageImport?.copy(improvedText = text) }

    override fun acceptImprovedImageText() {
        val current = imageImport ?: return
        val improved = current.improvedText ?: return
        imageImport = current.copy(recognizedText = improved, improving = false, improvementProgress = null, improvedText = null, improvementError = null)
    }

    override fun restoreOriginalImageText() {
        val current = imageImport ?: return
        val original = current.originalRecognizedText ?: return
        imageImport = current.copy(recognizedText = original, improvedText = null, improvementError = null)
    }

    private fun beginImageImport(uri: Uri) {
        cancelImageImprovement()
        imageImportGeneration++
        imageImport = ImageImportUiState(uri, recognizing = true)
        recognizeImportedImage()
    }

    private fun cancelImageImprovement() {
        imageImproveJobId?.let(localAiRuntime::cancelTextProcessing)
        imageImproveJobId = null
    }
    override fun saveRecognizedImageNote() {
        val text = imageImport?.recognizedText?.trim().orEmpty()
        if (text.isBlank()) {
            imageImport = imageImport?.copy(error = "На изображении не найден текст")
            return
        }
        cancelImageImprovement()
        if (!finishPendingDraft()) return
        val now = System.currentTimeMillis()
        val id = maxOf(now, (notes.maxOfOrNull(Note::id) ?: 0L) + 1L)
        val title = generatedTitle(text.lineSequence().firstOrNull(), "Текст с изображения")
        val note = Note(id, title, text, now)
        val candidate = (listOf(note) + notes).sortedForDisplay()
        runCatching { repository.saveAndClearDraft(candidate) }.onSuccess {
            notes = candidate
            draftId = null
            selectedId = id
            loadEntityCache(id)
            imageImport = null
            capturedImageFile?.delete()
            capturedImageFile = null
            updateDraftShortcut()
        }.onFailure { showMessage("Не удалось сохранить заметку: ${it.message.orEmpty()}") }
    }
    override fun dismissImageImport() {
        imageImportGeneration++
        cancelImageImprovement()
        imageImport = null
        imageSourcePickerOpen = false
        cameraOutputFile?.delete()
        cameraOutputFile = null
        capturedImageFile?.delete()
        capturedImageFile = null
    }
    override fun importAudio() { audioImportLauncher.launch(arrayOf("audio/*", "video/*")) }
    override fun dismissAudioImport() { audioImport = null }
    override fun saveAudioTranscript(text: String) {
        val transcript = text.trim()
        if (transcript.isBlank()) {
            showMessage("В аудиофайле не найден текст")
            return
        }
        if (!finishPendingDraft()) return
        val now = System.currentTimeMillis()
        val id = maxOf(now, (notes.maxOfOrNull(Note::id) ?: 0L) + 1L)
        // No mechanical transcription-to-title copy: the empty title lets the list show the
        // first line itself, and the preview renders only the remaining tail.
        val title = ""
        val note = Note(id, title, transcript, now)
        val candidate = (listOf(note) + notes).sortedForDisplay()
        runCatching { repository.saveAndClearDraft(candidate) }.onSuccess {
            notes = candidate
            draftId = null
            selectedId = id
            loadEntityCache(id)
            audioImport = null
            updateDraftShortcut()
        }.onFailure { showMessage("Не удалось сохранить заметку: ${it.message.orEmpty()}") }
    }

    override fun pinNotes(ids: List<Long>, pinned: Boolean) {
        updateNotes { note -> if (note.id in ids) note.copy(pinned = pinned) else note }
    }

    /** Replaces notes in place and keeps the display order; a failed write leaves the list untouched. */
    private fun updateNotes(transform: (Note) -> Note) {
        val candidate = notes.map(transform).sortedForDisplay()
        runCatching { repository.save(candidate) }
            .onSuccess {
                notes = candidate
                // A change outside the AI review ends the undo offer for the note it touched.
                aiUndoAfter?.let { after ->
                    val current = notes.firstOrNull { it.id == after.id }
                    if (current != null && (current.title != after.title || current.text != after.text)) invalidateAiUndoSnapshot()
                }
            }
            .onFailure { showMessage(it.message ?: "Не удалось сохранить заметку") }
    }

    override fun shareNotes(ids: List<Long>, asMarkdownFile: Boolean) {
        val selected = ids.mapNotNull { id -> notes.firstOrNull { it.id == id } }
        if (selected.isEmpty()) return
        runCatching {
            if (asMarkdownFile) NoteSharing.shareMarkdown(this, selected) else NoteSharing.shareText(this, selected)
        }.onFailure { showMessage("Не удалось подготовить заметки к отправке: ${it.message.orEmpty()}") }
    }

    override fun copyNotes(ids: List<Long>) {
        val selected = ids.mapNotNull { id -> notes.firstOrNull { it.id == id } }
        if (selected.isEmpty()) return
        NoteSharing.copy(this, selected)
        showMessage(if (selected.size == 1) "Заметка скопирована" else "Скопировано заметок: ${selected.size}")
    }

    override fun exportNotes(ids: List<Long>) {
        val selected = ids.mapNotNull { id -> notes.firstOrNull { it.id == id } }
        if (selected.isEmpty()) return
        exportQueue = selected
        exportLauncher.launch("${safeFilename(selected[0].title)}.md")
    }

    private fun exportTo(uris: List<Uri>, targets: List<Note>) {
        runCatching { NoteSharing.exportTo(this, uris, targets) }
            .onSuccess { showMessage("Markdown сохранён") }
            .onFailure { showMessage("Не удалось сохранить Markdown: ${it.message.orEmpty()}") }
    }

    override fun deleteNotes(ids: List<Long>) {
        if (ids.isEmpty()) return
        val removed = notes.filter { it.id in ids }
        if (removed.isEmpty()) return
        // A draft has no entry in the note list file; it only has to be dropped from its own slot.
        val candidate = notes.filterNot { it.id in ids }
        runCatching {
            if (draftId in ids) repository.clearDraft()
            repository.save(candidate)
        }.onSuccess {
            notes = candidate
            localAiRuntime.dropNotesFromSemanticIndex(ids)
            ids.forEach { entityIndexStore.delete(it) }
            // A note deleted from an active search list disappears from it immediately.
            searchResults = searchResults?.filterNot { it.id in ids }
            searchPreviews = searchPreviews.filterKeys { it !in ids }
            if (draftId in ids) draftId = null
            clearInsertionIfTargetMissing()
            if (aiUndoAfter?.id in ids) invalidateAiUndoSnapshot()
            if (aiReview != null && aiReview?.noteId in ids) dismissAiReview()
            selectedId = selectedId?.takeUnless { it in ids }
            showMessage(
                if (removed.size == 1) "Заметка удалена" else "Удалено заметок: ${removed.size}",
                actionLabel = "Отменить",
            ) { restoreNotes(removed) }
        }.onFailure { showMessage(it.message ?: "Не удалось удалить заметку") }
    }

    private fun restoreNotes(removed: List<Note>) {
        val resurrected = removed.filterNot { note -> notes.any { it.id == note.id } }
        if (resurrected.isEmpty()) return
        val candidate = (notes + resurrected).sortedForDisplay()
        runCatching { repository.save(candidate) }
            .onSuccess { notes = candidate }
            .onFailure { showMessage("Не удалось восстановить заметку: ${it.message.orEmpty()}") }
    }

    override fun openModels() {
        settingsPage = SettingsPage.Models
    }

    override fun openSettings(page: SettingsPage?) {
        settingsPage = page
    }

    override fun consumeSearchFocus() {
        searchFocusRequest = 0
    }

    // ---- Settings ----

    override fun setThemeMode(mode: SpeechNotesThemeMode) {
        currentThemeMode = mode
        appPreferences.edit().putString("theme_mode", mode.preferenceValue).apply()
    }

    override fun setPalette(palette: SpeechNotesPalette) {
        themePalette = palette
        appPreferences.edit().putString("theme_palette", palette.id).apply()
    }

    override fun setDynamicColor(enabled: Boolean) {
        dynamicColorEnabled = enabled
        appPreferences.edit().putBoolean("dynamic_color", enabled).apply()
    }

    override fun setCreationBehavior(behavior: CreationBehavior) {
        noteCreationBehavior = behavior
        appPreferences.edit().putString("creation_behavior", behavior.name).apply()
    }

    override fun pinDictationShortcut() = requestPinnedShortcut(ShortcutNavigation.Destination.DICTATION)

    override fun pinNoteShortcut() = requestPinnedShortcut(ShortcutNavigation.Destination.NEW_NOTE)

    /**
     * Persists the whitelist. While a recording runs it only takes effect for the next one: the
     * decoder session of the current recording was created with the previous languages.
     */
    override fun setLanguages(selection: LanguageSelection) {
        val resolved = LanguageSelection.resolve(selection.allowed, selection.startLanguage, supportedLanguages)
        runCatching { languageSettings.save(resolved.allowed, resolved.startLanguage) }
            .onFailure { showMessage("Не удалось сохранить языки распознавания"); return }
        languageSelection = resolved
        Log.i(MODEL_LOG_TAG, "languages set: ${resolved.languagesCsv} (start ${resolved.startLanguage})")
    }

    override fun dictionaryAdd(source: String, replacement: String): String? {
        if (dictionaryStore.add(source, replacement) == null) {
            return RecognitionCorrector.validate(source, replacement, dictionaryRules) ?: "Правило не добавлено"
        }
        refreshDictionary()
        return null
    }

    override fun dictionaryUpdate(id: Long, source: String, replacement: String): String? {
        if (!dictionaryStore.update(id, source, replacement)) {
            return RecognitionCorrector.validate(source, replacement, dictionaryRules, id) ?: "Не удалось изменить правило"
        }
        refreshDictionary()
        return null
    }

    override fun dictionaryRemove(id: Long) {
        if (dictionaryStore.remove(id)) refreshDictionary()
    }

    override fun dictionarySetEnabled(id: Long, enabled: Boolean) {
        if (dictionaryStore.setEnabled(id, enabled)) refreshDictionary()
    }

    override fun dictionaryImport() = dictionaryImportLauncher.launch(arrayOf("text/plain"))

    override fun dictionaryExport() = dictionaryExportLauncher.launch("speechnotes-dictionary.txt")

    /** The kit is five files: "Скачать" fetches them one after another until the kit is complete. */
    private fun downloadOcrKit(onSuccess: (() -> Unit)? = null): Boolean =
        OcrModelKit.nextMissing(aiModelDownloadManager)?.let { next ->
            downloadAiModel(next) { downloadOcrKit(onSuccess) }
        } ?: run {
            onSuccess?.invoke()
            true
        }

    private fun deleteOcrKit() {
        if (aiProgress.isNotEmpty() || recoveringModels.isNotEmpty()) return
        OcrModelKit.delete(aiModelDownloadManager)
        ocrEngine.reset()
        ocrInstalled = OcrModelKit.isInstalled(aiModelDownloadManager)
        if (!ocrInstalled) refreshInstalledModelSizes()
    }

    /** Every local model in display order: speech, text, search, then the text-recognition kit. */
    private fun modelCards() = coreModelCards() + listOf(
        ModelCardUi(
            title = "Распознавание текста",
            installed = ocrInstalled,
            progress = OcrModelKit.models.firstNotNullOfOrNull { aiProgress[it] },
            error = OcrModelKit.models.firstNotNullOfOrNull { aiErrors[it] },
            category = "PP-OCRv5 · ru, uk, en",
            icon = R.drawable.ic_abc_24,
            installedSizeBytes = ocrModelBytes,
            onDownload = { downloadOcrKit() },
            onDelete = { deleteOcrKit() },
            expectedSizeBytes = OcrModelKit.expectedSizeBytes,
            checking = OcrModelKit.models.any { it in recoveringModels },
            queued = modelChainRunning && !ocrInstalled &&
                OcrModelKit.models.none { it in aiProgress || it in recoveringModels },
            effectWhenRemoved = "«Из изображения» и «Снять фото» перестанут распознавать текст, пока комплект не будет загружен снова.",
        ),
    )

    override fun skipModelOnboarding() {
        showModelOnboarding = false
        appPreferences.edit().putBoolean("model_onboarding_seen", true).apply()
    }

    override fun dismissStorageError() {
        storageError = null
    }

    // ---- Editor ----

    override fun backFromEditor(): Boolean {
        val note = selectedId?.let { id -> notes.firstOrNull { it.id == id } }
        if (note != null && note.id == draftId && note.title.isBlank() && note.text.isBlank()) {
            // A new note that never got any text is dropped silently: there is nothing to undo.
            runCatching { repository.clearDraft() }.onSuccess {
                notes = notes.filterNot { it.id == note.id }
                draftId = null
                clearInsertionIfTargetMissing()
            }
        } else if (note != null && note.title.isBlank() && note.text.length >= MIN_AUTO_TITLE_CHARS) {
            // Only once the editor is closed: an open editor would overwrite the title with its empty field.
            scheduleTitleSuggestion(note.id)
        }
        selectedId = null
        return true
    }

    override fun saveNote(id: Long, title: String, text: String): Boolean =
        saveEditedNoteAt(id, title, text, System.currentTimeMillis())

    override fun setNotePinned(id: Long, pinned: Boolean) {
        updateNotes { note -> if (note.id == id) note.copy(pinned = pinned) else note }
    }

    override fun shareNote(id: Long) = shareNotes(listOf(id), asMarkdownFile = false)

    override fun exportNote(id: Long) = exportNotes(listOf(id))

    override fun deleteNote(id: Long) {
        selectedId = null
        deleteNotes(listOf(id))
    }

    override fun improveText(id: Long, action: NoteTextAction, selectionStart: Int, selectionEnd: Int) {
        if (aiReview != null) return
        if (!qwenInstalled) {
            showMessage("Загрузите модель улучшения текста в настройках")
            return
        }
        if (isRecording || isFinishingRecording) {
            showMessage("Дождитесь завершения диктовки перед обработкой текста")
            return
        }
        val note = notes.firstOrNull { it.id == id } ?: return
        val start = minOf(selectionStart, selectionEnd).coerceIn(0, note.text.length)
        val end = maxOf(selectionStart, selectionEnd).coerceIn(0, note.text.length)
        // A title is always made for the whole note; the other actions honour the selection.
        val selection = if (start < end && action != NoteTextAction.TITLE) start until (end - 1) else null
        if (selection == null && note.text.isBlank()) {
            showMessage("В заметке нет текста для обработки")
            return
        }
        startImprovement(note, action, selection, TextProcessingCheckpointMode.RESUME)
    }

    /** Starts (or resumes) one AI operation; the result is only ever shown for review. */
    private fun startImprovement(
        note: Note,
        action: NoteTextAction,
        selection: IntRange?,
        checkpointMode: TextProcessingCheckpointMode,
    ) {
        val source = selection?.let { note.text.substring(it.first, it.last + 1) } ?: note.text
        val jobId = "note-${note.id}-${action.name.lowercase()}-${note.text.hashCode()}-${selection?.first ?: 0}-${selection?.last?.plus(1) ?: 0}"
        val generation = ++aiGeneration
        aiJobId = jobId
        aiReview = AiReviewUiState(
            noteId = note.id, action = action, selection = selection, originalText = note.text,
            resultText = null, progress = null, isRunning = true, isCancelling = false, error = null, unchangedChunks = 0,
            noteTitle = note.title,
        )
        localAiRuntime.processNoteText(source, action, jobId, checkpointMode = checkpointMode, onProgress = { progress ->
            if (generation == aiGeneration) aiReview = aiReview?.copy(progress = progress)
        }) { result ->
            // LocalAiRuntime delivers callbacks on the main thread. Keep state changes and the
            // source-text check serialized with note edits and acceptance on that same thread.
            if (generation != aiGeneration) return@processNoteText
            val review = aiReview?.takeIf { it.noteId == note.id } ?: return@processNoteText
            val current = notes.firstOrNull { it.id == note.id }
            if (current == null || current.text != note.text ||
                (action == NoteTextAction.TITLE && current.title != note.title)) {
                aiReview = review.copy(
                    isRunning = false, isCancelling = false, progress = null,
                    error = "Заметка изменилась во время обработки. Запустите улучшение ещё раз.",
                )
                return@processNoteText
            }
            result.onSuccess { suggestion ->
                if (suggestion.sourceSnapshot != source) {
                    aiReview = review.copy(
                        isRunning = false, isCancelling = false, progress = null,
                        error = "Исходный текст изменился. Запустите улучшение ещё раз.",
                    )
                } else {
                    aiReview = review.copy(
                        isRunning = false, isCancelling = false, progress = null, error = null,
                        // A selection's answer goes back between the untouched text around it.
                        resultText = if (selection == null) suggestion.suggestedText
                        else note.text.replaceRange(selection.first, selection.last + 1, suggestion.suggestedText),
                        unchangedChunks = suggestion.unchangedChunks,
                    )
                }
            }.onFailure { error ->
                aiReview = review.copy(
                    isRunning = false, isCancelling = false, progress = null,
                    error = if (error is CancellationException) "Обработка остановлена. Готовые фрагменты сохранены; можно продолжить."
                    else error.message ?: "Не удалось улучшить текст",
                )
            }
        }
    }

    /** Applies the reviewed result. The original is written to the undo snapshot before the note changes. */
    override fun applyAiReview() {
        val review = aiReview ?: return
        val result = review.resultText ?: return
        val note = notes.firstOrNull { it.id == review.noteId } ?: return
        val isTitle = review.action == NoteTextAction.TITLE
        // A title typed by hand while the model worked always wins over the suggestion.
        val titleConflict = isTitle && note.title.isNotBlank() && note.title != result
        if (note.text != review.originalText || titleConflict) {
            aiReview = null
            showMessage("Заметка изменилась. Предложение не применено; запустите улучшение ещё раз.")
            return
        }
        val after = if (isTitle) note.copy(title = result.trim().take(MAX_AUTO_TITLE_CHARS), updatedAt = note.updatedAt)
        else note.copy(text = result, updatedAt = System.currentTimeMillis())
        val previousSnapshotRead = runCatching { aiUndoSnapshotStore.read() }
        if (previousSnapshotRead.isFailure) {
            showMessage("Не удалось прочитать текущий снимок отмены. Предложение не применено.")
            return
        }
        val previousSnapshot = previousSnapshotRead.getOrNull()
        if (runCatching { aiUndoSnapshotStore.write(AiUndoSnapshot(note, after)) }.isFailure) {
            showMessage("Не удалось сохранить снимок отмены. Предложение не применено.")
            return
        }
        val saved = saveEditedNoteAt(note.id, after.title, after.text, after.updatedAt, preserveAiUndoSnapshot = true)
        if (saved) {
            aiUndoBefore = note
            aiUndoAfter = after
            aiReview = null
            if (review.unchangedChunks > 0) {
                showMessage("Фрагментов оставлено без изменений: ${review.unchangedChunks}")
            } else if (!isTitle) {
                showMessage("Изменения применены", actionLabel = "Отменить") { restoreAiOriginal() }
            }
        } else {
            runCatching {
                if (previousSnapshot == null) aiUndoSnapshotStore.clear() else aiUndoSnapshotStore.write(previousSnapshot)
            }
            aiUndoBefore = previousSnapshot?.original
            aiUndoAfter = previousSnapshot?.expectedAfter
            showMessage("Не удалось сохранить предложение. Повторите применение после устранения ошибки.")
        }
    }

    override fun dismissAiReview() {
        // Leaving a running review stops it; the fragments already verified stay resumable.
        if (aiReview?.isRunning == true) aiJobId?.let(localAiRuntime::cancelTextProcessing)
        aiGeneration++
        aiJobId = null
        aiReview = null
    }

    override fun regenerateAiReview() {
        val review = aiReview ?: return
        val note = notes.firstOrNull { it.id == review.noteId } ?: return
        startImprovement(note, review.action, review.selection, TextProcessingCheckpointMode.RETRY)
    }

    override fun resumeAiReview() {
        val review = aiReview ?: return
        if (review.isRunning) return
        val note = notes.firstOrNull { it.id == review.noteId } ?: return
        startImprovement(note, review.action, review.selection, TextProcessingCheckpointMode.RESUME)
    }

    override fun cancelAiProcessing() {
        val review = aiReview ?: return
        if (!review.isRunning || review.isCancelling) return
        aiReview = review.copy(isCancelling = true)
        aiJobId?.let(localAiRuntime::cancelTextProcessing)
    }

    // ---- Contextual entities ----

    /**
     * One entry point for every entity-originated system action. Calendar and mail pre-fill the
     * receiving app, so the user always confirms there; the dialer needs no permission at all.
     */
    override fun handleEntityAction(action: com.example.speechnotes.entities.EntitySystemAction) {
        when (action) {
            is com.example.speechnotes.entities.EntitySystemAction.Calendar -> {
                val intent = Intent(Intent.ACTION_INSERT, android.provider.CalendarContract.Events.CONTENT_URI)
                    .putExtra(android.provider.CalendarContract.Events.TITLE, action.title)
                    .putExtra(android.provider.CalendarContract.Events.DESCRIPTION, action.description)
                    .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, action.beginMillis)
                    .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, action.endMillis)
                    .putExtra(android.provider.CalendarContract.Events.EVENT_LOCATION, action.location)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                launchEntityIntent(intent, "Не найден календарь")
            }
            is com.example.speechnotes.entities.EntitySystemAction.Reminder -> {
                val scheduled = reminderStore.schedule(action.timeMillis, action.label, action.noteId)
                if (!scheduled) {
                    showMessage("Не удалось поставить напоминание")
                    return
                }
                val notificationsBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                when {
                    notificationsBlocked -> showMessage("Напоминание установлено; разрешите уведомления, чтобы оно появилось")
                    else -> showMessage("Напоминание установлено")
                }
            }
            is com.example.speechnotes.entities.EntitySystemAction.Url -> {
                if (action.url.isBlank()) return
                launchEntityIntent(Intent(Intent.ACTION_VIEW, Uri.parse(action.url)), "Нет приложения для ссылок")
            }
            is com.example.speechnotes.entities.EntitySystemAction.Dial -> {
                if (action.phone.isBlank()) return
                launchEntityIntent(
                    Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + action.phone.filter { it.isDigit() || it == '+' })),
                    "Не найдено приложение для звонков",
                )
            }
            is com.example.speechnotes.entities.EntitySystemAction.Email -> {
                if (action.to.isBlank()) return
                launchEntityIntent(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$action.to")), "Не найден почтовый клиент")
            }
            is com.example.speechnotes.entities.EntitySystemAction.Map -> {
                if (action.query.isBlank()) return
                launchEntityIntent(
                    Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(action.query))),
                    "Не найдено приложение с картами",
                )
            }
        }
    }

    private fun launchEntityIntent(intent: Intent, failureText: String) {
        runCatching { startActivity(intent) }
            .onFailure { showMessage(failureText) }
    }

    /** The editor reports fresh recognition; it persists with a debounce, off the UI thread. */
    override fun persistEntities(noteId: Long, text: String, entities: List<com.example.speechnotes.entities.DetectedEntity>) {
        entityPersistRequest?.let(entityPersistHandler::removeCallbacks)
        val request = Runnable {
            val zone = java.time.ZoneId.systemDefault()
            val entry = com.example.speechnotes.entities.EntityCacheEntry(
                textHash = text.hashCode(),
                savedAtEpochMillis = System.currentTimeMillis(),
                zoneOffsetSeconds = java.time.ZonedDateTime.now(zone).offset.totalSeconds,
                entities = entities,
            )
            modelSizeExecutor.execute {
                runCatching { entityIndexStore.save(noteId, entry) }
                runOnUiThread { if (selectedId == noteId) entityCache = entry }
            }
        }
        entityPersistRequest = request
        entityPersistHandler.postDelayed(request, 1_200L)
    }

    override fun startRecordingInNote(target: NoteDictationTargetSnapshot) = requestRecordingInNote(target)

    override fun consumeDictationInsertion(token: Long) {
        val pending = pendingDictationInsertion?.takeIf { it.token == token } ?: return
        pendingDictationInsertion = null
        // The transcript stays available as its own note whenever the insertion was not completed.
        if (notes.any { it.id == pending.temporaryNoteId }) {
            showMessage("Расшифровка сохранена отдельной заметкой, потому что исходная позиция изменилась.")
        }
    }

    /**
     * Asks the model for a short title for a note the person left unnamed. Whatever they typed by
     * then wins, and so does any change of the text.
     */
    private fun scheduleTitleSuggestion(noteId: Long) {
        titleRequest?.let(titleHandler::removeCallbacks)
        val request = Runnable {
            val note = notes.firstOrNull { it.id == noteId } ?: return@Runnable
            if (!qwenInstalled || isDestroyed || isRecording || isFinishingRecording || selectedId == noteId) return@Runnable
            if (note.title.isNotBlank() || note.text.length < MIN_AUTO_TITLE_CHARS) return@Runnable
            val generation = ++titleGeneration
            localAiRuntime.processNoteText(note.text, NoteTextAction.TITLE, "auto-title-$noteId-${note.text.hashCode()}") { result ->
                result.onSuccess { suggestion ->
                    val current = notes.firstOrNull { it.id == noteId } ?: return@onSuccess
                    val title = suggestion.suggestedText.trim().take(MAX_AUTO_TITLE_CHARS)
                    if (generation != titleGeneration || title.isBlank() || current.title.isNotBlank() || current.text != note.text) return@onSuccess
                    updateNotes { existing -> if (existing.id == noteId) existing.copy(title = title) else existing }
                }
            }
        }
        titleRequest = request
        titleHandler.postDelayed(request, TITLE_SUGGESTION_DELAY_MS)
    }

    // ---- Dictation ----

    private fun requestRecording() {
        if (!modelInstalled || !TinyAsrEngine.isAvailable()) {
            recordingTarget = null
            showMessage("Загрузите модель распознавания в настройках")
            return
        }
        if (aiReview?.isRunning == true) {
            recordingTarget = null
            showMessage("Дождитесь завершения обработки текста")
            return
        }
        if (pendingDictationInsertion != null) {
            recordingTarget = null
            announceDictationIssue("Сначала завершите вставку или сохраните диктовку отдельной заметкой.")
            return
        }
        if (recoveryReadFailed || recoverySnapshot != null) {
            recordingTarget = null
            storageError = "Сначала восстановите незавершённую диктовку или устраните ошибку её чтения."
            return
        }
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            // Only makes the ongoing-dictation notification visible; the recording works either way.
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isEmpty()) startRecording() else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun startRecording() {
        if (isRecording || isFinishingRecording) return
        recordingStartHapticSent = false
        dictationPieces = emptyList()
        partialText = ""
        lastNotificationPartialUpdate = 0L
        dictationError = null
        voiceActivity = false
        waveform.reset()
        sessionCorrections.clear()
        recordingStartedAtElapsedMillis = SystemClock.elapsedRealtime()
        isCancellingRecording = false
        recordingPaused = false
        usingTinyAsr = tinyAsrEngine != null
        recordingLanguages = languageSelection
        dictationLanguageStatus = SpeechLanguageStatus.WaitingForSpeech
        recordingPausedTotalMillis = 0L
        recordingPausedAtElapsed = null
        recordingStartedAtWallMillis = System.currentTimeMillis()
        DictationNotifications.reset()
        DictationNotifications.setLanguageStatus(SpeechLanguageStatus.WaitingForSpeech)
        DictationControls.onPause = { pauseRecording() }
        DictationControls.onResume = { resumeRecording() }
        DictationControls.onSaveStop = { finishRecording(save = true) }
        isRecording = true
        // Keeps the microphone alive when the app goes to the background; recording works without it too.
        runCatching { DictationService.start(this) }
        updateDictationNotification()
        if (usingTinyAsr) {
            // The session takes the languages of this moment; later changes wait for the next one.
            tinyAsrEngine?.languages = languageSelection.allowed
            tinyAsrEngine?.startLanguage = languageSelection.startLanguage
            tinyAsrEngine?.updateCorrectionRules(dictionaryStore.rules() + sessionCorrections)
            tinyAsrEngine?.start()
        } else {
            speechEngine.release()
            speechEngine = SpeechEngine(this, engineListener, languageSelection.allowed)
            speechEngine.start()
        }
    }

    private fun finishRecording(save: Boolean) {
        if (!isRecording || isFinishingRecording) return
        if (usingTinyAsr) {
            isFinishingRecording = true
            isCancellingRecording = !save
            val engine = tinyAsrEngine
            if (engine == null) {
                if (save) saveCompletedRecording() else discardRecording()
                isFinishingRecording = false
                isCancellingRecording = false
                return
            }
            engine.stop {
                // TinyAsrEngine posts final commits before this callback. For cancellation, discard
                // both those commits and any partial result here; nothing reaches the repository.
                if (save) saveCompletedRecording() else {
                    engine.activeSessionId?.let { id ->
                        if (!runCatching { engine.discardSession(id) }.getOrDefault(false)) refreshDictationRecovery()
                    }
                    discardRecording()
                }
                isFinishingRecording = false
                isCancellingRecording = false
                if (isDestroyed) tinyAsrEngine?.release()
            }
        } else {
            speechEngine.stop()
            if (save) saveCompletedRecording() else discardRecording()
        }
    }

    private fun discardRecording() {
        finishRecordingHaptic()
        DictationControls.clear()
        DictationNotifications.clear(this)
        recordingTarget = null
        isRecording = false
        voiceActivity = false
        waveform.reset()
        dictationPieces = emptyList()
        partialText = ""
        recordingPaused = false
        dictationError = null
        DictationService.stop(this)
    }

    /**
     * Saves the finished dictation right away with an empty title; the model then proposes a short
     * title (see [scheduleTitleSuggestion]) while the note is already safe.
     */
    private fun saveCompletedRecording() {
        finishRecordingHaptic()
        DictationControls.clear()
        DictationNotifications.clear(this)
        isRecording = false
        voiceActivity = false
        waveform.reset()
        isCancellingRecording = false
        recordingPaused = false
        DictationService.stop(this)
        val insertionTarget = recordingTarget
        val journalSnapshot = if (usingTinyAsr) runCatching { dictationJournal.read() }.getOrElse {
            recoveryReadFailed = true
            storageError = "Не удалось прочитать журнал диктовки: ${it.message.orEmpty()}"
            null
        } else null
        // Pieces come first: a fix made during the recording lives there and nowhere else.
        val text = listOf(dictationPieces.transcriptText().ifBlank { journalSnapshot?.transcript.orEmpty() }, partialText)
            .filter(String::isNotBlank).joinToString(" ").trim()
        if (text.isBlank()) {
            if (journalSnapshot != null) {
                if (!runCatching { dictationJournal.discard(journalSnapshot.noteId) }.getOrDefault(false)) refreshDictationRecovery()
            }
            recordingTarget = null
            dictationPieces = emptyList()
            partialText = ""
            return
        }
        val preserveEmptyTargetDraft = insertionTarget != null && insertionTarget.noteId == draftId &&
            insertionTarget.title.isBlank() && insertionTarget.body.isBlank()
        if (!preserveEmptyTargetDraft && !finishPendingDraft()) {
            keepUnsavedDictation(text, journalSnapshot, "Не удалось сохранить прежний черновик.")
            return
        }
        val now = System.currentTimeMillis()
        val id = journalSnapshot?.noteId ?: maxOf(now, (notes.maxOfOrNull(Note::id) ?: 0L) + 1L)
        if (notes.any { it.id == id }) {
            recordingTarget = null
            storageError = "Не удалось сохранить диктовку: совпал идентификатор заметки. Журнал сохранён."
            refreshDictationRecovery()
            dictationPieces = emptyList()
            partialText = ""
            return
        }
        val note = Note(id, "", text, now)
        val candidate = (listOf(note) + notes.filterNot { it.id == draftId && !preserveEmptyTargetDraft })
            .sortedForDisplay()
        runCatching {
            if (preserveEmptyTargetDraft) repository.saveAndClearDraft(candidate) else repository.save(candidate)
        }
            .onSuccess {
                notes = candidate
                if (preserveEmptyTargetDraft) draftId = null
                if (insertionTarget != null) {
                    // The transcript is now durable as its own note. Acknowledge the journal
                    // before offering insertion so process death always leaves recoverable text.
                    val journalAcknowledged = if (journalSnapshot != null) {
                        runCatching { dictationJournal.acknowledgeSaved(journalSnapshot.noteId) }.getOrDefault(false)
                    } else !usingTinyAsr
                    if (journalAcknowledged && NoteDictationInsertion.targetMatches(
                            notes.firstOrNull { it.id == insertionTarget.noteId }, insertionTarget,
                        ) && insertionTarget.isValid()) {
                        recoverySnapshot = null
                        pendingDictationInsertion = PendingNoteDictationInsertion(
                            token = ++dictationInsertionToken,
                            temporaryNoteId = note.id,
                            target = insertionTarget,
                            transcript = text,
                        )
                    } else {
                        if (journalSnapshot != null) refreshDictationRecovery()
                        announceDictationIssue(
                            if (!journalAcknowledged) "Диктовка сохранена отдельной заметкой; не удалось завершить журнал восстановления."
                            else "Диктовка сохранена отдельной заметкой, но исходная позиция изменилась.",
                        )
                    }
                } else {
                    journalSnapshot?.let { snapshot ->
                        if (!runCatching { dictationJournal.acknowledgeSaved(snapshot.noteId) }.getOrDefault(false)) refreshDictationRecovery()
                    }
                    scheduleTitleSuggestion(note.id)
                }
            }
            .onFailure { error ->
                // Keep the transcript recoverable as a draft if committing the note list fails.
                runCatching { repository.saveDraft(note) }
                    .onSuccess {
                        notes = candidate
                        draftId = id
                        if (insertionTarget == null) { selectedId = id; loadEntityCache(id) }
                        showMessage("Запись сохранена отдельной заметкой как черновик. Завершите сохранение в редакторе.")
                    }
                    .onFailure {
                        keepUnsavedDictation(text, journalSnapshot, "Не удалось записать заметку: ${error.message ?: "ошибка хранилища"}.")
                    }
                if (journalSnapshot != null) refreshDictationRecovery()
            }
        recordingTarget = null
        dictationPieces = emptyList()
        partialText = ""
    }

    /** The note list refused the write: keep the transcript recoverable and say where it is. */
    private fun keepUnsavedDictation(text: String, journalSnapshot: DictationRecoverySnapshot?, reason: String) {
        recordingTarget = null
        dictationPieces = emptyList()
        partialText = ""
        if (journalSnapshot != null) {
            // Everything finalized is still in the journal; the recovery dialog offers it right away.
            refreshDictationRecovery()
            dictationError = "$reason Журнал записи сохранён для восстановления."
        } else {
            copyToClipboard(text)
            dictationError = "$reason Текст записи скопирован в буфер обмена."
        }
        showMessage(dictationError.orEmpty())
    }

    private fun restoreDictation(snapshot: DictationRecoverySnapshot) {
        if (storageError != null || !finishPendingDraft()) return
        val existing = notes.firstOrNull { it.id == snapshot.noteId }
        if (existing != null) {
            if (snapshot.transcript.isNotBlank() && !existing.text.startsWith(snapshot.transcript)) {
                storageError = "Найдена заметка с тем же идентификатором. Журнал диктовки сохранён."
                return
            }
        } else if (snapshot.transcript.isNotBlank()) {
            val text = snapshot.transcript
            val candidate = listOf(Note(snapshot.noteId, "", text, System.currentTimeMillis())) + notes
            if (runCatching { repository.save(candidate) }.onFailure {
                    storageError = "Не удалось восстановить диктовку: ${it.message.orEmpty()}"
                }.isFailure) return
            notes = candidate.sortedForDisplay()
        }
        if (runCatching { dictationJournal.acknowledgeSaved(snapshot.noteId) }.getOrDefault(false)) {
            recoverySnapshot = null
            selectedId = snapshot.noteId.takeIf { id -> notes.any { it.id == id } }
            selectedId?.let(::loadEntityCache)
        } else storageError = "Диктовка сохранена, но журнал пока не удалось очистить."
    }

    private fun announceDictationIssue(message: String) {
        if (isRecording || isFinishingRecording) dictationError = message
        showMessage(message)
    }

    override fun stopRecording() = finishRecording(save = true)

    override fun cancelRecording() = finishRecording(save = false)

    override fun openLanguagePicker() {
        languagePickerOpen = true
    }

    override fun closeLanguagePicker() {
        languagePickerOpen = false
    }

    override fun requestRecognitionFix() {
        val last = dictationPieces.lastOrNull()?.text
        if (isRecording && !last.isNullOrBlank()) recognitionFix = RecognitionFixUiState(++recognitionFixCounter, last)
    }

    /**
     * One fix of the live transcript. Only the last finalized piece changes unless the user asked
     * for every match; the rule is remembered for this recording so a later "replace" keeps it.
     */
    override fun applyRecognitionFix(source: String, replacement: String, remember: Boolean, replaceAll: Boolean): String? {
        val pieces = dictationPieces
        if (pieces.isEmpty()) return "Нет распознанного текста"
        if (remember) {
            val existing = dictionaryRules.firstOrNull { it.source.equals(source, ignoreCase = true) }
            // The misrecognition may already have a rule, switched off or with another fix: reuse it.
            val stored = when {
                existing == null -> dictionaryStore.add(source, replacement)
                existing.replacement.equals(replacement, ignoreCase = true) ->
                    if (existing.enabled || dictionaryStore.setEnabled(existing.id, true)) existing.copy(enabled = true) else null
                else -> if (dictionaryStore.update(existing.id, source, replacement)) existing.copy(replacement = replacement) else null
            }
            if (stored == null) return "Не удалось сохранить правило в словаре"
        }
        sessionCorrections.removeAll { it.source.equals(source, ignoreCase = true) }
        val rule = DictionaryRule(sessionCorrectionId--, source, replacement)
        val before = dictationPieces
        val updated = before.mapIndexed { index, piece ->
            if (replaceAll || index == before.lastIndex) piece.copy(text = RecognitionCorrector.apply(piece.text, listOf(rule))) else piece
        }
        if (updated == before) {
            if (remember) refreshDictionary()
            return "Нет совпадений в распознанном тексте"
        }
        sessionCorrections += rule
        dictationPieces = updated
        refreshDictionary()
        showMessage("Исправлено", actionLabel = "Отменить") {
            dictationPieces = before
            sessionCorrections -= rule
            tinyAsrEngine?.updateCorrectionRules(activeCorrectionRules())
        }
        return null
    }

    override fun dismissRecognitionFix() {
        recognitionFix = null
    }

    override fun restoreRecovery(snapshot: DictationRecoverySnapshot) = restoreDictation(snapshot)

    override fun discardRecovery(snapshot: DictationRecoverySnapshot) = discardRecoveredDictation(snapshot)

    // ---- Lifecycle ----

    override fun onSaveInstanceState(outState: Bundle) {
        selectedId?.let { outState.putLong(STATE_SELECTED_NOTE_ID, it) }
            ?: outState.remove(STATE_SELECTED_NOTE_ID)
        settingsPage?.let { outState.putString(STATE_SETTINGS_PAGE, it.name) }
        cameraOutputFile?.let { outState.putString(STATE_CAMERA_OUTPUT_FILE, it.absolutePath) }
        capturedImageFile?.let { outState.putString(STATE_CAPTURED_IMAGE_FILE, it.absolutePath) }
        imageImport?.let { image ->
            outState.putString(STATE_IMAGE_URI, image.uri.toString())
            outState.putInt(STATE_IMAGE_ROTATION, image.rotation)
            outState.putString(STATE_IMAGE_CROP, image.crop.name)
            image.cropSelection?.let { outState.putFloatArray(STATE_IMAGE_CROP_RECT, floatArrayOf(it.left, it.top, it.right, it.bottom)) }
            image.recognizedText?.takeIf { it.length <= MAX_SAVED_IMAGE_TEXT_CHARS }?.let { outState.putString(STATE_IMAGE_TEXT, it) }
            image.originalRecognizedText?.takeIf { it.length <= MAX_SAVED_IMAGE_TEXT_CHARS }?.let { outState.putString(STATE_IMAGE_ORIGINAL_TEXT, it) }
        }
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        // Back in the app: the mandatory foreground-service notification is enough.
        DictationNotifications.setLiveUpdateRequested(this, false)
    }

    override fun onStop() {
        super.onStop()
        // Minimized during a live recording: ask for Live Updates (Android 16+, Samsung One UI).
        if (isRecording && !isFinishingRecording) DictationNotifications.setLiveUpdateRequested(this, true)
    }

    override fun onDestroy() {
        searchGeneration++
        titleGeneration++
        aiGeneration++
        titleRequest?.let(titleHandler::removeCallbacks)
        // The recorder belongs to this activity: it always stops and saves before the activity goes.
        if (isRecording) finishRecording(save = true)
        DictationControls.clear()
        searchHandler.removeCallbacksAndMessages(null)
        modelSizeExecutor.shutdownNow()
        imageImportExecutor.shutdownNow()
        if (isFinishing) {
            cameraOutputFile?.delete()
            capturedImageFile?.delete()
        }
        localAiRuntime.close()
        ocrEngine.release()
        speechEngine.release()
        if (!isFinishingRecording) tinyAsrEngine?.release()
        super.onDestroy()
    }

    // ---- Members kept from the previous implementation, with the state they touch renamed ----

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        Diagnostics.maybeRun(applicationContext, intent)
        if (!routeIncomingImage(intent) && !routeReminder(intent)) routeShortcut(intent)
    }

    private fun routeIncomingImage(intent: Intent?): Boolean {
        if (intent == null) return false
        val mimeType = intent.type.orEmpty().lowercase()
        if (intent.action == Intent.ACTION_SEND && mimeType == "text/plain") {
            @Suppress("DEPRECATION")
            val sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
            @Suppress("DEPRECATION")
            val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString().orEmpty()
            val text = sharedText.ifBlank { subject }.trim()
            if (text.isBlank()) return false
            saveSharedTextNote(text, subject)
            return true
        }
        val uri = when (intent.action) {
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: intent.clipData?.getItemAt(0)?.uri
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.firstOrNull() ?: intent.clipData?.getItemAt(0)?.uri
            }
            else -> null
        }
        if (uri == null) return false
        if (mimeType.startsWith("audio/") || mimeType.startsWith("video/")) {
            dismissImageImport()
            audioImport = AudioImportUiState(uri)
            return true
        }
        if (!mimeType.startsWith("image/")) return false
        dismissAudioImport()
        dismissImageImport()
        beginImageImport(uri)
        return true
    }

    private fun saveSharedTextNote(sharedText: String, subject: String) {
        val text = sharedText.trim()
        if (text.isBlank()) return
        val editorOpen = selectedId != null &&
            !isRecording && !isFinishingRecording &&
            imageImport == null && audioImport == null &&
            settingsPage == null && aiReview?.isSelection != false
        if (!editorOpen && !finishPendingDraft()) return
        val now = System.currentTimeMillis()
        val id = maxOf(now, (notes.maxOfOrNull(Note::id) ?: 0L) + 1L)
        val title = subject.trim().takeIf(String::isNotBlank)
            ?.take(80)
            ?: text.lineSequence().first().trim().take(80).ifBlank { "Общий текст" }
        val note = Note(id, title, text, now)
        val candidate = (listOf(note) + notes).sortedForDisplay()
        runCatching {
            if (editorOpen) repository.save(candidate) else repository.saveAndClearDraft(candidate)
        }.onSuccess {
            notes = candidate
            if (editorOpen) {
                showMessage("Текст сохранён отдельной заметкой; текущая заметка и черновик остались открыты")
            } else {
                draftId = null
                selectedId = id
                loadEntityCache(id)
                updateDraftShortcut()
            }
        }.onFailure { error -> showMessage("Не удалось сохранить текст: ${error.message.orEmpty()}") }
    }

    private fun routeShortcut(intent: android.content.Intent?) {
        val destination = ShortcutNavigation.destination(intent) ?: return
        // Do not discard an editor's pending debounce or interrupt an active recording.
        if (isRecording || isFinishingRecording || (selectedId != null && destination != ShortcutNavigation.Destination.CONTINUE_DRAFT)) {
            showMessage("Завершите текущую заметку или запись")
            return
        }
        when (destination) {
            ShortcutNavigation.Destination.DICTATION -> requestRecording()
            ShortcutNavigation.Destination.NEW_NOTE -> createNote()
            ShortcutNavigation.Destination.SEARCH_NOTES -> { selectedId = null; settingsPage = null; searchFocusRequest++ }
            ShortcutNavigation.Destination.CONTINUE_DRAFT -> draftId?.let { selectedId = it; loadEntityCache(it) }
            ShortcutNavigation.Destination.CAMERA -> { selectedId = null; settingsPage = null; captureImage() }
        }
    }

    private fun updateDraftShortcut() {
        modelSizeExecutor.execute { runCatching { ShortcutNavigation.setDraftShortcutAvailable(applicationContext, draftId != null) } }
    }

    private fun cacheImageFile(path: String): File? = runCatching {
        File(path).canonicalFile.takeIf { it.parentFile == File(cacheDir, "image-import").canonicalFile }
    }.getOrNull()

    private fun requestPinnedShortcut(destination: ShortcutNavigation.Destination) {
        val supported = runCatching { ShortcutNavigation.requestPinnedShortcut(this, destination) }.getOrDefault(false)
        if (!supported) showMessage("Закрепление ярлыков недоступно")
    }

    override fun dismissModelOnboarding() {
        if (!allModelsInstalled()) return
        showModelOnboarding = false
        appPreferences.edit().putBoolean("model_onboarding_seen", true).apply()
    }

    private fun allModelsInstalled() = modelInstalled && qwenInstalled && embeddingInstalled && ocrInstalled

    override fun searchNotes(query: String, semantic: Boolean) {
        val generation = ++searchGeneration
        if (query.isBlank()) {
            searchResults = null
            searchPreviews = emptyMap()
            return
        }
        // Exact matches answer instantly and keep priority: names, numbers and requisites must win
        // over meaning-ordered hits. Title matches rank above body matches.
        val needle = query.trim()
        val titleHits = notes.filter { it.title.contains(needle, ignoreCase = true) }
        val titleIds = titleHits.map(Note::id).toSet()
        val textHits = notes.filter { it.id !in titleIds && it.text.contains(needle, ignoreCase = true) }
        val exact = titleHits + textHits
        searchPreviews = emptyMap()
        searchResults = exact
        // "Точное совпадение" stops here; "По смыслу" re-ranks with the embedding model once ready.
        if (!semantic || !embeddingInstalled) return
        searchHandler.postDelayed({
            if (generation != searchGeneration) return@postDelayed
            localAiRuntime.semanticSearch(needle, notes) { result ->
                if (generation != searchGeneration) return@semanticSearch
                result.onSuccess { matches ->
                    if (matches.isNotEmpty() && !semanticSearchAnnounced) {
                        semanticSearchAnnounced = true
                        showMessage("Совпадения упорядочены по смыслу — работает модель «Поиск по смыслу»")
                    }
                    val exactIds = exact.map(Note::id).toSet()
                    val semanticOrdered = matches
                        .mapNotNull { match -> notes.firstOrNull { it.id == match.noteId } }
                        .filterNot { it.id in exactIds }
                    searchPreviews = matches.mapNotNull { match ->
                        match.matchedFragment?.let { match.noteId to it }
                    }.toMap()
                    searchResults = exact + semanticOrdered
                }.onFailure { error ->
                    Log.w(MODEL_LOG_TAG, "Semantic search failed; text matches stay", error)
                    showMessage("Семантический поиск недоступен: ${error.message}. Показаны текстовые совпадения.")
                }
            }
        }, 350L)
    }

    override fun restoreAiOriginal() {
        val before = aiUndoBefore ?: return
        val after = aiUndoAfter ?: return
        val current = notes.firstOrNull { it.id == after.id } ?: return
        if (current.title != after.title || current.text != after.text) {
            showMessage("Заметка изменилась после обработки; автоматическое восстановление отменено.")
            return
        }
        if (saveEditedNoteAt(before.id, before.title, before.text, System.currentTimeMillis(), preserveAiUndoSnapshot = true)) {
            aiUndoBefore = null
            aiUndoAfter = null
            runCatching { aiUndoSnapshotStore.clear() }.onFailure {
                showMessage("Исходный текст восстановлен, но снимок отмены не удалось очистить.")
            }
        } else showMessage("Не удалось восстановить исходный текст.")
    }

    private fun restoreStoredAiUndo() {
        val snapshot = runCatching { aiUndoSnapshotStore.read() }.getOrElse { error ->
            showMessage("Не удалось прочитать снимок отмены: ${error.message.orEmpty()}")
            return
        } ?: return
        val current = notes.firstOrNull { it.id == snapshot.expectedAfter.id }
        if (current != null && current.title == snapshot.expectedAfter.title && current.text == snapshot.expectedAfter.text) {
            aiUndoBefore = snapshot.original
            aiUndoAfter = snapshot.expectedAfter
        } else {
            aiUndoBefore = null
            aiUndoAfter = null
            runCatching { aiUndoSnapshotStore.clear() }.onFailure { error ->
                showMessage("Снимок отмены устарел и не удалось его очистить: ${error.message.orEmpty()}")
            }
        }
    }

    /** Every local model in display order: speech, text, search. */
    private fun coreModelCards() = listOf(
        ModelCardUi(
            title = "Распознавание речи",
            installed = modelInstalled,
            progress = modelDownloadProgress,
            error = modelDownloadError,
            category = "TinyASR · en-ru-uk",
            icon = R.drawable.ic_shortcut_dictation,
            installedSizeBytes = speechModelBytes,
            onDownload = { downloadModel() },
            onDelete = ::deleteModel,
            expectedSizeBytes = modelDownloadManager.expectedSizeBytes(),
            effectWhenRemoved = "Диктовка и голосовой ввод в заметку перестанут работать, пока модель не будет загружена снова.",
        ),
    ) + listOf(
        ModelCardUi(
            title = "Улучшение текста",
            installed = qwenInstalled,
            progress = aiProgress[Model.QWEN_CORRECTION],
            error = aiErrors[Model.QWEN_CORRECTION],
            category = "Qwen 3.5 0.8B",
            icon = R.drawable.ic_sparkles_24,
            installedSizeBytes = qwenModelBytes,
            onDownload = { downloadAiModel(Model.QWEN_CORRECTION) },
            onDelete = { deleteAiModel(Model.QWEN_CORRECTION) },
            expectedSizeBytes = Model.QWEN_CORRECTION.sizeBytes,
            checking = Model.QWEN_CORRECTION in recoveringModels,
            queued = modelChainRunning && !qwenInstalled && Model.QWEN_CORRECTION !in aiProgress && Model.QWEN_CORRECTION !in recoveringModels,
            effectWhenRemoved = "Действия «Улучшить»: исправление ошибок, структура, чек-листы и заголовки станут недоступны.",
        ),
        ModelCardUi(
            title = "Поиск по смыслу",
            installed = embeddingInstalled,
            progress = aiProgress[Model.EMBEDDING_SEARCH],
            error = aiErrors[Model.EMBEDDING_SEARCH],
            category = "EmbeddingGemma",
            icon = R.drawable.ic_search_24,
            installedSizeBytes = embeddingModelBytes,
            onDownload = { downloadAiModel(Model.EMBEDDING_SEARCH) },
            onDelete = { deleteAiModel(Model.EMBEDDING_SEARCH) },
            expectedSizeBytes = Model.EMBEDDING_SEARCH.sizeBytes,
            checking = Model.EMBEDDING_SEARCH in recoveringModels,
            queued = modelChainRunning && !embeddingInstalled && Model.EMBEDDING_SEARCH !in aiProgress && Model.EMBEDDING_SEARCH !in recoveringModels,
            effectWhenRemoved = "Поиск останется обычным текстовым: заметки будут находиться только по точному совпадению слов.",
        ),
    )

    private fun recoverFinishedDownloads() {
        aiModelDownloadManager.purgeLeftovers()
        val candidates = Model.entries.filter { !aiModelDownloadManager.isInstalled(it) && aiModelDownloadManager.hasRecoverableFile(it) }
        if (candidates.isEmpty()) return
        recoveringModels = candidates.toSet()
        candidates.forEach { model ->
            aiModelDownloadManager.recoverExisting(model) { result ->
                if (isFinishing || isDestroyed) return@recoverExisting
                recoveringModels = recoveringModels - model
                result.onSuccess { recovered ->
                    // The only way a complete-looking file is rejected is a checksum mismatch.
                    if (!recovered) aiErrors = aiErrors + (model to "Файл модели повреждён. Загрузите его ещё раз.")
                    when (model) {
                        Model.QWEN_CORRECTION -> qwenInstalled = recovered
                        Model.EMBEDDING_SEARCH -> embeddingInstalled = recovered
                        else -> ocrInstalled = OcrModelKit.isInstalled(aiModelDownloadManager)
                    }
                    if (recovered) refreshInstalledModelSizes()
                }.onFailure { error ->
                    Log.w(MODEL_LOG_TAG, "Could not verify ${model.fileName}", error)
                    aiErrors = aiErrors + (model to "Не удалось проверить файл модели. Загрузите её ещё раз.")
                }
            }
        }
    }

    override fun downloadAllModels() {
        val started = when {
            !modelInstalled -> downloadModel { downloadAllModels() }
            !qwenInstalled -> downloadAiModel(Model.QWEN_CORRECTION) { downloadAllModels() }
            !embeddingInstalled -> downloadAiModel(Model.EMBEDDING_SEARCH) { downloadAllModels() }
            !ocrInstalled -> downloadOcrKit { downloadAllModels() }
            // Stay on the dialog so the user sees all three "installed" states before pressing "Начать".
            else -> {
                modelChainRunning = false
                return
            }
        }
        modelChainRunning = started
    }

    private fun downloadModel(onSuccess: (() -> Unit)? = null): Boolean {
        if (modelDownloadProgress != null) return false
        modelDownloadError = null
        modelDownloadProgress = 0
        modelDownloadManager.download(
            onProgress = { modelDownloadProgress = it.coerceIn(0, 100) },
            onResult = { result ->
                modelDownloadProgress = null
                result.onSuccess {
                    modelInstalled = true
                    refreshInstalledModelSizes()
                    createTinyAsrEngine()
                    probeEngineLanguages()
                    onSuccess?.invoke()
                }.onFailure { error -> modelChainRunning = false; modelDownloadError = downloadErrorMessage(error) }
            },
        )
        return true
    }

    private fun downloadAiModel(model: Model, onSuccess: (() -> Unit)? = null): Boolean {
        if (aiProgress.isNotEmpty() || recoveringModels.isNotEmpty()) return false
        aiErrors = aiErrors - model
        aiProgress = aiProgress + (model to 0)
        aiModelDownloadManager.download(model, onProgress = { progress ->
            aiProgress = aiProgress + (model to progress.coerceIn(0, 100))
        }, onResult = { result ->
            aiProgress = aiProgress - model
            result.onSuccess {
                when (model) {
                    Model.QWEN_CORRECTION -> qwenInstalled = true
                    Model.EMBEDDING_SEARCH -> embeddingInstalled = true
                    else -> {
                        ocrEngine.reset()
                        ocrInstalled = OcrModelKit.isInstalled(aiModelDownloadManager)
                    }
                }
                refreshInstalledModelSizes()
                // Only the language and embedding models live in this runtime.
                if (model == Model.QWEN_CORRECTION || model == Model.EMBEDDING_SEARCH) resetAiRuntime()
                onSuccess?.invoke()
            }.onFailure { error -> modelChainRunning = false; aiErrors = aiErrors + (model to downloadErrorMessage(error)) }
        })
        return true
    }

    /** Model servers and checksums speak English; the person reading the card does not have to. */
    private fun downloadErrorMessage(error: Throwable): String = when (error) {
        is java.io.IOException -> "Не удалось скачать модель: проверьте подключение и повторите попытку."
        else -> error.message?.takeIf(String::isNotBlank) ?: "Не удалось установить модель"
    }

    /** First line trimmed to a word boundary with an ellipsis, so auto titles never cut mid-word. */
    private fun generatedTitle(firstLine: String?, fallback: String): String {
        val line = firstLine?.trim().orEmpty()
        if (line.isBlank()) return fallback
        if (line.length <= 60) return line
        return line.take(60).substringBeforeLast(' ', line.take(60)) + "…"
    }

    private fun deleteAiModel(model: Model) {
        if (aiProgress.isNotEmpty() || recoveringModels.isNotEmpty()) return
        val deleted = aiModelDownloadManager.delete(model)
        if (deleted) resetAiRuntime()
        if (model == Model.QWEN_CORRECTION) qwenInstalled = !deleted else embeddingInstalled = !deleted
        if (deleted) refreshInstalledModelSizes()
        if (!deleted) aiErrors = aiErrors + (model to "Не удалось удалить модель")
    }

    private fun deleteModel() {
        if (modelDownloadProgress != null) return
        tinyAsrEngine?.release()
        tinyAsrEngine = null
        modelInstalled = !modelDownloadManager.delete()
        if (!modelInstalled) refreshInstalledModelSizes()
        modelDownloadError = if (modelInstalled) "Не удалось удалить модель" else null
        if (modelInstalled) createTinyAsrEngine()
    }

    private fun resetAiRuntime() {
        searchGeneration++
        searchResults = null
        aiGeneration++
        aiReview = null
        localAiRuntime.close()
        localAiRuntime = LocalAiRuntime(this)
    }

    private fun requestRecordingInNote(target: NoteDictationTargetSnapshot) {
        if (!target.isValid() || selectedId != target.noteId ||
            !NoteDictationInsertion.targetMatches(notes.firstOrNull { it.id == target.noteId }, target)) {
            announceDictationIssue("Заметка изменилась перед началом диктовки. Сохраните изменения и попробуйте снова.")
            return
        }
        if (isRecording || isFinishingRecording || pendingDictationInsertion != null) {
            announceDictationIssue("Сначала завершите текущую диктовку.")
            return
        }
        recordingTarget = target
        requestRecording()
    }

    override fun completeDictationInsertion(token: Long, noteId: Long, title: String, body: String): Boolean {
        val pending = pendingDictationInsertion?.takeIf { it.token == token } ?: return false
        val target = pending.target
        if (noteId != target.noteId || title != target.title ||
            NoteDictationInsertion.apply(target, pending.transcript)?.body != body) {
            announceDictationIssue("Вставка не совпала со снимком редактора. Расшифровка доступна отдельной заметкой.")
            return false
        }
        val currentTarget = notes.firstOrNull { it.id == target.noteId }
        val temporaryNote = notes.firstOrNull { it.id == pending.temporaryNoteId }
        if (!NoteDictationInsertion.targetMatches(currentTarget, target) || temporaryNote?.text != pending.transcript) {
            announceDictationIssue("Заметка изменилась во время диктовки. Расшифровка доступна отдельной заметкой.")
            return false
        }
        if (draftId != null && draftId != target.noteId) {
            announceDictationIssue("Не удалось безопасно завершить вставку. Расшифровка доступна отдельной заметкой.")
            return false
        }

        val existingTarget = currentTarget ?: return false
        val updatedTarget = existingTarget.copy(text = body, updatedAt = System.currentTimeMillis())
        val candidate = (notes.filterNot { it.id == target.noteId || it.id == pending.temporaryNoteId } + updatedTarget)
            .sortedForDisplay()
        val targetWasDraft = draftId == target.noteId
        return runCatching {
            if (targetWasDraft) repository.saveAndClearDraft(candidate) else repository.save(candidate)
            notes = candidate
            if (targetWasDraft) draftId = null
            dictationError = null
            true
        }.getOrElse { error ->
            announceDictationIssue("Не удалось вставить диктовку. Расшифровка сохранена отдельной заметкой: ${error.message.orEmpty()}")
            false
        }
    }

    private fun clearInsertionIfTargetMissing() {
        val pending = pendingDictationInsertion ?: return
        if (notes.any { it.id == pending.target.noteId }) return
        pendingDictationInsertion = null
        if (notes.any { it.id == pending.temporaryNoteId }) {
            announceDictationIssue("Целевая заметка больше не существует. Расшифровка сохранена отдельной заметкой.")
        }
    }

    /** Microphone input is dropped until resumed; the session and its text stay alive. */
    override fun pauseRecording() {
        if (!isRecording || isFinishingRecording || recordingPaused) return
        recordingPaused = true
        voiceActivity = false
        recordingPausedAtElapsed = SystemClock.elapsedRealtime()
        if (usingTinyAsr) tinyAsrEngine?.pause() else speechEngine.pause()
        updateDictationNotification()
    }

    override fun resumeRecording() {
        if (!isRecording || isFinishingRecording || !recordingPaused) return
        recordingPaused = false
        recordingPausedAtElapsed?.let { recordingPausedTotalMillis += SystemClock.elapsedRealtime() - it }
        recordingPausedAtElapsed = null
        if (usingTinyAsr) tinyAsrEngine?.resume() else speechEngine.resume()
        updateDictationNotification()
    }

    /** Pushes the live state into the ongoing notification (standard system templates only). */
    private fun updateDictationNotification() {
        if (!isRecording || isFinishingRecording) return
        DictationNotifications.setTranscriptTail(dictationPieces.transcriptText(), partialText)
        val pausedTotal = recordingPausedTotalMillis +
            (recordingPausedAtElapsed?.let { SystemClock.elapsedRealtime() - it } ?: 0L)
        DictationNotifications.setRecordingClock(
            startedAtWallMillis = recordingStartedAtWallMillis,
            pausedTotalMillis = pausedTotal,
            isPaused = recordingPaused,
        )
        DictationNotifications.refresh(this)
    }

    private fun finishRecordingHaptic() {
        if (!recordingStartHapticSent) return
        recordingStartHapticSent = false
        performRecordingHaptic()
    }

    private fun performRecordingHaptic() {
        if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun refreshDictationRecovery() {
        runCatching { dictationJournal.read() }
            .onSuccess { recoveryReadFailed = false; recoverySnapshot = it }
            .onFailure {
                recoveryReadFailed = true
                storageError = "Не удалось прочитать журнал диктовки: ${it.message.orEmpty()}"
            }
    }

    private fun discardRecoveredDictation(snapshot: DictationRecoverySnapshot) {
        if (runCatching { dictationJournal.discard(snapshot.noteId) }.getOrDefault(false)) recoverySnapshot = null
        else storageError = "Не удалось удалить журнал диктовки."
    }

    private fun invalidateAiUndoSnapshot() {
        aiUndoBefore = null
        aiUndoAfter = null
        runCatching { aiUndoSnapshotStore.clear() }.onFailure {
            showMessage("Заметка сохранена, но снимок отмены ИИ не удалось очистить.")
        }
    }

    /** Never overwrite the single recovery draft with a different note. */
    private fun finishPendingDraft(): Boolean {
        val id = draftId ?: return true
        val draft = notes.firstOrNull { it.id == id }
        return runCatching {
            if (draft == null || (draft.title.isBlank() && draft.text.isBlank())) {
                repository.clearDraft()
                notes = notes.filterNot { it.id == id }
                clearInsertionIfTargetMissing()
            } else {
                repository.saveAndClearDraft(notes)
            }
            draftId = null
            true
        }.getOrElse { error ->
            showMessage(error.message ?: "Не удалось сохранить черновик")
            false
        }
    }

    private fun refreshInstalledModelSizes() {
        if (isFinishing || isDestroyed) return
        modelSizeExecutor.execute {
            val speechBytes = modelDownloadManager.installedSizeBytes()
            val qwenBytes = aiModelDownloadManager.installedSizeBytes(Model.QWEN_CORRECTION)
            val embeddingBytes = aiModelDownloadManager.installedSizeBytes(Model.EMBEDDING_SEARCH)
            val ocrBytes = OcrModelKit.installedSizeBytes(aiModelDownloadManager)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    speechModelBytes = speechBytes
                    qwenModelBytes = qwenBytes
                    embeddingModelBytes = embeddingBytes
                    ocrModelBytes = ocrBytes
                }
            }
        }
    }


    private fun saveEditedNoteAt(
        id: Long,
        title: String,
        text: String,
        updatedAt: Long,
        preserveAiUndoSnapshot: Boolean = false,
    ): Boolean {
        if (draftId != null && draftId != id && !finishPendingDraft()) return false
        val updated = notes.firstOrNull { it.id == id }?.copy(
            title = title, text = text, updatedAt = updatedAt,
        ) ?: return false
        val isEmptyDraft = draftId == id && updated.title.isBlank() && updated.text.isBlank()
        return runCatching {
            if (isEmptyDraft && !preserveAiUndoSnapshot) {
                repository.clearDraft()
                return true
            }
            if (draftId == id) repository.saveDraft(updated)
            val candidate = (notes.filterNot { it.id == id || it.id == draftId } + updated)
                .sortedForDisplay()
            if (draftId == id) repository.saveAndClearDraft(candidate) else repository.save(candidate)
            notes = candidate
            if (draftId == id) draftId = null
            if (!preserveAiUndoSnapshot && aiUndoAfter?.id == id &&
                (aiUndoAfter?.title != updated.title || aiUndoAfter?.text != updated.text)) {
                invalidateAiUndoSnapshot()
            }
            true
        }.getOrElse { error ->
            showMessage(error.message ?: "Не удалось сохранить заметку")
            false
        }
    }
}

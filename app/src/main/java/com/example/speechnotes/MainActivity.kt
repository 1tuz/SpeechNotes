package com.example.speechnotes

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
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
import com.example.speechnotes.R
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
import com.example.speechnotes.speech.diarization.SpeakerDiarizationModelKit
import com.example.speechnotes.speech.diarization.SpeakerDiarizationProcessor
import com.example.speechnotes.speech.diarization.SpeakerBlock
import com.example.speechnotes.speech.diarization.LiveSpeakerDiarization
import com.example.speechnotes.speech.diarization.SpeakerTranscript
import com.example.speechnotes.speech.diarization.SpeakerTranscriptStore
import com.example.speechnotes.speech.diarization.SpeakerTurn
import com.example.speechnotes.speech.diarization.TimedUtterance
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
import com.example.speechnotes.speech.native.WrenInstallViewModel
import com.example.speechnotes.speech.native.TranslationModel
import com.example.speechnotes.speech.native.translationLabel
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
import java.util.concurrent.atomic.AtomicLong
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
    private lateinit var diarizationModels: SpeakerDiarizationModelKit
    private lateinit var speakerTranscriptStore: SpeakerTranscriptStore
    private var speakerTranscript by mutableStateOf<SpeakerTranscript?>(null)
    private var speakerProcessingNoteId by mutableStateOf<Long?>(null)
    private var liveSpeakerTurns by mutableStateOf<List<SpeakerTurn>>(emptyList())
    private var liveSpeakerTranscript by mutableStateOf<SpeakerTranscript?>(null)
    private var liveDiarization: LiveSpeakerDiarization? = null
    /** Boundary of the analyzed audio on the capture timeline; 0 while nothing was processed. */
    private var liveSpeakerCoverageMs by mutableStateOf(0L)
    /** Live engine failure, reported once; the transcript keeps working without labels. */
    private var liveSpeakerError by mutableStateOf<String?>(null)
    /** Speaker separation of the recording in progress; every session starts with it off. */
    private var sessionDiarizationEnabled by mutableStateOf(false)
    /** Captured PCM position on the recording timeline, written on the audio worker. */
    private val captureSamples = AtomicLong()
    /** Drops stale live-transcript rebuilds that raced a newer request or a recording restart. */
    private var liveSpeakerRefreshGeneration = 0
    private var recordingAudioFile: File? = null
    private var speakerPlayer: MediaPlayer? = null
    private val speakerWorker = Executors.newSingleThreadExecutor { Thread(it, "speaker-file-cpu") }
    private var diarizationDownload: SpeakerDiarizationModelKit.DownloadHandle? = null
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
    private var diarizationInstalled by mutableStateOf(false)
    private var diarizationDownloadProgress by mutableStateOf<Int?>(null)
    private var diarizationDownloadError by mutableStateOf<String?>(null)
    private var modelDownloadProgress by mutableStateOf<Int?>(null)
    private var modelDownloadError by mutableStateOf<String?>(null)
    private val wren by viewModels<WrenInstallViewModel>()
    private val translators = listOf(Model.TRANSLATION, Model.TRANSLATION_COMPACT)
    private var installedTranslators by mutableStateOf(emptySet<Model>())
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
    private var currentAppLanguage by mutableStateOf(AppLanguage.System)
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
    // State (not a plain field): the language picker sheet reads it live, so chip changes
    // re-render immediately; the running decoder session still keeps the start-time languages.
    private var recordingLanguages by mutableStateOf(LanguageSelection.DEFAULT)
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
        exportQueue.firstOrNull()?.let { exportLauncher.launch("${safeFilename(this, it.title)}.md") }
    }

    private val dictionaryImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error(getString(R.string.error_open_file))
        }.onSuccess { text ->
            val result = dictionaryStore.importText(text, merge = true)
            refreshDictionary()
            postMessage(getString(R.string.dict_rules_added, result.added, result.duplicates, result.invalid))
        }.onFailure { postMessage(getString(R.string.dict_import_failed, it.message.orEmpty())) }
    }

    private val dictionaryExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) runCatching {
            contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(dictionaryStore.exportText()) }
                ?: error(getString(R.string.share_open_failed))
        }.onSuccess { postMessage(getString(R.string.dict_exported)) }
            .onFailure { postMessage(getString(R.string.dict_export_failed, it.message.orEmpty())) }
    }

    private var dictationSetupOpen by mutableStateOf(false)
    private var capturePlayback = false
    private var captureDiarization = false
    private var captureStage: String? = null
    private var lostRecordingTarget = false

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val expected = captureStage == "projection" && capturePlayback && !lostRecordingTarget
        captureStage = null
        val data = result.data
        if (expected && result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            DictationService.startPlayback(this, result.resultCode, data,
                ready = { projection ->
                    if (isFinishing || isDestroyed || isRecording || tinyAsrEngine == null) {
                        DictationService.stop(this)
                        recordingTarget = null
                        announceDictationIssue(getString(R.string.dict_playback_failed))
                    } else startRecording(projection)
                },
                error = {
                    recordingTarget = null
                    announceDictationIssue(getString(R.string.dict_playback_failed))
                })
        } else {
            recordingTarget = null
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        val expected = captureStage == "permission" && !lostRecordingTarget
        captureStage = null
        if (!expected) {
            recordingTarget = null
        } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            beginSelectedCapture()
        } else {
            recordingTarget = null
            announceDictationIssue(getString(R.string.mic_rationale))
        }
    }

    /** Pre-Android 13: the activity base context is wrapped with the stored UI language. */
    override fun attachBaseContext(base: android.content.Context) {
        val language = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AppLanguage.System
        } else {
            AppLocales.stored(base)
        }
        super.attachBaseContext(AppLocales.wrap(base, language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        capturePlayback = savedInstanceState?.getBoolean("capture_playback") ?: false
        captureDiarization = savedInstanceState?.getBoolean("capture_diarization") ?: false
        captureStage = savedInstanceState?.getString("capture_stage")
        lostRecordingTarget = savedInstanceState?.getBoolean("capture_had_target") == true
        dictationSetupOpen = savedInstanceState?.getBoolean("capture_setup_open") == true && !lostRecordingTarget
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
        speakerTranscriptStore = SpeakerTranscriptStore(this)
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
        diarizationModels = SpeakerDiarizationModelKit(this)
        diarizationInstalled = diarizationModels.isInstalled()
        aiModelDownloadManager = AiModelDownloadManager(this)
        localAiRuntime = LocalAiRuntime(this)
        modelInstalled = modelDownloadManager.isInstalled()
        installedTranslators = translators.filter(aiModelDownloadManager::isInstalled).toSet()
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
        currentAppLanguage = AppLocales.effective(this)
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

            override fun onCapturedPcm(samples: ShortArray, count: Int) {
                // Single writer on the audio worker; read from UI when separation joins mid-way.
                captureSamples.addAndGet(count.toLong())
                liveDiarization?.offer(samples, count)
            }

            override fun onAudioArchiveReady(noteId: Long, file: File) {
                if (isRecording && tinyAsrEngine?.activeSessionId == noteId) recordingAudioFile = file
                else file.delete()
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
                scheduleLiveSpeakerRefresh()
            }

            override fun onReplaceResult(text: String) {
                dictationPieces = splitParagraphs(corrected(text))
                partialText = ""
                dictationError = null
                updateDictationNotification()
                scheduleLiveSpeakerRefresh()
            }

            override fun onLanguageStatusChanged(status: SpeechLanguageStatus) {
                dictationLanguageStatus = status
                DictationNotifications.setLanguageStatus(status)
                updateDictationNotification()
            }

            override fun onLanguageFallback(languageTag: String) {
                postMessage(getString(R.string.dict_error_system_lang))
            }

            override fun onError(errorCode: Int, message: String) {
                if (errorCode == SpeechRecognizer.ERROR_NO_MATCH ||
                    errorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) return
                dictationError = when (errorCode) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> getString(R.string.dict_error_no_mic)
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        getString(R.string.dict_error_network)
                    else -> getString(R.string.dict_error_generic, message)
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
            liveSpeakerTranscript = liveSpeakerTranscript,
            diarizationActive = sessionDiarizationEnabled,
            diarizationAvailable = diarizationInstalled,
            diarizationError = liveSpeakerError,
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
        speakerTranscript = speakerTranscript,
        speakerProcessingNoteId = speakerProcessingNoteId,
        liveSpeakerTurns = liveSpeakerTurns,
        diarizationInstalled = diarizationInstalled,
        dictationSetupOpen = dictationSetupOpen,
        playbackCaptureAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
        diarizationDownloadProgress = diarizationDownloadProgress,
        diarizationError = diarizationDownloadError,
        diarizationExpectedSize = diarizationModels.expectedSizeLabel,
        speechModelInstalled = modelInstalled && TinyAsrEngine.isAvailable(),
        ocrModelInstalled = ocrInstalled && OcrModelKit.isSupported(),
        aiModelInstalled = qwenInstalled,
        translators = TranslationModel.available(wren.installed, installedTranslators),
        showModelOnboarding = showModelOnboarding,
        themeMode = currentThemeMode,
        palette = themePalette,
        dynamicColorEnabled = dynamicColorEnabled,
        creationBehavior = noteCreationBehavior,
        appLanguage = currentAppLanguage,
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

    /** Resource-free corrector reasons become localized dictionary errors here. */
    private fun correctorError(reason: RecognitionCorrector.RejectReason?): String? = when (reason) {
        RecognitionCorrector.RejectReason.EMPTY_SOURCE -> getString(R.string.corrector_empty_source)
        RecognitionCorrector.RejectReason.EMPTY_REPLACEMENT -> getString(R.string.corrector_empty_replacement)
        RecognitionCorrector.RejectReason.ALREADY_CORRECT -> getString(R.string.corrector_already_correct)
        RecognitionCorrector.RejectReason.DUPLICATE -> getString(R.string.corrector_duplicate)
        null -> null
    }

    private fun postMessage(text: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        message = UiMessage(++messageId, text, actionLabel, onAction)
    }

    override fun showMessage(text: String) = postMessage(text)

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
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(getString(R.string.dict_title), text))
    }

    // ---- Home ----

    override fun selectNote(id: Long) {
        if (selectedId != id) { speakerPlayer?.release(); speakerPlayer = null }
        selectedId = id
        loadEntityCache(id)
    }

    /** The cached recognition is what makes relative dates stable between note visits. */
    private fun loadEntityCache(noteId: Long) {
        entityCache = entityIndexStore.load(noteId)
        speakerTranscript = runCatching { speakerTranscriptStore.load(noteId) }
            .onFailure { Log.w("SpeakerDiarization", "Could not read speaker labels", it) }
            .getOrNull()
    }

    private fun timedUtterances(text: String, segments: List<com.example.speechnotes.speech.native.DictationSegment>): List<TimedUtterance> {
        val result = ArrayList<TimedUtterance>()
        var unmatched = 0
        var cursor = 0
        for (segment in segments.sortedBy { it.order }) {
            val spoken = segment.text.trim()
            val start = segment.startSeconds?.takeIf(Double::isFinite)?.let { (it * 1_000).toLong() }
            val end = segment.endSeconds?.takeIf(Double::isFinite)?.let { (it * 1_000).toLong() }
            if (spoken.isBlank() || start == null || end == null || end <= start) continue
            val offset = text.indexOf(spoken, cursor)
            if (offset < 0) {
                // A manual recognition fix may have changed these words; the block loses its timecode.
                unmatched++
                Log.d("SpeakerDiag", "segment order=${segment.order} not matched cursor=$cursor textLen=${text.length}")
                continue
            }
            result += TimedUtterance(offset, offset + spoken.length, start, end)
            cursor = offset + spoken.length
        }
        if (unmatched > 0) Log.d("SpeakerDiag", "utterances=${result.size} unmatched=$unmatched")
        return result
    }

    /**
     * Rebuilds the live speaker transcript off the UI thread: the journal read and the utterance
     * matching are file/string work that must not run inside a recognition callback. Blocks exist
     * as soon as ASR utterances do, so unanalyzed spans render as pending (timecode only) instead
     * of a permanent "Спикер не определён". A generation counter plus a text re-check drop results
     * that raced a newer request or the next recording.
     */
    private fun scheduleLiveSpeakerRefresh() {
        if (!isRecording) return
        val text = dictationPieces.transcriptText()
        val turns = liveSpeakerTurns
        val coverageMs = liveSpeakerCoverageMs
        val generation = ++liveSpeakerRefreshGeneration
        speakerWorker.execute {
            val segments = runCatching { dictationJournal.read()?.segments.orEmpty() }
                .onFailure { Log.w("SpeakerDiarization", "Could not read journal for live labels", it) }
                .getOrDefault(emptyList())
            val utterances = timedUtterances(text, segments)
            val transcript = SpeakerTranscript(
                text,
                SpeakerTranscript.align(text, utterances, turns),
                utterances = utterances,
                speakerCoverageMs = coverageMs,
            )
            runOnUiThread {
                if (generation != liveSpeakerRefreshGeneration || !isRecording) return@runOnUiThread
                // A newer piece may have landed while the journal was read; skip stale labels.
                if (text == dictationPieces.transcriptText()) liveSpeakerTranscript = transcript
            }
        }
    }

    /**
     * Starts live speaker inference at [startSample] on the capture timeline. Turns collected
     * before a mid-session restart are preserved: their spans end before the new engine begins,
     * so a plain concatenation keeps every earlier label without overlapping duplicates.
     */
    private fun buildLiveDiarization(startSample: Long): LiveSpeakerDiarization {
        val preserved = liveSpeakerTurns
        val previousCoverage = liveSpeakerCoverageMs
        return LiveSpeakerDiarization(
            this,
            startSample = startSample,
            onResult = { turns, coveredUntilMs ->
                liveSpeakerTurns = if (preserved.isEmpty()) turns else (preserved + turns).sortedBy(SpeakerTurn::startMs)
                liveSpeakerCoverageMs = maxOf(previousCoverage, coveredUntilMs)
                Log.d("SpeakerDiag", "live turns=${turns.size} coveredUntilMs=$coveredUntilMs total=${liveSpeakerTurns.size}")
                scheduleLiveSpeakerRefresh()
            },
            onError = { error ->
                liveSpeakerError = getString(R.string.diarization_error_live, error.message ?: getString(R.string.diarization_engine_error))
                postMessage(getString(R.string.diarization_start_failed))
            },
        )
    }

    override fun setSessionDiarization(enabled: Boolean) {
        if (!isRecording || isFinishingRecording || !usingTinyAsr || !diarizationInstalled) return
        if (enabled == sessionDiarizationEnabled) return
        sessionDiarizationEnabled = enabled
        if (enabled) {
            liveSpeakerError = null
            liveDiarization?.stop()
            liveDiarization = buildLiveDiarization(captureSamples.get())
        } else {
            // Inference stops, but collected turns and the transcript stay: re-enabling shows
            // the earlier labels again and analysis resumes from the current position.
            liveDiarization?.stop()
            liveDiarization = null
        }
        postMessage(getString(if (enabled) R.string.diarization_snackbar_on else R.string.diarization_snackbar_off))
    }

    private fun scheduleSpeakerRefinement(
        noteId: Long,
        text: String,
        uri: Uri,
        audioFile: File?,
        utterances: List<TimedUtterance>,
    ) {
        val initial = SpeakerTranscript(text, emptyList(), audioPath = uri.toString(), utterances = utterances)
        runCatching { speakerTranscriptStore.save(noteId, initial) }
            .onFailure { Log.w("SpeakerDiarization", "Could not save speaker processing state", it) }
        if (selectedId == noteId) speakerTranscript = initial
        speakerProcessingNoteId = noteId
        speakerWorker.execute {
            val result = runCatching { SpeakerDiarizationProcessor.processFile(applicationContext, uri) }
            runOnUiThread {
                if (speakerProcessingNoteId == noteId) speakerProcessingNoteId = null
                result.onSuccess { turns ->
                    val note = notes.firstOrNull { it.id == noteId } ?: return@onSuccess
                    val aligned = SpeakerTranscript(text, SpeakerTranscript.align(text, utterances, turns),
                        audioPath = uri.toString(), utterances = utterances)
                        .rebaseText(note.text)
                    val existing = runCatching { speakerTranscriptStore.load(noteId) }.getOrNull()
                    val preserved = if (existing == null) aligned else aligned.copy(
                        names = existing.names,
                        blocks = aligned.blocks.map { block ->
                            val manual = existing.blocks.filter(SpeakerBlock::manual).maxByOrNull { old ->
                                (minOf(old.endOffset, block.endOffset) - maxOf(old.startOffset, block.startOffset)).coerceAtLeast(0)
                            }
                            if (manual != null && minOf(manual.endOffset, block.endOffset) > maxOf(manual.startOffset, block.startOffset))
                                block.copy(speakerId = manual.speakerId, manual = true)
                            else block
                        },
                    )
                    runCatching { speakerTranscriptStore.save(noteId, preserved) }
                        .onFailure { Log.w("SpeakerDiarization", "Could not save speaker labels", it) }
                    if (selectedId == noteId) speakerTranscript = preserved
                }.onFailure { error ->
                    Log.w("SpeakerDiarization", "Speaker refinement failed", error)
                    // The note text stays usable; a later run can reuse the retained source audio.
                    if (selectedId == noteId) postMessage(getString(R.string.speaker_refine_failed))
                    if (audioFile != null && !audioFile.exists()) speakerTranscript = null
                }
            }
        }
    }

    private fun editSpeakerTranscript(noteId: Long, edit: (SpeakerTranscript) -> SpeakerTranscript?): Unit {
        val note = notes.firstOrNull { it.id == noteId } ?: return
        runCatching {
            val current = speakerTranscriptStore.load(noteId)?.rebaseText(note.text) ?: return@runCatching
            val updated = edit(current) ?: return@runCatching
            speakerTranscriptStore.save(noteId, updated)
            if (selectedId == noteId) speakerTranscript = updated
        }.onFailure { error -> postMessage(getString(R.string.speaker_edit_failed, error.message.orEmpty())) }
    }

    override fun renameSpeaker(noteId: Long, speakerId: Int, name: String) =
        editSpeakerTranscript(noteId) { it.renameSpeaker(speakerId, name) }

    override fun assignSpeaker(noteId: Long, blockIndex: Int, speakerId: Int) =
        editSpeakerTranscript(noteId) { it.assignSpeaker(blockIndex, speakerId) }

    override fun newSpeaker(noteId: Long, blockIndex: Int) = editSpeakerTranscript(noteId) { transcript ->
        val nextId = (transcript.blocks.mapNotNull(SpeakerBlock::speakerId) + transcript.names.keys)
            .maxOrNull()?.plus(1) ?: 0
        transcript.assignSpeaker(blockIndex, nextId)
    }

    override fun mergeSpeakers(noteId: Long, sourceId: Int, targetId: Int) =
        editSpeakerTranscript(noteId) { it.mergeSpeakers(sourceId, targetId) }

    override fun splitSpeakerBlock(noteId: Long, blockIndex: Int, offset: Int) =
        editSpeakerTranscript(noteId) { transcript ->
            transcript.splitBlock(blockIndex, offset).also { result ->
                if (result == null) postMessage(getString(R.string.speaker_split_no_boundary))
            }
        }

    override fun seekSpeakerAudio(noteId: Long, timeMs: Long) {
        val path = runCatching { speakerTranscriptStore.load(noteId)?.audioPath }.getOrNull()
        if (path.isNullOrBlank()) {
            postMessage(getString(R.string.speaker_audio_missing))
            return
        }
        speakerPlayer?.release()
        speakerPlayer = runCatching {
            MediaPlayer().apply {
                setDataSource(this@MainActivity, Uri.parse(path))
                setOnPreparedListener { player -> player.seekTo(timeMs.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()); player.start() }
                setOnCompletionListener { player -> player.release(); if (speakerPlayer === player) speakerPlayer = null }
                setOnErrorListener { player, _, _ ->
                    player.release()
                    if (speakerPlayer === player) speakerPlayer = null
                    postMessage(getString(R.string.speaker_audio_play_failed))
                    true
                }
                prepareAsync()
            }
        }.getOrElse { error ->
            postMessage(getString(R.string.speaker_audio_open_failed, error.message.orEmpty()))
            null
        }
    }

    override fun createNote() {
        if (!finishPendingDraft()) return
        val now = System.currentTimeMillis()
        val id = maxOf(now, (notes.maxOfOrNull(Note::id) ?: 0L) + 1L)
        notes = listOf(Note(id, "", "", now)) + notes
        draftId = id
        selectedId = id
        entityCache = null
        speakerTranscript = null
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
            postMessage(getString(R.string.camera_open_failed, it.message.orEmpty()))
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
            imageImport = current.copy(recognizing = false, error = getString(R.string.ocr_unsupported_build))
            return
        }
        if (!ocrInstalled) {
            imageImport = current.copy(recognizing = false, error = getString(R.string.ocr_kit_missing))
            return
        }
        val generation = imageImportGeneration
        imageImport = current.copy(recognizing = true, recognizedText = null, originalRecognizedText = null, improvedText = null, error = null, improvementError = null)
        imageImportExecutor.execute {
            val result = runCatching { ImageImportProcessor.load(this, current.uri, current.rotation, current.crop, current.cropSelection) }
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
                            ocrText.isBlank() -> getString(R.string.qr_result, qrPayload)
                            else -> ocrText + "\n\n" + getString(R.string.qr_result, qrPayload)
                        }
                        imageImport = imageImport?.copy(
                            recognizing = false,
                            recognizedText = combined,
                            originalRecognizedText = combined,
                            error = if (combined.isBlank()) recognized.exceptionOrNull()?.message else null,
                        )
                    }
                }.onFailure { error -> imageImport = imageImport?.copy(recognizing = false, error = error.message ?: getString(R.string.image_open_failed)) }
            }
        }
    }

    override fun improveImportedImageText() {
        val current = imageImport ?: return
        val source = current.recognizedText?.takeIf(String::isNotBlank) ?: return
        if (!qwenInstalled) {
            imageImport = current.copy(improvementError = getString(R.string.qwen_missing))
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
                    imageImport = latest.copy(improving = false, improvementProgress = null, improvementError = getString(R.string.image_text_changed))
                } else {
                    imageImport = latest.copy(improving = false, improvementProgress = null, improvementError = null, improvedText = suggestion.suggestedText)
                }
            }.onFailure { error ->
                imageImport = latest.copy(improving = false, improvementProgress = null, improvementError = error.message ?: getString(R.string.ai_improve_failed))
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
            imageImport = imageImport?.copy(error = getString(R.string.image_no_text))
            return
        }
        cancelImageImprovement()
        if (!finishPendingDraft()) return
        val now = System.currentTimeMillis()
        val id = maxOf(now, (notes.maxOfOrNull(Note::id) ?: 0L) + 1L)
        val title = generatedTitle(text.lineSequence().firstOrNull(), getString(R.string.image_text_title))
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
        }.onFailure { postMessage(getString(R.string.note_save_failed, it.message.orEmpty())) }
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
    override fun saveAudioTranscript(text: String, uri: Uri, utterances: List<TimedUtterance>) {
        val transcript = text.trim()
        if (transcript.isBlank()) {
            postMessage(getString(R.string.audio_no_text))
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
            // Imported audio is refined whenever the separation model exists: installing the
            // package is the opt-in; dictation sessions are controlled by their own toggle.
            if (diarizationInstalled) {
                val shift = text.indexOf(transcript).coerceAtLeast(0)
                val adjusted = utterances.mapNotNull { item ->
                    val start = item.startOffset - shift
                    val end = item.endOffset - shift
                    if (start >= 0 && end <= transcript.length && end > start) item.copy(startOffset = start, endOffset = end)
                    else null
                }
                scheduleSpeakerRefinement(id, transcript, uri, null, adjusted)
            }
            audioImport = null
            updateDraftShortcut()
        }.onFailure { postMessage(getString(R.string.note_save_failed, it.message.orEmpty())) }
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
            .onFailure { postMessage(it.message ?: getString(R.string.note_save_failed_generic)) }
    }

    override fun shareNotes(ids: List<Long>, asMarkdownFile: Boolean) {
        val selected = ids.mapNotNull { id -> notes.firstOrNull { it.id == id } }
        if (selected.isEmpty()) return
        runCatching {
            if (asMarkdownFile) NoteSharing.shareMarkdown(this, selected) else NoteSharing.shareText(this, selected)
        }.onFailure { postMessage(getString(R.string.notes_preparing_share_failed, it.message.orEmpty())) }
    }

    override fun copyNotes(ids: List<Long>) {
        val selected = ids.mapNotNull { id -> notes.firstOrNull { it.id == id } }
        if (selected.isEmpty()) return
        NoteSharing.copy(this, selected)
        postMessage(if (selected.size == 1) getString(R.string.note_copied_snackbar) else getString(R.string.notes_copied_snackbar, selected.size))
    }

    override fun exportNotes(ids: List<Long>) {
        val selected = ids.mapNotNull { id -> notes.firstOrNull { it.id == id } }
        if (selected.isEmpty()) return
        exportQueue = selected
        exportLauncher.launch("${safeFilename(this, selected[0].title)}.md")
    }

    private fun exportTo(uris: List<Uri>, targets: List<Note>) {
        runCatching { NoteSharing.exportTo(this, uris, targets) }
            .onSuccess { postMessage(getString(R.string.markdown_saved)) }
            .onFailure { postMessage(getString(R.string.markdown_save_failed, it.message.orEmpty())) }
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
            if (selectedId in ids) { speakerPlayer?.release(); speakerPlayer = null; speakerTranscript = null }
            // Keep sidecars through the snackbar undo window, then remove orphaned audio too.
            Handler(Looper.getMainLooper()).postDelayed({
                ids.filterNot { id -> notes.any { it.id == id } }.forEach { id ->
                    runCatching {
                        val source = speakerTranscriptStore.load(id)?.audioPath
                        speakerTranscriptStore.delete(id)
                        source?.let { path ->
                            val uri = Uri.parse(path)
                            if (uri.scheme == "file") {
                                val file = File(uri.path.orEmpty())
                                if (file.canonicalPath.startsWith(filesDir.canonicalPath + File.separator)) file.delete()
                            }
                        }
                    }.onFailure { Log.w("SpeakerDiarization", "Could not remove deleted note audio", it) }
                }
            }, 15_000L)
            // A note deleted from an active search list disappears from it immediately.
            searchResults = searchResults?.filterNot { it.id in ids }
            searchPreviews = searchPreviews.filterKeys { it !in ids }
            if (draftId in ids) draftId = null
            clearInsertionIfTargetMissing()
            if (aiUndoAfter?.id in ids) invalidateAiUndoSnapshot()
            if (aiReview != null && aiReview?.noteId in ids) dismissAiReview()
            selectedId = selectedId?.takeUnless { it in ids }
            postMessage(
                if (removed.size == 1) getString(R.string.note_deleted_snackbar) else getString(R.string.notes_deleted_snackbar, removed.size),
                actionLabel = getString(R.string.common_undo),
            ) { restoreNotes(removed) }
        }.onFailure { postMessage(it.message ?: getString(R.string.note_delete_failed)) }
    }

    private fun restoreNotes(removed: List<Note>) {
        val resurrected = removed.filterNot { note -> notes.any { it.id == note.id } }
        if (resurrected.isEmpty()) return
        val candidate = (notes + resurrected).sortedForDisplay()
        runCatching { repository.save(candidate) }
            .onSuccess { notes = candidate }
            .onFailure { postMessage(getString(R.string.note_restore_failed, it.message.orEmpty())) }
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
            .onFailure { postMessage(getString(R.string.lang_save_failed)); return }
        languageSelection = resolved
        // Keep the dictation picker sheet reactive: it shows the pending whitelist even while
        // the current recording's decoder still runs with the start-time languages.
        if (isRecording) recordingLanguages = resolved
        Log.i(MODEL_LOG_TAG, "languages set: ${resolved.languagesCsv} (start ${resolved.startLanguage})")
    }

    override fun dictionaryAdd(source: String, replacement: String): String? {
        if (dictionaryStore.add(source, replacement) == null) {
            return correctorError(RecognitionCorrector.validate(source, replacement, dictionaryRules)) ?: getString(R.string.dict_rule_not_added)
        }
        refreshDictionary()
        return null
    }

    override fun dictionaryUpdate(id: Long, source: String, replacement: String): String? {
        if (!dictionaryStore.update(id, source, replacement)) {
            return correctorError(RecognitionCorrector.validate(source, replacement, dictionaryRules, id)) ?: getString(R.string.dict_rule_edit_failed)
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
            title = getString(R.string.ocr_kit_title),
            installed = ocrInstalled,
            progress = OcrModelKit.models.firstNotNullOfOrNull { aiProgress[it] },
            error = OcrModelKit.models.firstNotNullOfOrNull { aiErrors[it] },
            category = "PP-OCRv5 · ru, uk, en",
            icon = R.drawable.ic_abc_24,
            installedSizeBytes = ocrModelBytes,
            onDownload = { downloadOcrKit() },
            onDelete = { deleteOcrKit() },
            expectedSizeBytes = OcrModelKit.downloadBytes(aiModelDownloadManager),
            checking = OcrModelKit.models.any { it in recoveringModels },
            queued = modelChainRunning && !ocrInstalled &&
                OcrModelKit.models.none { it in aiProgress || it in recoveringModels },
            effectWhenRemoved = getString(R.string.delete_warning_ocr),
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
            postMessage(getString(R.string.ai_model_missing))
            return
        }
        if (isRecording || isFinishingRecording) {
            postMessage(getString(R.string.ai_dictation_busy))
            return
        }
        val note = notes.firstOrNull { it.id == id } ?: return
        val start = minOf(selectionStart, selectionEnd).coerceIn(0, note.text.length)
        val end = maxOf(selectionStart, selectionEnd).coerceIn(0, note.text.length)
        // A title is always made for the whole note; the other actions honour the selection.
        val selection = if (start < end && action != NoteTextAction.TITLE) start until (end - 1) else null
        if (selection == null && note.text.isBlank()) {
            postMessage(getString(R.string.ai_empty_note))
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
                    error = getString(R.string.ai_note_changed),
                )
                return@processNoteText
            }
            result.onSuccess { suggestion ->
                if (suggestion.sourceSnapshot != source) {
                    aiReview = review.copy(
                        isRunning = false, isCancelling = false, progress = null,
                        error = getString(R.string.ai_source_changed),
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
                    error = if (error is CancellationException) getString(R.string.ai_stopped_partial)
                    else error.message ?: getString(R.string.ai_improve_failed),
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
            postMessage(getString(R.string.ai_apply_note_changed))
            return
        }
        val after = if (isTitle) note.copy(title = result.trim().take(MAX_AUTO_TITLE_CHARS), updatedAt = note.updatedAt)
        else note.copy(text = result, updatedAt = System.currentTimeMillis())
        val previousSnapshotRead = runCatching { aiUndoSnapshotStore.read() }
        if (previousSnapshotRead.isFailure) {
            postMessage(getString(R.string.ai_undo_read_failed))
            return
        }
        val previousSnapshot = previousSnapshotRead.getOrNull()
        if (runCatching { aiUndoSnapshotStore.write(AiUndoSnapshot(note, after)) }.isFailure) {
            postMessage(getString(R.string.ai_undo_save_failed))
            return
        }
        val saved = saveEditedNoteAt(note.id, after.title, after.text, after.updatedAt, preserveAiUndoSnapshot = true)
        if (saved) {
            aiUndoBefore = note
            aiUndoAfter = after
            aiReview = null
            if (review.unchangedChunks > 0) {
                postMessage(getString(R.string.ai_unchanged_chunks, review.unchangedChunks))
            } else if (!isTitle) {
                postMessage(getString(R.string.ai_applied_undoable), actionLabel = getString(R.string.common_undo)) { restoreAiOriginal() }
            }
        } else {
            runCatching {
                if (previousSnapshot == null) aiUndoSnapshotStore.clear() else aiUndoSnapshotStore.write(previousSnapshot)
            }
            aiUndoBefore = previousSnapshot?.original
            aiUndoAfter = previousSnapshot?.expectedAfter
            postMessage(getString(R.string.ai_apply_save_failed))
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
                launchEntityIntent(intent, getString(R.string.entity_calendar_missing))
            }
            is com.example.speechnotes.entities.EntitySystemAction.Reminder -> {
                val scheduled = reminderStore.schedule(action.timeMillis, action.label, action.noteId)
                if (!scheduled) {
                    postMessage(getString(R.string.entity_reminder_failed))
                    return
                }
                val notificationsBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                when {
                    notificationsBlocked -> postMessage(getString(R.string.entity_reminder_set_quiet))
                    else -> postMessage(getString(R.string.entity_reminder_set))
                }
            }
            is com.example.speechnotes.entities.EntitySystemAction.Url -> {
                if (action.url.isBlank()) return
                launchEntityIntent(Intent(Intent.ACTION_VIEW, Uri.parse(action.url)), getString(R.string.entity_link_no_app))
            }
            is com.example.speechnotes.entities.EntitySystemAction.Dial -> {
                if (action.phone.isBlank()) return
                launchEntityIntent(
                    Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + action.phone.filter { it.isDigit() || it == '+' })),
                    getString(R.string.entity_dial_missing),
                )
            }
            is com.example.speechnotes.entities.EntitySystemAction.Email -> {
                if (action.to.isBlank()) return
                launchEntityIntent(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$action.to")), getString(R.string.entity_mail_missing))
            }
            is com.example.speechnotes.entities.EntitySystemAction.Map -> {
                if (action.query.isBlank()) return
                launchEntityIntent(
                    Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(action.query))),
                    getString(R.string.entity_maps_missing),
                )
            }
        }
    }

    private fun launchEntityIntent(intent: Intent, failureText: String) {
        runCatching { startActivity(intent) }
            .onFailure { postMessage(failureText) }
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
            postMessage(getString(R.string.audio_import_save_separate))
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
            postMessage(getString(R.string.asr_model_missing))
            return
        }
        if (aiReview?.isRunning == true) {
            recordingTarget = null
            postMessage(getString(R.string.ai_processing_busy))
            return
        }
        if (pendingDictationInsertion != null) {
            recordingTarget = null
            announceDictationIssue(getString(R.string.insertion_busy))
            return
        }
        if (recoveryReadFailed || recoverySnapshot != null) {
            recordingTarget = null
            storageError = getString(R.string.recovery_blocker)
            return
        }
        capturePlayback = false
        captureDiarization = false
        lostRecordingTarget = false
        dictationSetupOpen = true
    }

    override fun confirmDictationSetup(playback: Boolean, diarization: Boolean) {
        if (!dictationSetupOpen || lostRecordingTarget) return
        dictationSetupOpen = false
        capturePlayback = playback && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        captureDiarization = diarization && diarizationInstalled
        requestCapturePermissions()
    }

    override fun dismissDictationSetup() {
        dictationSetupOpen = false
        recordingTarget = null
    }

    override fun openDictationModels() {
        dismissDictationSetup()
        openModels()
    }

    private fun requestCapturePermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            // Only makes the ongoing-dictation notification visible; the recording works either way.
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isEmpty()) beginSelectedCapture() else {
            captureStage = "permission"
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun beginSelectedCapture() {
        if (capturePlayback && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val manager = getSystemService(android.media.projection.MediaProjectionManager::class.java)
            captureStage = "projection"
            runCatching { projectionLauncher.launch(manager.createScreenCaptureIntent()) }.onFailure {
                captureStage = null
                recordingTarget = null
                announceDictationIssue(getString(R.string.dict_playback_failed))
            }
        } else {
            startRecording()
        }
    }

    private fun startRecording(projection: android.media.projection.MediaProjection? = null) {
        if (isRecording || isFinishingRecording) return
        recordingStartHapticSent = false
        dictationPieces = emptyList()
        partialText = ""
        lastNotificationPartialUpdate = 0L
        dictationError = null
        voiceActivity = false
        waveform.reset()
        sessionCorrections.clear()
        recordingAudioFile = null
        liveSpeakerTurns = emptyList()
        liveSpeakerTranscript = null
        recordingStartedAtElapsedMillis = SystemClock.elapsedRealtime()
        isCancellingRecording = false
        recordingPaused = false
        usingTinyAsr = tinyAsrEngine != null
        sessionDiarizationEnabled = captureDiarization && diarizationInstalled
        liveSpeakerError = null
        liveSpeakerCoverageMs = 0L
        captureSamples.set(0L)
        liveSpeakerTurns = emptyList()
        liveSpeakerTranscript = null
        liveSpeakerRefreshGeneration++
        liveDiarization?.stop()
        liveDiarization = if (sessionDiarizationEnabled) buildLiveDiarization(0L) else null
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
        DictationControls.onProjectionStopped = {
            finishRecording(save = true)
            postMessage(getString(R.string.dict_playback_stopped))
        }
        isRecording = true
        // Keeps the microphone alive when the app goes to the background; recording works without it too.
        if (projection == null) runCatching { DictationService.start(this) }
        updateDictationNotification()
        if (usingTinyAsr) {
            // The session takes the languages of this moment; later changes wait for the next one.
            tinyAsrEngine?.languages = languageSelection.allowed
            tinyAsrEngine?.startLanguage = languageSelection.startLanguage
            tinyAsrEngine?.updateCorrectionRules(dictionaryStore.rules() + sessionCorrections)
            // Archive from the first block whenever the model exists: enabling separation
            // mid-recording needs the whole timeline for the final refinement to align.
            tinyAsrEngine?.archiveAudio = diarizationInstalled
            tinyAsrEngine?.playbackProjection = projection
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
        liveDiarization?.stop()
        liveDiarization = null
        recordingAudioFile?.delete()
        recordingAudioFile = null
        liveSpeakerTurns = emptyList()
        liveSpeakerTranscript = null
        liveSpeakerCoverageMs = 0L
        liveSpeakerRefreshGeneration++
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
        liveDiarization?.stop()
        liveDiarization = null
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
            storageError = getString(R.string.journal_read_failed, it.message.orEmpty())
            null
        } else null
        // Pieces come first: a fix made during the recording lives there and nowhere else.
        val text = listOf(dictationPieces.transcriptText().ifBlank { journalSnapshot?.transcript.orEmpty() }, partialText)
            .filter(String::isNotBlank).joinToString(" ").trim()
        if (text.isBlank()) {
            recordingAudioFile?.delete()
            recordingAudioFile = null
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
            keepUnsavedDictation(text, journalSnapshot, getString(R.string.draft_prev_save_failed))
            return
        }
        val now = System.currentTimeMillis()
        val id = journalSnapshot?.noteId ?: maxOf(now, (notes.maxOfOrNull(Note::id) ?: 0L) + 1L)
        if (notes.any { it.id == id }) {
            recordingTarget = null
            storageError = getString(R.string.dict_id_collision)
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
                val audioFile = recordingAudioFile
                recordingAudioFile = null
                if (audioFile != null && sessionDiarizationEnabled && diarizationInstalled) {
                    scheduleSpeakerRefinement(id, text, Uri.fromFile(audioFile), audioFile,
                        timedUtterances(text, journalSnapshot?.segments.orEmpty()))
                } else audioFile?.delete()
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
                            if (!journalAcknowledged) getString(R.string.insertion_journal_failed)
                            else getString(R.string.insertion_position_changed),
                        )
                    }
                } else {
                    journalSnapshot?.let { snapshot ->
                        if (!runCatching { dictationJournal.acknowledgeSaved(snapshot.noteId) }.getOrDefault(false)) refreshDictationRecovery()
                    }
                    scheduleTitleSuggestion(note.id)
                    postMessage(getString(R.string.note_saved_snackbar))
                }
            }
            .onFailure { error ->
                recordingAudioFile?.delete()
                recordingAudioFile = null
                // Keep the transcript recoverable as a draft if committing the note list fails.
                runCatching { repository.saveDraft(note) }
                    .onSuccess {
                        notes = candidate
                        draftId = id
                        if (insertionTarget == null) { selectedId = id; loadEntityCache(id) }
                        postMessage(getString(R.string.dict_draft_note))
                    }
                    .onFailure {
                        keepUnsavedDictation(text, journalSnapshot, getString(R.string.dict_write_failed, error.message ?: getString(R.string.storage_error_generic)))
                    }
                if (journalSnapshot != null) refreshDictationRecovery()
            }
        recordingTarget = null
        liveSpeakerTurns = emptyList()
        liveSpeakerTranscript = null
        liveSpeakerCoverageMs = 0L
        liveSpeakerRefreshGeneration++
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
            dictationError = "$reason ${getString(R.string.keep_journal_suffix)}"
        } else {
            copyToClipboard(text)
            dictationError = "$reason ${getString(R.string.keep_clipboard_suffix)}"
        }
        postMessage(dictationError.orEmpty())
    }

    private fun restoreDictation(snapshot: DictationRecoverySnapshot) {
        if (storageError != null || !finishPendingDraft()) return
        val existing = notes.firstOrNull { it.id == snapshot.noteId }
        if (existing != null) {
            if (snapshot.transcript.isNotBlank() && !existing.text.startsWith(snapshot.transcript)) {
                storageError = getString(R.string.dict_recovery_collision)
                return
            }
        } else if (snapshot.transcript.isNotBlank()) {
            val text = snapshot.transcript
            val candidate = listOf(Note(snapshot.noteId, "", text, System.currentTimeMillis())) + notes
            if (runCatching { repository.save(candidate) }.onFailure {
                    storageError = getString(R.string.dict_restore_failed, it.message.orEmpty())
                }.isFailure) return
            notes = candidate.sortedForDisplay()
        }
        if (runCatching { dictationJournal.acknowledgeSaved(snapshot.noteId) }.getOrDefault(false)) {
            recoverySnapshot = null
            selectedId = snapshot.noteId.takeIf { id -> notes.any { it.id == id } }
            selectedId?.let(::loadEntityCache)
        } else storageError = getString(R.string.dict_journal_cleanup_failed)
    }

    private fun announceDictationIssue(message: String) {
        if (isRecording || isFinishingRecording) dictationError = message
        postMessage(message)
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
        if (pieces.isEmpty()) return getString(R.string.fix_empty)
        if (remember) {
            val existing = dictionaryRules.firstOrNull { it.source.equals(source, ignoreCase = true) }
            // The misrecognition may already have a rule, switched off or with another fix: reuse it.
            val stored = when {
                existing == null -> dictionaryStore.add(source, replacement)
                existing.replacement.equals(replacement, ignoreCase = true) ->
                    if (existing.enabled || dictionaryStore.setEnabled(existing.id, true)) existing.copy(enabled = true) else null
                else -> if (dictionaryStore.update(existing.id, source, replacement)) existing.copy(replacement = replacement) else null
            }
            if (stored == null) return getString(R.string.fix_rule_save_failed)
        }
        sessionCorrections.removeAll { it.source.equals(source, ignoreCase = true) }
        val rule = DictionaryRule(sessionCorrectionId--, source, replacement)
        val before = dictationPieces
        val updated = before.mapIndexed { index, piece ->
            if (replaceAll || index == before.lastIndex) piece.copy(text = RecognitionCorrector.apply(piece.text, listOf(rule))) else piece
        }
        if (updated == before) {
            if (remember) refreshDictionary()
            return getString(R.string.fix_no_matches)
        }
        sessionCorrections += rule
        dictationPieces = updated
        refreshDictionary()
        postMessage(getString(R.string.fix_applied_snackbar), actionLabel = getString(R.string.common_undo)) {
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
        outState.putBoolean("capture_playback", capturePlayback)
        outState.putBoolean("capture_diarization", captureDiarization)
        outState.putString("capture_stage", captureStage)
        outState.putBoolean("capture_setup_open", dictationSetupOpen)
        outState.putBoolean("capture_had_target", recordingTarget != null && (dictationSetupOpen || captureStage != null))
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
        liveDiarization?.stop()
        liveDiarization = null
        speakerPlayer?.release()
        speakerPlayer = null
        speakerWorker.shutdown()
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

    override fun saveTranslation(text: String): Boolean {
        saveSharedTextNote(text, getString(R.string.mt_title))
        if (selectedId == null) return false
        postMessage(getString(R.string.note_saved_snackbar))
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
            ?: text.lineSequence().first().trim().take(80).ifBlank { getString(R.string.share_text_fallback_title) }
        val note = Note(id, title, text, now)
        val candidate = (listOf(note) + notes).sortedForDisplay()
        runCatching {
            if (editorOpen) repository.save(candidate) else repository.saveAndClearDraft(candidate)
        }.onSuccess {
            notes = candidate
            if (editorOpen) {
                postMessage(getString(R.string.save_text_separate))
            } else {
                draftId = null
                selectedId = id
                loadEntityCache(id)
                updateDraftShortcut()
            }
        }.onFailure { error -> postMessage(getString(R.string.save_text_failed, error.message.orEmpty())) }
    }

    private fun routeShortcut(intent: android.content.Intent?) {
        val destination = ShortcutNavigation.destination(intent) ?: return
        // Do not discard an editor's pending debounce or interrupt an active recording.
        if (isRecording || isFinishingRecording || (selectedId != null && destination != ShortcutNavigation.Destination.CONTINUE_DRAFT)) {
            postMessage(getString(R.string.note_editor_busy))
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
        if (!supported) postMessage(getString(R.string.shortcut_pin_unavailable))
    }

    override fun dismissModelOnboarding() {
        if (!modelInstalled) return
        showModelOnboarding = false
        appPreferences.edit().putBoolean("model_onboarding_seen", true).apply()
    }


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
                        postMessage(getString(R.string.search_semantic_snackbar))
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
                    postMessage(getString(R.string.search_semantic_failed, error.message))
                }
            }
        }, 350L)
    }

    override fun restoreAiOriginal() {
        val before = aiUndoBefore ?: return
        val after = aiUndoAfter ?: return
        val current = notes.firstOrNull { it.id == after.id } ?: return
        if (current.title != after.title || current.text != after.text) {
            postMessage(getString(R.string.ai_restored_cancelled))
            return
        }
        if (saveEditedNoteAt(before.id, before.title, before.text, System.currentTimeMillis(), preserveAiUndoSnapshot = true)) {
            aiUndoBefore = null
            aiUndoAfter = null
            runCatching { aiUndoSnapshotStore.clear() }.onFailure {
                postMessage(getString(R.string.ai_restored_snapshot_left))
            }
        } else postMessage(getString(R.string.ai_restore_failed))
    }

    private fun restoreStoredAiUndo() {
        val snapshot = runCatching { aiUndoSnapshotStore.read() }.getOrElse { error ->
            postMessage(getString(R.string.ai_undo_read_failed_ctx, error.message.orEmpty()))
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
                postMessage(getString(R.string.ai_undo_stale_cleanup, error.message.orEmpty()))
            }
        }
    }

    /** Every local model in display order. Speaker weights form one optional package. */
    private fun coreModelCards() = listOf(
        ModelCardUi(
            title = getString(R.string.delete_title_speech),
            installed = modelInstalled,
            progress = modelDownloadProgress,
            error = modelDownloadError,
            // The speech kit is more than one model: ASR decoder, VAD and the tinylid classifier.
            category = "TinyASR · VAD · tinylid · ru, en, uk",
            icon = R.drawable.ic_shortcut_dictation,
            installedSizeBytes = speechModelBytes,
            onDownload = { downloadModel() },
            onDelete = ::deleteModel,
            expectedSizeBytes = modelDownloadManager.expectedSizeBytes(),
            effectWhenRemoved = getString(R.string.delete_warning_speech),
        ),
    ) + listOfNotNull(
        if (BuildConfig.TINYASR_ENABLED) ModelCardUi(
            title = getString(R.string.mt_optional),
            category = TranslationModel.WREN.label,
            icon = R.drawable.ic_translate_24,
            installed = wren.installed,
            installedSizeBytes = wren.installedBytes.takeIf { wren.installed },
            expectedSizeBytes = wren.downloadBytes,
            progress = wren.progress,
            error = if (wren.failed) getString(R.string.mt_download_failed) else null,
            optional = true,
            onDownload = wren::download,
            showInSetup = true,
            onDelete = wren::delete,
            effectWhenRemoved = getString(R.string.mt_remove),
        ) else null,
        ModelCardUi(
            title = getString(R.string.diarization_title),
            installed = diarizationInstalled,
            progress = diarizationDownloadProgress,
            error = diarizationDownloadError,
            // Name the actual weights: pyannote powerset segmentation plus the ReDimNet speaker encoder.
            category = "pyannote segmentation-3.0 · ReDimNet2 B3",
            icon = R.drawable.ic_group_24,
            // Skip the file check while the download holds the install lock: reading it here
            // blocked the main thread for as long as the download itself.
            installedSizeBytes = if (diarizationDownloadProgress == null) diarizationModels.installedSizeBytes() else null,
            onDownload = ::downloadDiarizationModel,
            onDelete = ::deleteDiarizationModel,
            expectedSizeBytes = diarizationModels.expectedSizeBytes,
            optional = true,
            effectWhenRemoved = getString(R.string.diarization_delete_warning),
        ),
        *translators.map { model ->
            ModelCardUi(
                title = getString(if (model == Model.TRANSLATION) R.string.mt_full else R.string.mt_lite),
                installed = model in installedTranslators,
                progress = aiProgress[model],
                error = aiErrors[model],
                category = model.translationLabel(),
                icon = R.drawable.ic_translate_24,
                installedSizeBytes = if (model in installedTranslators) aiModelDownloadManager.installedSizeBytes(model) else null,
                onDownload = { downloadAiModel(model) },
                onDelete = { deleteAiModel(model) },
                expectedSizeBytes = aiModelDownloadManager.downloadBytes(model),
                checking = model in recoveringModels,
                optional = true,
                effectWhenRemoved = getString(R.string.mt_remove),
            )
        }.toTypedArray(),
        ModelCardUi(
            title = getString(R.string.delete_title_ai),
            installed = qwenInstalled,
            progress = aiProgress[Model.QWEN_CORRECTION],
            error = aiErrors[Model.QWEN_CORRECTION],
            category = "Qwen 3.5 0.8B",
            icon = R.drawable.ic_sparkles_24,
            installedSizeBytes = qwenModelBytes,
            onDownload = { downloadAiModel(Model.QWEN_CORRECTION) },
            onDelete = { deleteAiModel(Model.QWEN_CORRECTION) },
            expectedSizeBytes = aiModelDownloadManager.downloadBytes(Model.QWEN_CORRECTION),
            checking = Model.QWEN_CORRECTION in recoveringModels,
            queued = modelChainRunning && !qwenInstalled && Model.QWEN_CORRECTION !in aiProgress && Model.QWEN_CORRECTION !in recoveringModels,
            effectWhenRemoved = getString(R.string.delete_warning_ai),
        ),
        ModelCardUi(
            title = getString(R.string.delete_title_search),
            installed = embeddingInstalled,
            progress = aiProgress[Model.EMBEDDING_SEARCH],
            error = aiErrors[Model.EMBEDDING_SEARCH],
            category = "EmbeddingGemma 2 270M",
            icon = R.drawable.ic_search_24,
            installedSizeBytes = embeddingModelBytes,
            onDownload = { downloadAiModel(Model.EMBEDDING_SEARCH) },
            onDelete = { deleteAiModel(Model.EMBEDDING_SEARCH) },
            expectedSizeBytes = aiModelDownloadManager.downloadBytes(Model.EMBEDDING_SEARCH),
            checking = Model.EMBEDDING_SEARCH in recoveringModels,
            queued = modelChainRunning && !embeddingInstalled && Model.EMBEDDING_SEARCH !in aiProgress && Model.EMBEDDING_SEARCH !in recoveringModels,
            effectWhenRemoved = getString(R.string.delete_warning_search),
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
                    if (!recovered) aiErrors = aiErrors + (model to getString(R.string.models_corrupted))
                    when (model) {
                        in translators -> if (recovered) installedTranslators += model
                        Model.QWEN_CORRECTION -> qwenInstalled = recovered
                        Model.EMBEDDING_SEARCH -> embeddingInstalled = recovered
                        else -> ocrInstalled = OcrModelKit.isInstalled(aiModelDownloadManager)
                    }
                    if (recovered) refreshInstalledModelSizes()
                }.onFailure { error ->
                    Log.w(MODEL_LOG_TAG, "Could not verify ${model.fileName}", error)
                    aiErrors = aiErrors + (model to getString(R.string.models_check_failed))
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

    override fun setAppLanguage(language: AppLanguage) {
        if (language == currentAppLanguage) return
        // Android 13+ recreates the activity through the system LocaleManager; older versions
        // store the preference and need an explicit recreate to re-wrap the base context.
        val needsRecreate = AppLocales.apply(this, language)
        currentAppLanguage = language
        if (needsRecreate) recreate()
    }

    override fun downloadDiarizationModel() {
        if (diarizationDownloadProgress != null) return
        diarizationDownloadError = null
        diarizationDownloadProgress = 0
        diarizationDownload = diarizationModels.download(
            onProgress = { diarizationDownloadProgress = it },
            onResult = { result ->
                diarizationDownload = null
                diarizationDownloadProgress = null
                result.onSuccess {
                    diarizationInstalled = true
                    refreshInstalledModelSizes()
                }.onFailure { error ->
                    if (error !is CancellationException) diarizationDownloadError = downloadErrorMessage(error)
                }
            },
        )
    }

    override fun cancelDiarizationDownload() {
        diarizationDownload?.cancel()
    }

    private fun deleteDiarizationModel() {
        if (diarizationDownloadProgress != null) cancelDiarizationDownload()
        if (diarizationModels.delete()) {
            diarizationInstalled = false
            // A recording in progress loses its separation engine together with its weights.
            sessionDiarizationEnabled = false
            liveDiarization?.stop()
            liveDiarization = null
            refreshInstalledModelSizes()
        } else diarizationDownloadError = getString(R.string.models_delete_package_failed)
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
                    in translators -> installedTranslators = translators.filter(aiModelDownloadManager::isInstalled).toSet()
                    Model.QWEN_CORRECTION, Model.EMBEDDING_SEARCH -> {
                        qwenInstalled = aiModelDownloadManager.isInstalled(Model.QWEN_CORRECTION)
                        embeddingInstalled = aiModelDownloadManager.isInstalled(Model.EMBEDDING_SEARCH)
                    }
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
        is java.io.IOException -> getString(R.string.models_download_failed)
        else -> error.message?.takeIf(String::isNotBlank) ?: getString(R.string.models_install_failed)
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
        if (deleted && model !in translators) resetAiRuntime()
        when (model) {
            in translators -> if (deleted) installedTranslators -= model
            Model.QWEN_CORRECTION -> qwenInstalled = !deleted
            Model.EMBEDDING_SEARCH -> embeddingInstalled = !deleted
            else -> error("Use the OCR kit to delete OCR files")
        }
        if (deleted) refreshInstalledModelSizes()
        if (!deleted) aiErrors = aiErrors + (model to getString(R.string.models_delete_failed))
    }

    private fun deleteModel() {
        if (modelDownloadProgress != null) return
        tinyAsrEngine?.release()
        tinyAsrEngine = null
        modelInstalled = !modelDownloadManager.delete()
        if (!modelInstalled) refreshInstalledModelSizes()
        modelDownloadError = if (modelInstalled) getString(R.string.models_delete_failed) else null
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
            announceDictationIssue(getString(R.string.dict_target_note_changed))
            return
        }
        if (isRecording || isFinishingRecording || pendingDictationInsertion != null) {
            announceDictationIssue(getString(R.string.dict_already_running))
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
            announceDictationIssue(getString(R.string.insertion_mismatch))
            return false
        }
        val currentTarget = notes.firstOrNull { it.id == target.noteId }
        val temporaryNote = notes.firstOrNull { it.id == pending.temporaryNoteId }
        if (!NoteDictationInsertion.targetMatches(currentTarget, target) || temporaryNote?.text != pending.transcript) {
            announceDictationIssue(getString(R.string.insertion_note_changed))
            return false
        }
        if (draftId != null && draftId != target.noteId) {
            announceDictationIssue(getString(R.string.insertion_finish_failed))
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
            announceDictationIssue(getString(R.string.insertion_failed, error.message.orEmpty()))
            false
        }
    }

    private fun clearInsertionIfTargetMissing() {
        val pending = pendingDictationInsertion ?: return
        if (notes.any { it.id == pending.target.noteId }) return
        pendingDictationInsertion = null
        if (notes.any { it.id == pending.temporaryNoteId }) {
            announceDictationIssue(getString(R.string.insertion_target_missing))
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
                storageError = getString(R.string.journal_read_failed, it.message.orEmpty())
            }
    }

    private fun discardRecoveredDictation(snapshot: DictationRecoverySnapshot) {
        if (runCatching { dictationJournal.discard(snapshot.noteId) }.getOrDefault(false)) recoverySnapshot = null
        else storageError = getString(R.string.dict_journal_delete_failed)
    }

    private fun invalidateAiUndoSnapshot() {
        aiUndoBefore = null
        aiUndoAfter = null
        runCatching { aiUndoSnapshotStore.clear() }.onFailure {
            postMessage(getString(R.string.ai_undo_clear_failed_note))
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
            postMessage(error.message ?: getString(R.string.dict_draft_save_failed))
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
            runCatching {
                speakerTranscriptStore.load(id)?.rebaseText(text)?.let { updatedTranscript ->
                    speakerTranscriptStore.save(id, updatedTranscript)
                    if (selectedId == id) speakerTranscript = updatedTranscript
                }
            }.onFailure { Log.w("SpeakerDiarization", "Could not update speaker text offsets", it) }
            if (draftId == id) draftId = null
            if (!preserveAiUndoSnapshot && aiUndoAfter?.id == id &&
                (aiUndoAfter?.title != updated.title || aiUndoAfter?.text != updated.text)) {
                invalidateAiUndoSnapshot()
            }
            true
        }.getOrElse { error ->
            postMessage(error.message ?: getString(R.string.note_save_failed_generic))
            false
        }
    }
}

package com.example.speechnotes.ui

import androidx.compose.material3.SnackbarHostState
import android.net.Uri
import com.example.speechnotes.AppLanguage
import com.example.speechnotes.Note
import com.example.speechnotes.ai.NoteTextAction
import com.example.speechnotes.ai.TextProcessingProgress
import com.example.speechnotes.entities.EntityCacheEntry
import com.example.speechnotes.entities.EntitySystemAction
import com.example.speechnotes.speech.PendingNoteDictationInsertion
import com.example.speechnotes.speech.WaveformMeter
import com.example.speechnotes.speech.dictionary.DictionaryRule
import com.example.speechnotes.speech.languages.LanguageSelection
import com.example.speechnotes.speech.languages.SpeechLanguageStatus
import com.example.speechnotes.speech.native.TranslationModel
import com.example.speechnotes.speech.native.DictationRecoverySnapshot
import com.example.speechnotes.speech.diarization.SpeakerTranscript
import com.example.speechnotes.speech.diarization.SpeakerTurn
import com.example.speechnotes.speech.diarization.TimedUtterance

/** One finalized piece of a transcript; [newParagraph] follows a pause of about two seconds. */
data class TranscriptPiece(val text: String, val newParagraph: Boolean = false)

/** Finalized text as it is saved: pieces of one paragraph are joined by spaces, paragraphs by a blank line. */
internal fun List<TranscriptPiece>.transcriptText(): String =
    map { (if (it.newParagraph) "\n\n" else " ") + it.text }.joinToString("").trim()

/** Live dictation shown on the recording screen. [pieces] are finalized and dictionary-corrected. */
data class DictationUiState(
    val pieces: List<TranscriptPiece>,
    val partialText: String,
    val isFinishing: Boolean,
    val isCancelling: Boolean,
    val startedAtElapsedMillis: Long,
    val voiceActivity: Boolean,
    val isPaused: Boolean,
    val languages: LanguageSelection,
    val supportedLanguages: List<String>,
    val liveSpeakerTranscript: SpeakerTranscript? = null,
    /** Speaker separation of THIS recording. */
    val diarizationActive: Boolean = false,
    /** The separation model is installed, so the session toggle is offered at all. */
    val diarizationAvailable: Boolean = false,
    /** The live separation engine failed; the transcript itself keeps working. */
    val diarizationError: String? = null,
    /** What the recognizer actually established about the spoken language, stabilized. */
    val languageStatus: SpeechLanguageStatus = SpeechLanguageStatus.WaitingForSpeech,
) {
    /** Finalized text only: what gets saved as the note. */
    val committedText: String get() = pieces.transcriptText()

    val liveText: String get() = listOf(committedText, partialText).filter(String::isNotBlank).joinToString(" ")
}

/**
 * One AI operation under review. [selection] is the text range sent to the model, or null for the
 * whole note (a title is always made for the whole note). [resultText] is null until the model finishes.
 */
data class AiReviewUiState(
    val noteId: Long,
    val action: NoteTextAction,
    val selection: IntRange?,
    val originalText: String,
    val resultText: String?,
    val progress: TextProcessingProgress?,
    val isRunning: Boolean,
    val isCancelling: Boolean,
    val error: String?,
    /** Proofread fragments the model failed on; they stay unchanged in the result. */
    val unchangedChunks: Int,
    /** Note title, to suppress a repeated first Markdown heading at the display level. */
    val noteTitle: String = "",
) {
    /** A selection's review is a compact bottom sheet; a whole note gets the full screen. */
    val isSelection: Boolean get() = selection != null
}

/** The "Исправить распознавание" sheet over the recording screen; the source is the last finalized piece. */
data class RecognitionFixUiState(val id: Long, val initialSource: String)

/** Transient message for the root snackbar; [id] makes repeated equal messages distinct. */
data class UiMessage(
    val id: Long,
    val text: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

/** Image currently being reviewed before local OCR. */
data class ImageImportUiState(
    val uri: Uri,
    val rotation: Int = 0,
    val crop: ImageCrop = ImageCrop.Original,
    val cropSelection: ImageCropSelection? = null,
    val recognizing: Boolean = false,
    val recognizedText: String? = null,
    val originalRecognizedText: String? = null,
    val improvedText: String? = null,
    val improving: Boolean = false,
    val improvementProgress: TextProcessingProgress? = null,
    val improvementError: String? = null,
    val error: String? = null,
)

/** Optional incoming share target for local audio/video transcription. */
data class AudioImportUiState(val uri: Uri? = null)

data class ImageCropSelection(val left: Float, val top: Float, val right: Float, val bottom: Float)
enum class ImageCrop { Original, Custom }

/** Everything the screens read. Values are plain so unchanged screens skip recomposition. */
data class AppUiState(
    val notes: List<Note> = emptyList(),
    val selectedNoteId: Long? = null,
    val temporaryDraftId: Long? = null,
    val dictation: DictationUiState? = null,
    val speakerTranscript: SpeakerTranscript? = null,
    val speakerProcessingNoteId: Long? = null,
    val liveSpeakerTurns: List<SpeakerTurn> = emptyList(),
    val dictationError: String? = null,
    val dictationSetupOpen: Boolean = false,
    val playbackCaptureAvailable: Boolean = false,
    val languagePickerOpen: Boolean = false,
    val settingsPage: SettingsPage? = null,
    val aiReview: AiReviewUiState? = null,
    val recognitionFix: RecognitionFixUiState? = null,
    val message: UiMessage? = null,
    val dictionaryRules: List<DictionaryRule> = emptyList(),
    val languages: LanguageSelection = LanguageSelection.DEFAULT,
    val supportedLanguages: List<String> = emptyList(),
    val modelCards: List<ModelCardUi> = emptyList(),
    val speechModelInstalled: Boolean = false,
    val translators: List<TranslationModel> = emptyList(),
    val aiModelInstalled: Boolean = false,
    val diarizationInstalled: Boolean = false,
    val diarizationDownloadProgress: Int? = null,
    val diarizationError: String? = null,
    val diarizationExpectedSize: String = "18.7 MiB",
    /** The text-recognition kit is downloadable separately from the AI models. */
    val ocrModelInstalled: Boolean = false,
    val showModelOnboarding: Boolean = false,
    val themeMode: SpeechNotesThemeMode = SpeechNotesThemeMode.System,
    val palette: SpeechNotesPalette = SpeechNotesPalette.Metal,
    val dynamicColorEnabled: Boolean = false,
    val creationBehavior: CreationBehavior = CreationBehavior.CHOOSE,
    val appLanguage: AppLanguage = AppLanguage.System,
    val searchResults: List<Note>? = null,
    val searchPreviews: Map<Long, String> = emptyMap(),
    val searchFocusRequest: Int = 0,
    val dictationInsertion: PendingNoteDictationInsertion? = null,
    val canRestoreAiOriginal: Boolean = false,
    val recoverySnapshot: DictationRecoverySnapshot? = null,
    val storageError: String? = null,
    val waveform: WaveformMeter = WaveformMeter(),
    val imageImport: ImageImportUiState? = null,
    val imageSourcePickerOpen: Boolean = false,
    val audioImport: AudioImportUiState? = null,
    /** Persisted entity recognition for the open note; relative dates stay frozen at save time. */
    val entityCache: EntityCacheEntry? = null,
)

/** Everything the screens can ask the host to do; implemented by the activity. */
interface AppActions {
    // Home
    fun selectNote(id: Long)
    fun createNote()
    fun saveTranslation(text: String): Boolean
    fun startDictation()
    fun importImage()
    fun chooseImageFromGallery()
    fun captureImage()
    fun rotateImportedImage()
    fun applyImportedImageCrop(selection: ImageCropSelection, rotation: Int)
    fun recognizeImportedImage()
    fun updateRecognizedImageText(text: String)
    fun improveImportedImageText()
    fun cancelImportedImageImprovement()
    fun updateImprovedImageText(text: String)
    fun acceptImprovedImageText()
    fun restoreOriginalImageText()
    fun saveRecognizedImageNote()
    fun dismissImageImport()
    fun importAudio()
    fun dismissAudioImport()
    fun saveAudioTranscript(text: String, uri: Uri, utterances: List<TimedUtterance>)
    fun pinNotes(ids: List<Long>, pinned: Boolean)
    fun shareNotes(ids: List<Long>, asMarkdownFile: Boolean)
    fun copyNotes(ids: List<Long>)
    fun exportNotes(ids: List<Long>)
    fun deleteNotes(ids: List<Long>)
    fun openModels()
    fun openSettings(page: SettingsPage?)
    /** [semantic] runs the EmbeddingGemma re-ranking after the instant exact matches. */
    fun searchNotes(query: String, semantic: Boolean)
    fun consumeSearchFocus()

    // Settings
    fun setThemeMode(mode: SpeechNotesThemeMode)
    fun setPalette(palette: SpeechNotesPalette)
    fun setDynamicColor(enabled: Boolean)
    fun setCreationBehavior(behavior: CreationBehavior)
    /** Switches the UI language of the app itself (system / Russian / English / Ukrainian). */
    fun setAppLanguage(language: AppLanguage)
    fun pinDictationShortcut()
    fun pinNoteShortcut()
    fun setLanguages(selection: LanguageSelection)
    fun downloadDiarizationModel()
    fun cancelDiarizationDownload()
    fun dictionaryAdd(source: String, replacement: String): String?
    fun dictionaryUpdate(id: Long, source: String, replacement: String): String?
    fun dictionaryRemove(id: Long)
    fun dictionarySetEnabled(id: Long, enabled: Boolean)
    fun dictionaryImport()
    fun dictionaryExport()
    fun dismissModelOnboarding()
    fun skipModelOnboarding()
    fun downloadAllModels()
    fun dismissStorageError()

    // Editor
    fun backFromEditor(): Boolean
    fun saveNote(id: Long, title: String, text: String): Boolean
    fun setNotePinned(id: Long, pinned: Boolean)
    fun shareNote(id: Long)
    fun exportNote(id: Long)
    fun deleteNote(id: Long)
    fun improveText(id: Long, action: NoteTextAction, selectionStart: Int, selectionEnd: Int)
    fun startRecordingInNote(target: com.example.speechnotes.speech.NoteDictationTargetSnapshot)
    fun renameSpeaker(noteId: Long, speakerId: Int, name: String)
    fun assignSpeaker(noteId: Long, blockIndex: Int, speakerId: Int)
    fun newSpeaker(noteId: Long, blockIndex: Int)
    fun mergeSpeakers(noteId: Long, sourceId: Int, targetId: Int)
    fun splitSpeakerBlock(noteId: Long, blockIndex: Int, offset: Int)
    fun seekSpeakerAudio(noteId: Long, timeMs: Long)
    fun completeDictationInsertion(token: Long, noteId: Long, title: String, body: String): Boolean
    fun consumeDictationInsertion(token: Long)
    fun restoreAiOriginal()

    // Dictation
    fun confirmDictationSetup(playback: Boolean, diarization: Boolean)
    fun dismissDictationSetup()
    fun openDictationModels()
    fun stopRecording()
    fun cancelRecording()
    fun pauseRecording()
    fun resumeRecording()
    /** Turns speaker separation on or off for the recording in progress, without stopping it. */
    fun setSessionDiarization(enabled: Boolean)
    /** One transient confirmation through the app-wide snackbar pipeline. */
    fun showMessage(text: String)
    fun openLanguagePicker()
    fun closeLanguagePicker()
    fun requestRecognitionFix()
    fun applyRecognitionFix(source: String, replacement: String, remember: Boolean, replaceAll: Boolean): String?
    fun dismissRecognitionFix()
    fun restoreRecovery(snapshot: DictationRecoverySnapshot)
    fun discardRecovery(snapshot: DictationRecoverySnapshot)

    // AI review
    fun applyAiReview()
    fun dismissAiReview()
    fun regenerateAiReview()
    fun resumeAiReview()
    fun cancelAiProcessing()

    /** Entity contextual actions: calendar pre-fill, reminders, links, dialer, mail, maps. */
    fun handleEntityAction(action: EntitySystemAction)

    /** The editor reports freshly detected entities so they persist beside the note text. */
    fun persistEntities(noteId: Long, text: String, entities: List<com.example.speechnotes.entities.DetectedEntity>)

    fun consumeMessage()
}

package com.example.speechnotes.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.speechnotes.R
import com.example.speechnotes.entities.EntitySystemAction
import com.example.speechnotes.speech.dictionary.DictionaryRule
import com.example.speechnotes.speech.languages.SpeechLanguageStatus
import com.example.speechnotes.speech.native.AudioFileTranscriber
import com.example.speechnotes.speech.diarization.SpeakerBlock
import com.example.speechnotes.speech.diarization.SpeakerTranscript
import com.example.speechnotes.speech.diarization.TimedUtterance
import androidx.compose.foundation.background

/** Reusable full-screen audio import flow, visually aligned with image import. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioFileImportScreen(
    languages: List<String>,
    startLanguage: String?,
    correctionRules: List<DictionaryRule> = emptyList(),
    incomingUri: Uri? = null,
    onTranscript: (String, Uri, List<TimedUtterance>) -> Unit,
    onClose: () -> Unit,
    onEntityAction: (EntitySystemAction) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val transcriber = remember(context) { AudioFileTranscriber(context) }
    var fileName by remember { mutableStateOf<String?>(null) }
    var fileMeta by remember { mutableStateOf<String?>(null) } // duration and size of the source file
    var status by remember { mutableStateOf(context.getString(R.string.audio_import_preparing)) }
    var languageStatus by remember { mutableStateOf<SpeechLanguageStatus?>(null) }
    var transcript by remember { mutableStateOf("") }
    var sourceUri by remember { mutableStateOf<Uri?>(null) }
    var timedUtterances by remember { mutableStateOf<List<TimedUtterance>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var decodeProgress by remember { mutableStateOf<Pair<Long, Long?>>(0L to null) }
    DisposableEffect(transcriber) { onDispose { transcriber.release() } }
    BackHandler(enabled = true, onBack = onClose)
    fun importUri(uri: Uri) {
        sourceUri = uri
        runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        fileName = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    fileMeta = if (cursor.isNull(sizeIdx)) null else formatFileSize(cursor.getLong(sizeIdx))
                    if (!cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                } else null
            }
        }.getOrNull()?.takeIf(String::isNotBlank) ?: context.getString(R.string.audio_import_source_title)
        fileMeta = runCatching {
            val retriever = android.media.MediaMetadataRetriever()
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            retriever.release()
            listOfNotNull(durationMs?.let(::formatFileDuration), fileMeta).joinToString(" · ")
        }.getOrNull() ?: fileMeta
        transcript = ""
        timedUtterances = emptyList()
        error = null
        busy = true
        decodeProgress = 0L to null
        // The transcriber confirms it immediately; null hides the line until a run starts.
        languageStatus = SpeechLanguageStatus.Detecting
        transcriber.transcribe(
            uri = uri,
            languages = languages,
            startLanguage = startLanguage,
            correctionRules = correctionRules,
            listener = object : AudioFileTranscriber.Listener {
            override fun onProgress(message: String) { status = message }
            override fun onDecodeProgress(currentMs: Long, totalMs: Long?) { decodeProgress = currentMs to totalMs }
            override fun onPartial(text: String) { if (text.isNotBlank()) transcript = text }
            override fun onLanguageStatus(status: SpeechLanguageStatus) { languageStatus = status }
            override fun onCancelled(text: String) {
                busy = false
                if (text.isNotBlank()) transcript = text
                status = context.getString(R.string.audio_import_status_cancelled)
            }
            override fun onSuccess(text: String) { busy = false; transcript = text; status = context.getString(R.string.common_done) }
            override fun onSuccess(text: String, utterances: List<TimedUtterance>) {
                busy = false
                transcript = text
                timedUtterances = utterances
                status = context.getString(R.string.common_done)
            }
            override fun onError(message: String) { busy = false; error = message; status = context.getString(R.string.audio_import_status_failed) }
            },
        )
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importUri(uri)
    }
    LaunchedEffect(incomingUri) { if (incomingUri != null) importUri(incomingUri) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.creation_menu_audio)) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(painterResource(R.drawable.ic_arrow_back_24), contentDescription = stringResource(R.string.common_back))
                    }
                },
            )
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Button(
                    onClick = { sourceUri?.let { onTranscript(transcript, it, timedUtterances) } },
                    enabled = !busy && transcript.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Text(stringResource(R.string.audio_import_create))
                }
            }
        },
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Compact tonal source card: file identity, live language whitelist, status and the
            // only file action.
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(16.dp))
                    .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(painterResource(R.drawable.ic_audio_file_24), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text(fileName ?: stringResource(R.string.audio_import_chip), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    Text(
                        fileMeta?.takeIf(String::isNotBlank)?.let { meta ->
                            stringResource(R.string.audio_import_languages_prefix) + languages.joinToString(" + ") { it.substringBefore('-').uppercase() } + " · " + meta
                        } ?: stringResource(R.string.audio_import_languages_prefix) + languages.joinToString(" + ") { it.substringBefore('-').uppercase() },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        when {
                            busy -> status + if (decodeProgress.first > 0) " · ${decodeProgress.first.formatElapsed()}" else ""
                            error != null -> stringResource(R.string.audio_import_recognize_failed)
                            transcript.isNotBlank() -> status
                            else -> stringResource(R.string.audio_import_recognizing)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // What the recognizer measured, next to the "Языки:" whitelist line above.
                    if (error == null) languageStatus?.let { detected ->
                        LanguageStatusLine(status = detected, modifier = Modifier.padding(top = 2.dp), centered = false)
                    }
                }
                // Default IconButton: 40 dp glyph, 48 dp touch target inside the source card.
                IconButton(onClick = { picker.launch(arrayOf("audio/*", "video/*")) }, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_refresh_24), contentDescription = stringResource(R.string.audio_import_choose_other))
                }
            }
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text(
                        decodeProgress.first.formatElapsed() + decodeProgress.second?.let { " / " + it.formatElapsed() }.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { transcriber.cancel(); status = context.getString(R.string.common_canceling) }) { Text(stringResource(R.string.common_cancel_verb)) }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            if (transcript.isNotBlank()) {
                // Contextual actions over the stabilized transcript, above the editable result.
                val entities = rememberDetectedEntities(transcript)
                EntityContextBar(
                    text = transcript,
                    entities = entities,
                    noteId = null,
                    onSystemAction = onEntityAction,
                )
                ImportTextCard(
                    value = transcript,
                    onValueChange = { updated ->
                        if (timedUtterances.isNotEmpty()) {
                            val rebased = SpeakerTranscript(
                                transcript,
                                timedUtterances.map { item ->
                                    SpeakerBlock(item.startOffset, item.endOffset, item.startMs, item.endMs, null)
                                },
                            ).rebaseText(updated)
                            timedUtterances = rebased.blocks.map { item ->
                                TimedUtterance(item.startOffset, item.endOffset, item.startMs, item.endMs)
                            }
                        }
                        transcript = updated
                    },
                    entitySpans = rememberEntitySpans(entities),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

private fun Long.formatElapsed(): String {
    val seconds = (this / 1_000L).coerceAtLeast(0L)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

/** Human-readable file size: kB below a megabyte, MB above it. */
private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
    else -> "%d kB".format(bytes / 1_000L)
}

/** mm:ss duration of the source audio file. */
private fun formatFileDuration(millis: Long): String = millis.formatElapsed()

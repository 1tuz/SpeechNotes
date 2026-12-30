package com.example.speechnotes.ui

import android.Manifest
import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.speechnotes.R
import com.example.speechnotes.speech.languages.RecognitionLanguages.nativeName
import com.example.speechnotes.speech.native.TinyAsrEngine
import com.example.speechnotes.speech.native.Translator
import androidx.compose.foundation.horizontalScroll
import kotlinx.coroutines.CancellationException

internal data class Turn(val from: String, val to: String, val source: String, val result: String? = null) {
    fun asNote() = "${nativeName(from)}\n$source\n\n${nativeName(to)}\n${result.orEmpty()}"
}

private class Conversation : TinyAsrEngine.Listener {
    val turns = mutableStateListOf<Turn>()
    var partial by mutableStateOf("")
    var recording by mutableStateOf(false)
    var stopping by mutableStateOf(false)
    var error by mutableIntStateOf(0)
    var from by mutableStateOf("ru")
    private var to = "en"
    private var first = 0
    private var engine: TinyAsrEngine? = null

    fun start(context: Context, state: AppUiState, source: String, target: String) {
        if (recording || stopping) return
        from = source
        to = target
        first = turns.size
        recording = true
        error = 0
        engine = TinyAsrEngine(context, this, listOf(from), from,
            correctionRules = state.dictionaryRules, journalDictation = false).also { it.start() }
    }

    override fun onPartialResult(text: String) { partial = text }
    override fun onFinalResult(text: String) {
        partial = ""
        if (text.isNotBlank()) turns.add(Turn(from, to, text.trim()))
    }

    override fun onReplaceResult(text: String) {
        if (text.isBlank()) return
        while (turns.size > first) turns.removeAt(turns.lastIndex)
        onFinalResult(text)
    }

    override fun onError(errorCode: Int, message: String) {
        error = R.string.mt_error
        stop()
    }

    fun stop() {
        val session = engine ?: return
        if (stopping) return
        stopping = true
        session.stop {
            session.release()
            engine = null
            partial = ""
            recording = false
            stopping = false
        }
    }

    fun release() { engine?.release() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranslationScreen(state: AppUiState, actions: AppActions, onClose: () -> Unit) {
    val context = LocalContext.current
    val session = remember { Conversation() }
    val turns = session.turns
    var dialog by remember { mutableStateOf(false) }
    var flipped by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    var left by remember { mutableStateOf("ru") }
    var right by remember { mutableStateOf("en") }
    var reverse by remember { mutableStateOf(false) }
    var model by remember(state.translators) { mutableStateOf(state.translators.firstOrNull()) }
    val translator = remember(model) { model?.let { Translator(context, it) } }
    DisposableEffect(translator) { onDispose { translator?.close() } }
    val idle = !session.recording
    val pendingIndex = turns.indexOfFirst { it.result == null }
    val pending = turns.getOrNull(pendingIndex)
    var failed by remember(pending) { mutableStateOf(false) }
    val close = {
        session.stop()
        if (turns.isEmpty() && idle) onClose() else leave = true
    }
    BackHandler { close() }

    // One inference at a time. A replacement from ASR supersedes the pending source.
    LaunchedEffect(pendingIndex, pending, translator, failed) {
        if (pending == null || translator == null || failed) return@LaunchedEffect
        try {
            val result = translator.translate(pending.source, pending.from, pending.to)
            if (turns.getOrNull(pendingIndex) == pending) turns[pendingIndex] = pending.copy(result = result)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } catch (_: LinkageError) {
            failed = true
        }
    }

    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var ready by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                session.stop()
                tts?.stop()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            session.release()
            tts?.shutdown()
        }
    }

    fun speak(language: String, text: String) {
        fun play() {
            val player = tts
            val voice = player?.voices?.firstOrNull {
                it.locale.language == language && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
            }
            if (voice == null || player.setVoice(voice) != TextToSpeech.SUCCESS ||
                player.speak(text, TextToSpeech.QUEUE_FLUSH, null, "translation") != TextToSpeech.SUCCESS
            ) session.error = R.string.mt_voice
        }
        if (ready) play() else {
            tts?.shutdown()
            tts = TextToSpeech(context.applicationContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready && !session.recording) play() else session.error = R.string.mt_voice
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) session.start(context, state, if (reverse) right else left, if (reverse) left else right)
        else session.error = R.string.dict_error_no_mic
    }
    var needModels by remember { mutableStateOf(false) }
    fun microphone(other: Boolean) {
        if (!state.speechModelInstalled || model == null) {
            needModels = true
            return
        }
        if (!idle) session.stop() else {
            reverse = other
            tts?.stop()
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.mt_title)) },
            windowInsets = WindowInsets(0),
            navigationIcon = {
                IconButton(onClick = close) { Icon(painterResource(R.drawable.ic_arrow_back_24), stringResource(R.string.common_back)) }
            },
            actions = {
                if (turns.isNotEmpty()) {
                    IconButton(onClick = { history = true }) {
                        Icon(painterResource(R.drawable.ic_history_24), stringResource(R.string.mt_history))
                    }
                    TextButton(enabled = idle && pending == null, onClick = {
                        if (actions.saveTranslation(turns.joinToString("\n\n") { it.asNote() })) onClose()
                    }) { Text(stringResource(R.string.common_save)) }
                }
            },
        )
        Column(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(R.string.mt_listen, R.string.mt_dialog).forEachIndexed { index, label ->
                    SegmentedButton(
                        selected = dialog == (index == 1), enabled = idle,
                        onClick = { dialog = index == 1 },
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                    ) { Text(stringResource(label)) }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                LanguageMenu(left, idle) { if (it == right) right = left; left = it }
                IconButton(enabled = idle, onClick = { val old = left; left = right; right = old }) {
                    Icon(painterResource(R.drawable.ic_swap_horiz_24), stringResource(R.string.mt_swap))
                }
                LanguageMenu(right, idle) { if (it == left) left = right; right = it }
                if (dialog) IconButton(onClick = { flipped = !flipped }) {
                    Icon(painterResource(R.drawable.ic_screen_rotation_24), stringResource(R.string.mt_rotate))
                }
            }
            if (state.translators.size > 1) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.translators.forEach { option ->
                        FilterChip(selected = model == option, enabled = idle && (pending == null || failed),
                            onClick = { model = option; failed = false }, label = { Text(option.label) })
                    }
                }
            } else {
                model?.let { Text(it.label, style = MaterialTheme.typography.labelMedium) }
            }
            if (failed || session.error != 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (failed) R.string.mt_failed else session.error), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                    if (failed) TextButton(onClick = { failed = false }) { Text(stringResource(R.string.common_retry)) }
                }
            }
            val pair = turns.filter { (it.from == left && it.to == right) || (dialog && it.from == right && it.to == left) }
            val languages = if (dialog) listOf(right, left) else listOf(left, right)
            BoxWithConstraints(Modifier.weight(1f)) {
                val horizontal = maxHeight < 300.dp
                val panels: @Composable (Modifier) -> Unit = { size ->
                    languages.forEach { lang ->
                        val active = !idle && lang == session.from
                        val texts = pair.mapNotNull { if (it.from == lang) it.source else it.result }
                        val canTalk = dialog || lang == left
                        TranslationPanel(
                            modifier = size.rotate(if (dialog && flipped && lang == right) 180f else 0f),
                            language = lang, text = texts.joinToString("\n\n"),
                            partial = if (active) session.partial else "",
                            hint = when {
                                active -> R.string.mt_listening
                                pending?.to == lang -> R.string.mt_busy
                                canTalk -> R.string.mt_talk
                                else -> R.string.mt_waiting
                            },
                            active = active, enabled = !session.stopping && (idle || active),
                            onMic = if (canTalk) ({ microphone(lang == right) }) else null,
                            onSpeak = if (idle && texts.isNotEmpty()) ({ speak(lang, texts.last()) }) else null,
                        )
                    }
                }
                if (horizontal) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    panels(Modifier.weight(1f).fillMaxHeight())
                } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    panels(Modifier.weight(1f).fillMaxWidth())
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (needModels) AlertDialog(
        onDismissRequest = { needModels = false },
        title = { Text(stringResource(R.string.models_title)) },
        text = { Text(stringResource(if (model == null) R.string.mt_need else R.string.mt_need_asr)) },
        confirmButton = {
            TextButton(onClick = {
                needModels = false
                actions.openSettings(SettingsPage.Models)
            }) { Text(stringResource(R.string.image_import_open_models)) }
        },
        dismissButton = { TextButton(onClick = { needModels = false }) { Text(stringResource(R.string.common_cancel)) } },
    )
    if (leave) AlertDialog(
        onDismissRequest = { leave = false },
        title = { Text(stringResource(R.string.mt_leave)) },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.common_close)) } },
        dismissButton = { TextButton(onClick = { leave = false }) { Text(stringResource(R.string.common_cancel)) } },
    )
    if (history) AlertDialog(
        onDismissRequest = { history = false },
        title = { Text(stringResource(R.string.mt_history)) },
        text = { Text(turns.joinToString("\n\n") { it.asNote() }, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { history = false }) { Text(stringResource(R.string.common_close)) } },
    )
}

@Composable
private fun LanguageMenu(code: String, enabled: Boolean, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(enabled = enabled, onClick = { open = true }) { Text(nativeName(code)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf("ru", "en", "uk").forEach {
                DropdownMenuItem(text = { Text(nativeName(it)) }, onClick = { open = false; onSelect(it) })
            }
        }
    }
}

@Composable
private fun TranslationPanel(
    modifier: Modifier, language: String, text: String, partial: String, hint: Int,
    active: Boolean, enabled: Boolean, onMic: (() -> Unit)?, onSpeak: (() -> Unit)?,
) {
    val scroll = rememberScrollState()
    LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Surface(modifier, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(nativeName(language), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (onSpeak != null) IconButton(onClick = onSpeak) {
                    Icon(painterResource(R.drawable.ic_volume_up_24), stringResource(R.string.mt_speak))
                }
                if (onMic != null) FilledIconButton(onClick = onMic, enabled = enabled) {
                    Icon(painterResource(if (active) R.drawable.ic_pause_24 else R.drawable.ic_mic_24),
                        if (active) stringResource(R.string.dict_pause_cd) else stringResource(R.string.creation_menu_dictate) + " " + nativeName(language))
                }
            }
            Column(Modifier.weight(1f).verticalScroll(scroll)) {
                if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyLarge)
                if (partial.isNotBlank()) Text(partial, color = MaterialTheme.colorScheme.primary)
                else if (text.isEmpty() || active || hint == R.string.mt_busy) {
                    Text(stringResource(hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

package com.example.speechnotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.example.speechnotes.R

enum class CreationBehavior { CHOOSE, DICTATE, WRITE }

@Composable
internal fun CreationBehavior.label(): String = when (this) {
    CreationBehavior.CHOOSE -> stringResource(R.string.creation_behavior_title)
    CreationBehavior.DICTATE -> stringResource(R.string.creation_behavior_dictate)
    CreationBehavior.WRITE -> stringResource(R.string.creation_behavior_write)
}

/**
 * Creation menu overlays the list only while expanded, leaving the rest of the screen usable.
 * Items read bottom-up: Диктовать (the accent), Написать, then the two importers.
 */
@Composable
internal fun NoteCreationMenu(
    onWrite: () -> Unit,
    onRecord: () -> Unit,
    onTranslate: () -> Unit,
    modifier: Modifier = Modifier,
    behavior: CreationBehavior = CreationBehavior.CHOOSE,
    recordAvailable: Boolean = true,
    importAvailable: Boolean = false,
    onImportImage: () -> Unit = {},
    onImportAudio: () -> Unit = {},
    captureAvailable: Boolean = false,
    onCapture: () -> Unit = {},
) {
    val fabDescription = stringResource(R.string.creation_fab_cd)
    val fabStateOpen = stringResource(R.string.creation_menu_announce_open)
    val fabStateClosed = stringResource(R.string.creation_menu_announce_closed)
    val pickMethodLabel = stringResource(R.string.creation_menu_pick_method)
    var expanded by rememberSaveable { mutableStateOf(false) }
    var suppressClick by remember { mutableStateOf(false) }
    val primary = MaterialTheme.colorScheme.primary
    BackHandler(enabled = expanded) { expanded = false }
    Box(modifier.fillMaxSize()) {
        if (expanded) {
            Box(Modifier.fillMaxSize().clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { expanded = false },
            ).background(Color.Black.copy(alpha = .45f)))
        }
        FloatingActionButtonMenu(
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            expanded = expanded,
            button = {
                ToggleFloatingActionButton(
                    checked = expanded,
                    onCheckedChange = { checked ->
                        when {
                            suppressClick -> suppressClick = false
                            expanded || behavior == CreationBehavior.CHOOSE || (behavior == CreationBehavior.DICTATE && !recordAvailable) -> expanded = checked
                            behavior == CreationBehavior.DICTATE -> onRecord()
                            else -> onWrite()
                        }
                    },
                    containerColor = { primary },
                    contentAlignment = Alignment.Center,
                    containerSize = { 80.dp },
                    containerCornerRadius = { progress -> (24f + 16f * progress).dp },
                    modifier = Modifier.size(80.dp).pointerInput(behavior) {
                        if (behavior != CreationBehavior.CHOOSE) awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (awaitLongPressOrCancellation(down.id) != null) {
                                suppressClick = true
                                expanded = true
                            }
                        }
                    }.semantics {
                        contentDescription = fabDescription
                        stateDescription = if (expanded) fabStateOpen else fabStateClosed
                        if (behavior != CreationBehavior.CHOOSE) customActions = listOf(
                            CustomAccessibilityAction(pickMethodLabel) { expanded = true; true },
                        )
                    },
                ) {
                    val color = MaterialTheme.colorScheme.onPrimary
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (!expanded && behavior != CreationBehavior.CHOOSE) {
                        Icon(painterResource(if (behavior == CreationBehavior.DICTATE) R.drawable.ic_shortcut_dictation else R.drawable.ic_material_edit_square), contentDescription = null, modifier = Modifier.size(24.dp), tint = color)
                    } else {
                    Canvas(Modifier.size(24.dp)) {
                        val stroke = 2.dp.toPx()
                        if (expanded) {
                            drawLine(color, Offset(size.width * .2f, size.height * .2f), Offset(size.width * .8f, size.height * .8f), stroke, StrokeCap.Round)
                            drawLine(color, Offset(size.width * .8f, size.height * .2f), Offset(size.width * .2f, size.height * .8f), stroke, StrokeCap.Round)
                        } else {
                            drawLine(color, Offset(size.width * .5f, size.height * .16f), Offset(size.width * .5f, size.height * .84f), stroke, StrokeCap.Round)
                            drawLine(color, Offset(size.width * .16f, size.height * .5f), Offset(size.width * .84f, size.height * .5f), stroke, StrokeCap.Round)
                        }
                    }
                    }
                    }
                }
            },
        ) {
            FloatingActionButtonMenuItem(
                onClick = { expanded = false; onTranslate() },
                text = { Text(stringResource(R.string.mt_title)) },
                icon = { Icon(painterResource(R.drawable.ic_translate_24), contentDescription = null) },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
            if (importAvailable) FloatingActionButtonMenuItem(onClick = { expanded = false; onImportAudio() }, text = { Text(stringResource(R.string.creation_menu_audio)) }, icon = { Icon(painterResource(R.drawable.ic_audio_file_24), contentDescription = null, modifier = Modifier.size(24.dp)) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface)
            if (importAvailable) FloatingActionButtonMenuItem(onClick = { expanded = false; onImportImage() }, text = { Text(stringResource(R.string.creation_menu_image)) }, icon = { Icon(painterResource(R.drawable.ic_document_scanner_24), contentDescription = null, modifier = Modifier.size(24.dp)) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface)
            if (captureAvailable) FloatingActionButtonMenuItem(onClick = { expanded = false; onCapture() }, text = { Text(stringResource(R.string.creation_menu_camera)) }, icon = { Icon(painterResource(R.drawable.ic_photo_camera_24), contentDescription = null, modifier = Modifier.size(24.dp)) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface)
            FloatingActionButtonMenuItem(onClick = { expanded = false; onWrite() }, text = { Text(stringResource(R.string.creation_menu_write)) }, icon = { Icon(painterResource(R.drawable.ic_material_edit_square), contentDescription = null, modifier = Modifier.size(24.dp)) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface)
            if (recordAvailable) FloatingActionButtonMenuItem(onClick = { expanded = false; onRecord() }, text = { Text(stringResource(R.string.creation_menu_dictate)) }, icon = { Icon(painterResource(R.drawable.ic_shortcut_dictation), contentDescription = null, modifier = Modifier.size(24.dp)) }, containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)
        }
    }
}


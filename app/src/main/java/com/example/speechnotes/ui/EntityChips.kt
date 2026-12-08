package com.example.speechnotes.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.example.speechnotes.R
import com.example.speechnotes.entities.ContextChip
import com.example.speechnotes.entities.DetectedEntity
import com.example.speechnotes.entities.EntityChipPlanner
import com.example.speechnotes.entities.EntityKind
import com.example.speechnotes.entities.EntityLabels
import com.example.speechnotes.entities.EntitySystemAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/**
 * Contextual entity layer shared by the editor, dictation and both import screens: one detection
 * entry point, one chip row, one action sheet. Detection is debounced and runs off the main
 * thread, so typing and recording are never blocked.
 */

/** Debounced, off-main-thread detection; stale runs are cancelled by [LaunchedEffect] itself. */
@Composable
internal fun rememberDetectedEntities(text: String, enabled: Boolean = true): List<DetectedEntity> {
    var entities by remember { mutableStateOf(emptyList<DetectedEntity>()) }
    LaunchedEffect(text, enabled) {
        if (!enabled || text.isBlank() || text.length > DETECTION_MAX_CHARS) {
            entities = emptyList()
            return@LaunchedEffect
        }
        delay(DETECTION_DEBOUNCE_MS)
        entities = withContext(Dispatchers.Default) {
            com.example.speechnotes.entities.EntityDetector.detect(text)
        }
    }
    return entities
}

private const val DETECTION_DEBOUNCE_MS = 280L
private const val DETECTION_MAX_CHARS = 120_000

/** Stable identity of an entity across re-detections, used for the "freshly appeared" flash. */
private data class EntityKey(val kind: EntityKind, val start: Int, val end: Int)

private fun DetectedEntity.key() = EntityKey(kind, start, end)

/**
 * Span styles for detected entities: one accent (primary + underline, matching link styling), plus
 * a soft secondary-container flash that holds for a moment and fades out for entities that just
 * appeared. The same accent in both themes; no per-kind rainbow.
 */
@Composable
internal fun rememberEntitySpans(entities: List<DetectedEntity>): List<Pair<IntRange, SpanStyle>> {
    val colors = MaterialTheme.colorScheme
    var freshKeys by remember { mutableStateOf(emptySet<EntityKey>()) }
    var settledKeys by remember { mutableStateOf(emptySet<EntityKey>()) }
    val flash = remember { Animatable(0f) }
    LaunchedEffect(entities.map { it.key() }) {
        val keys = entities.map { it.key() }.toSet()
        val newlyFresh = keys - settledKeys
        if (newlyFresh.isEmpty()) return@LaunchedEffect
        settledKeys = settledKeys + newlyFresh
        freshKeys = newlyFresh
        flash.snapTo(1f)
        delay(700)
        flash.animateTo(0f, tween(900, easing = LinearEasing))
        freshKeys = emptySet()
    }
    return entities.map { entity ->
        val fresh = entity.key() in freshKeys
        val style = if (fresh) {
            SpanStyle(
                color = colors.primary,
                textDecoration = TextDecoration.Underline,
                background = colors.secondaryContainer.copy(alpha = 0.8f * flash.value),
            )
        } else {
            SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)
        }
        entity.range to style
    }
}

/** Style-only transformation for plain text fields (import cards). */
internal class EntityHighlightTransformation(
    private val spans: List<Pair<IntRange, SpanStyle>>,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val annotated = buildAnnotatedString {
            append(text)
            for ((range, style) in spans) {
                if (!range.isEmpty() && range.last < text.length) addStyle(style, range.first, range.last + 1)
            }
        }
        return TransformedText(annotated, OffsetMapping.Identity)
    }
}

internal fun chipIconRes(kind: EntityKind, withConference: Boolean): Int = when {
    kind == EntityKind.EVENT && withConference -> R.drawable.ic_video_call_24
    kind == EntityKind.EVENT -> R.drawable.ic_event_24
    kind == EntityKind.TASK || kind == EntityKind.DEADLINE -> R.drawable.ic_task_alt_24
    kind == EntityKind.DATE_TIME -> R.drawable.ic_schedule_24
    kind == EntityKind.CONFERENCE_LINK -> R.drawable.ic_video_call_24
    kind == EntityKind.URL -> R.drawable.ic_link_24
    kind == EntityKind.PHONE -> R.drawable.ic_call_24
    kind == EntityKind.EMAIL -> R.drawable.ic_mail_24
    else -> R.drawable.ic_location_on_24
}

/**
 * The whole contextual entity surface for one screen: a horizontal chip line above the toolbar,
 * the action sheet behind each chip and an overflow sheet behind "+N". Appears only when entities
 * exist; occupies no space otherwise.
 */
@Composable
internal fun EntityContextBar(
    text: String,
    entities: List<DetectedEntity>,
    noteId: Long?,
    onSystemAction: (EntitySystemAction) -> Unit,
    modifier: Modifier = Modifier,
    /** Supplied only where a note is being edited; adds the "Создать задачу" flow. */
    onCreateTask: ((String, Long?) -> Unit)? = null,
) {
    var selectedChip by remember { mutableStateOf<ContextChip?>(null) }
    var overflowOpen by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    val chips = remember(text, entities) { EntityChipPlanner.chips(text, entities) }
    val overflow = remember(text, entities) { EntityChipPlanner.overflowCount(entities, chips) }

    AnimatedVisibility(
        visible = chips.isNotEmpty(),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        ) {
            items(chips, key = { "${it.kind}-${it.entity.start}" }) { chip ->
                AssistChip(
                    onClick = { selectedChip = chip },
                    label = {
                        Column {
                            Text(stringResource(chip.headlineRes), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            chip.detail?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    },
                    leadingIcon = {
                        Icon(
                            painterResource(chipIconRes(chip.kind, chip.conferenceEntity != null)),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                )
            }
            if (overflow > 0) {
                item(key = "overflow") {
                    AssistChip(
                        onClick = { overflowOpen = true },
                        label = { Text("+$overflow", style = MaterialTheme.typography.labelLarge) },
                        leadingIcon = {
                            Icon(painterResource(R.drawable.ic_more_horiz_24), contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                    )
                }
            }
        }
    }

    selectedChip?.let { chip ->
        EntityActionSheet(
            chip = chip,
            noteId = noteId,
            onCreateTask = onCreateTask,
            onDismiss = { selectedChip = null },
            onSystemAction = onSystemAction,
            onCopy = {
                clipboard.setText(AnnotatedString(chip.entity.text))
                selectedChip = null
            },
        )
    }
    if (overflowOpen) {
        EntityOverflowSheet(
            text = text,
            entities = entities,
            onPick = { entity ->
                overflowOpen = false
                selectedChip = ContextChip(entity, chipHeadlineRes(entity), chipDetail(entity, System.currentTimeMillis()), null)
            },
            onDismiss = { overflowOpen = false },
        )
    }
}

internal fun chipHeadlineRes(entity: DetectedEntity): Int = when (entity.kind) {
    EntityKind.EVENT -> R.string.entity_chip_event
    EntityKind.TASK -> R.string.entity_chip_task
    EntityKind.DEADLINE -> R.string.entity_chip_due
    EntityKind.DATE_TIME -> R.string.entity_chip_datetime
    EntityKind.CONFERENCE_LINK -> R.string.entity_chip_conference
    EntityKind.URL -> R.string.entity_chip_link
    EntityKind.PHONE -> R.string.entity_chip_phone
    EntityKind.EMAIL -> R.string.entity_chip_email
    EntityKind.ADDRESS -> R.string.entity_chip_address
}

internal fun chipDetail(entity: DetectedEntity, nowMillis: Long): String? = when (entity.kind) {
    EntityKind.EVENT, EntityKind.DEADLINE, EntityKind.DATE_TIME -> entity.epochMillis?.let {
        EntityLabels.describe(it, entity.hasTimeish(), nowMillis, ZoneId.systemDefault())
    } ?: entity.title
    EntityKind.TASK -> entity.title
    EntityKind.CONFERENCE_LINK -> com.example.speechnotes.entities.ConferenceServices.byId(entity.serviceId)?.name
    EntityKind.ADDRESS -> entity.address
    else -> entity.url ?: entity.text
}

private fun DetectedEntity.hasTimeish(): Boolean =
    endEpochMillis != null || text.contains(':') || text.contains("час") ||
        text.contains("pm", true) || text.contains("am", true) ||
        text.contains("утр") || text.contains("вечер") || text.contains("дн") || text.contains("ноч")

/** Every recognized entity as a row; picking one opens its own action sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntityOverflowSheet(
    text: String,
    entities: List<DetectedEntity>,
    onPick: (DetectedEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    val nowMillis = System.currentTimeMillis()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.entity_all_entities),
                modifier = Modifier.padding(start = 24.dp, bottom = 8.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            entities.forEach { entity ->
                ListItem(
                    headlineContent = { Text(entity.text, maxLines = 2) },
                    supportingContent = chipDetail(entity, nowMillis)?.let { { Text(it, maxLines = 1) } },
                    leadingContent = {
                        Icon(painterResource(chipIconRes(entity.kind, false)), contentDescription = null)
                    },
                    modifier = Modifier.clickable { onPick(entity) },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * Actions for one entity. Time-bearing entities offer calendar and reminder; links, phones, mail
 * and addresses open the matching system app; tasks turn into note checklist items when the note
 * is being edited.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EntityActionSheet(
    chip: ContextChip,
    noteId: Long?,
    onCreateTask: ((String, Long?) -> Unit)?,
    onDismiss: () -> Unit,
    onSystemAction: (EntitySystemAction) -> Unit,
    onCopy: () -> Unit,
) {
    val entity = chip.entity
    var pendingReminder by remember { mutableStateOf<Long?>(null) }
    var pendingCalendar by remember { mutableStateOf<Long?>(null) }
    var taskTitle by rememberSaveable(entity.start) { mutableStateOf(entity.title.orEmpty()) }
    var taskDue by rememberSaveable(entity.start) { mutableStateOf<Long?>(entity.epochMillis) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(chipIconRes(chip.kind, chip.conferenceEntity != null)),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(stringResource(chip.headlineRes), style = MaterialTheme.typography.titleMedium)
                    chipDetail(entity, System.currentTimeMillis())?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            val begin = entity.epochMillis
            if (begin != null) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.entity_action_calendar)) },
                    leadingContent = { Icon(painterResource(R.drawable.ic_calendar_add_on_24), contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onSystemAction(
                            EntitySystemAction.Calendar(
                                title = entity.title ?: entity.text,
                                beginMillis = begin,
                                endMillis = entity.endEpochMillis?.takeIf { it > begin },
                                description = entity.text,
                            ),
                        )
                    },
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.entity_action_remind)) },
                    leadingContent = { Icon(painterResource(R.drawable.ic_notifications_24), contentDescription = null) },
                    modifier = Modifier.clickable { pendingReminder = begin },
                )
            }
            if (chip.kind == EntityKind.DATE_TIME && begin != null) ListItem(
                headlineContent = { Text(stringResource(R.string.entity_action_edit_datetime)) },
                leadingContent = { Icon(painterResource(R.drawable.ic_schedule_24), contentDescription = null) },
                modifier = Modifier.clickable { pendingCalendar = begin },
            )
            val openUrl: String? = when (chip.kind) {
                EntityKind.CONFERENCE_LINK -> chip.conferenceEntity?.url ?: entity.url
                EntityKind.URL -> entity.url
                else -> null
            }
            openUrl?.let { url ->
                ListItem(
                    headlineContent = { Text(stringResource(if (chip.kind == EntityKind.CONFERENCE_LINK) R.string.entity_action_join else R.string.entity_action_open_link)) },
                    leadingContent = { Icon(painterResource(R.drawable.ic_open_in_new_24), contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onSystemAction(EntitySystemAction.Url(url))
                    },
                )
            }
            when (chip.kind) {
                EntityKind.PHONE -> ListItem(
                    headlineContent = { Text(stringResource(R.string.entity_action_call)) },
                    leadingContent = { Icon(painterResource(R.drawable.ic_call_24), contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onSystemAction(EntitySystemAction.Dial(entity.phone.orEmpty()))
                    },
                )
                EntityKind.EMAIL -> ListItem(
                    headlineContent = { Text(stringResource(R.string.entity_action_email)) },
                    leadingContent = { Icon(painterResource(R.drawable.ic_mail_24), contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onSystemAction(EntitySystemAction.Email(entity.email.orEmpty()))
                    },
                )
                EntityKind.ADDRESS -> ListItem(
                    headlineContent = { Text(stringResource(R.string.entity_action_maps)) },
                    leadingContent = { Icon(painterResource(R.drawable.ic_location_on_24), contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onSystemAction(EntitySystemAction.Map(entity.address.orEmpty()))
                    },
                )
                else -> Unit
            }
            if (onCreateTask != null && (chip.kind == EntityKind.TASK || chip.kind == EntityKind.DEADLINE)) {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    OutlinedTextField(
                        value = taskTitle,
                        onValueChange = { taskTitle = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.entity_chip_task)) },
                        singleLine = true,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        TextButton(onClick = { pendingCalendar = taskDue ?: System.currentTimeMillis() }) {
                            Icon(painterResource(R.drawable.ic_schedule_24), contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(taskDue?.let { stringResource(R.string.entity_task_due_prefix) + EntityLabels.describe(it, false, System.currentTimeMillis(), ZoneId.systemDefault()) } ?: stringResource(R.string.entity_task_set_due))
                        }
                        if (taskDue != null) {
                            TextButton(onClick = { taskDue = null }) { Text(stringResource(R.string.entity_task_remove_due)) }
                        }
                    }
                    TextButton(
                        onClick = {
                            onDismiss()
                            onCreateTask(taskTitle.trim(), taskDue)
                        },
                        enabled = taskTitle.isNotBlank(),
                    ) {
                        Icon(painterResource(R.drawable.ic_task_alt_24), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (taskDue != null) R.string.entity_task_create_with_due else R.string.entity_create_task))
                    }
                }
            }
            ListItem(
                headlineContent = { Text(stringResource(R.string.common_copy)) },
                leadingContent = { Icon(painterResource(R.drawable.ic_content_copy_24), contentDescription = null) },
                modifier = Modifier.clickable(onClick = onCopy),
            )
            Spacer(Modifier.height(12.dp))
        }
    }

    pendingReminder?.let { initial ->
        DateTimeConfirm(
            initialMillis = initial,
            title = stringResource(R.string.entity_action_remind),
            confirmLabel = stringResource(R.string.entity_datetime_confirm),
            onConfirm = { resolved ->
                pendingReminder = null
                onDismiss()
                onSystemAction(EntitySystemAction.Reminder(resolved, entity.title ?: entity.text, noteId))
            },
            onDismissRequest = { pendingReminder = null },
        )
    }
    pendingCalendar?.let { initial ->
        DateTimeConfirm(
            initialMillis = initial,
            title = stringResource(R.string.entity_chip_datetime),
            confirmLabel = stringResource(if (chip.kind == EntityKind.TASK || chip.kind == EntityKind.DEADLINE) R.string.entity_task_set_due else R.string.common_done),
            onConfirm = { resolved ->
                pendingCalendar = null
                if (chip.kind == EntityKind.TASK || chip.kind == EntityKind.DEADLINE) {
                    taskDue = resolved
                } else {
                    onDismiss()
                    onSystemAction(
                        EntitySystemAction.Calendar(
                            title = entity.title ?: entity.text,
                            beginMillis = resolved,
                            endMillis = entity.endEpochMillis?.let { resolved + (it - (entity.epochMillis ?: it)) }
                                ?.takeIf { it > resolved },
                            description = entity.text,
                        ),
                    )
                }
            },
            onDismissRequest = { pendingCalendar = null },
        )
    }
}

/** Date then time confirmation, prefilled from the recognized moment. */
@Composable
private fun DateTimeConfirm(
    initialMillis: Long,
    title: String,
    confirmLabel: String,
    onConfirm: (Long) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var stage by rememberSaveable { mutableStateOf(0) } // 0 = date, 1 = time
    var chosenDate by remember { mutableStateOf(initialMillis) }
    var initialHour by remember { mutableStateOf(9) }
    var initialMinute by remember { mutableStateOf(0) }
    LaunchedEffect(initialMillis) {
        val zone = ZoneId.systemDefault()
        val moment = Instant.ofEpochMilli(initialMillis).atZone(zone)
        chosenDate = moment.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        initialHour = moment.hour
        initialMinute = moment.minute
    }
    if (stage == 0) {
        val dateState = rememberDatePickerState(initialSelectedDateMillis = chosenDate)
        DatePickerDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = {
                TextButton(onClick = {
                    dateState.selectedDateMillis?.let { chosenDate = it }
                    stage = 1
                }) { Text(stringResource(R.string.entity_datetime_next)) }
            },
            dismissButton = { TextButton(onClick = onDismissRequest) { Text(stringResource(R.string.common_cancel)) } },
        ) {
            DatePicker(state = dateState)
        }
    } else {
        val timeState = rememberTimePickerState(initialHour = initialHour, initialMinute = initialMinute, is24Hour = true)
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { Text(title) },
            text = { TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val zone = ZoneId.systemDefault()
                    val date = Instant.ofEpochMilli(chosenDate).atZone(zone).toLocalDate()
                    val resolved = date.atTime(timeState.hour, timeState.minute).atZone(zone).toInstant().toEpochMilli()
                    onConfirm(resolved)
                }) { Text(confirmLabel) }
            },
            dismissButton = { TextButton(onClick = onDismissRequest) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

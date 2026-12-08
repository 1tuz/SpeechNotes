package com.example.speechnotes.entities

import com.example.speechnotes.R
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Turns detected entities into the small set of contextual chips shown above the toolbar. Related
 * entities collapse: an event whose sentence contains a conference link becomes one "Видеовстреча"
 * chip, and the join action moves into its sheet instead of duplicating as a second chip.
 */
data class ContextChip(
    val entity: DetectedEntity,
    /** Short action name as a string resource: "Событие", "Задача", "Позвонить". */
    val headlineRes: Int,
    /** Informative tail: "Завтра, 15:00", a task title, a service name. */
    val detail: String?,
    /** Service attached through sentence proximity, subsumed into this chip. */
    val conferenceEntity: DetectedEntity?,
) {
    val kind: EntityKind get() = entity.kind
}

object EntityChipPlanner {

    private const val MAX_PRIMARY_CHIPS = 3

    fun chips(
        text: String,
        entities: List<DetectedEntity>,
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<ContextChip> {
        if (entities.isEmpty()) return emptyList()
        val order = mapOf(
            EntityKind.EVENT to 0,
            EntityKind.DEADLINE to 1,
            EntityKind.CONFERENCE_LINK to 2,
            EntityKind.TASK to 3,
            EntityKind.DATE_TIME to 4,
            EntityKind.URL to 5,
            EntityKind.PHONE to 6,
            EntityKind.EMAIL to 7,
            EntityKind.ADDRESS to 8,
        )
        // Past and cancelled happenings keep their text highlight but make no chips.
        val actionable = entities.filter {
            when (it.kind) {
                EntityKind.EVENT -> it.eventStatus == EventStatus.SCHEDULED && !it.past
                EntityKind.DATE_TIME -> true
                else -> true
            }
        }
        val result = mutableListOf<ContextChip>()
        val subsumed = mutableSetOf<DetectedEntity>()
        for (entity in actionable) {
            if (entity in subsumed) continue
            val conference = if (entity.kind == EntityKind.EVENT) {
                actionable.firstOrNull { other ->
                    other.kind == EntityKind.CONFERENCE_LINK && sameMeetingLine(text, entity, other)
                }
            } else null
            conference?.let { subsumed += it }
            result += ContextChip(entity, headlineRes(entity, conference), detail(entity, nowMillis, zone), conference)
        }
        val sorted = result.sortedBy { order[it.kind] ?: 9 }
        // One chip per unique action target: two URLs, two phones are distinct; duplicate ranges are not.
        return sorted.distinctBy { it.kind to it.entity.range.first }.take(MAX_PRIMARY_CHIPS)
    }

    /** Overflow count for the "+N" chip when the primary row is capped. */
    fun overflowCount(entities: List<DetectedEntity>, chips: List<ContextChip>): Int {
        val chipStarts = chips.map { it.entity.range.first }.toSet() +
            chips.mapNotNull { it.conferenceEntity?.range?.first }.toSet()
        return entities.count { it.range.first !in chipStarts && isChipWorthy(it) }
    }

    private fun isChipWorthy(entity: DetectedEntity): Boolean = when (entity.kind) {
        EntityKind.EVENT -> entity.eventStatus == EventStatus.SCHEDULED && !entity.past
        else -> true
    }

    /** Same paragraph and close together: the date and the meeting link name one meeting. */
    private fun sameMeetingLine(text: String, event: DetectedEntity, link: DetectedEntity): Boolean {
        val (from, to) = if (link.start >= event.end) event.end to link.start else link.end to event.start
        if (to - from > 160) return false
        // A line break in between puts the link in another paragraph: it stays its own chip.
        return !text.substring(from, to).contains('\n')
    }

    private fun headlineRes(entity: DetectedEntity, conference: DetectedEntity?): Int = when (entity.kind) {
        EntityKind.EVENT ->
            if (conference != null || entity.title?.contains("созвон", true) == true ||
                entity.title?.contains("вебинар", true) == true
            ) R.string.entity_chip_conference else R.string.entity_chip_event
        EntityKind.TASK -> R.string.entity_chip_task
        EntityKind.DEADLINE -> R.string.entity_chip_due
        EntityKind.DATE_TIME -> R.string.entity_action_remind
        EntityKind.CONFERENCE_LINK -> R.string.entity_action_join
        EntityKind.URL -> R.string.entity_action_open_link
        EntityKind.PHONE -> R.string.entity_action_call
        EntityKind.EMAIL -> R.string.entity_action_email
        EntityKind.ADDRESS -> R.string.entity_action_maps
    }

    private fun detail(entity: DetectedEntity, nowMillis: Long, zone: ZoneId): String? = when (entity.kind) {
        EntityKind.EVENT, EntityKind.DEADLINE, EntityKind.DATE_TIME ->
            entity.epochMillis?.let { EntityLabels.describe(it, entity.hasTimeShown(), nowMillis, zone) }
                ?.let { label -> if (entity.kind == EntityKind.DEADLINE) "до $label" else label }
                ?: entity.title?.take(24)
        EntityKind.TASK -> entity.title
        EntityKind.CONFERENCE_LINK -> ConferenceServices.byId(entity.serviceId)?.name
        EntityKind.URL, EntityKind.PHONE, EntityKind.EMAIL -> null
        EntityKind.ADDRESS -> entity.address?.take(24)
    }

    private fun DetectedEntity.hasTimeShown(): Boolean = endEpochMillis != null || text.contains(':') || text.contains("час") ||
        text.contains("pm", true) || text.contains("am", true) || text.contains("утр") || text.contains("вечер") ||
        text.contains("дн") || text.contains("ноч")
}

/**
 * Russian chip/sheet labels for absolute moments. The day part speaks in relative words when it
 * can ("Сегодня", "Завтра, 15:00"), otherwise as "12 дек, 15:00".
 */
object EntityLabels {
    private val monthAbbreviations = listOf(
        "янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек",
    )
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun describe(epochMillis: Long, showTime: Boolean, nowMillis: Long, zone: ZoneId): String {
        val moment = Instant.ofEpochMilli(epochMillis).atZone(zone)
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val day = moment.toLocalDate()
        val dayDiff = day.toEpochDay() - today.toEpochDay()
        val dayLabel = when (dayDiff) {
            0L -> "Сегодня"
            1L -> "Завтра"
            2L -> "Послезавтра"
            -1L -> "Вчера"
            -2L -> "Позавчера"
            in 2..6 -> weekdayName(day)
            else -> "${day.dayOfMonth} ${monthAbbreviations[day.monthValue - 1]}" +
                (if (day.year != today.year) " ${day.year}" else "")
        }
        val timeLabel = if (showTime) timeFormatter.format(moment) else null
        return listOfNotNull(dayLabel, timeLabel).joinToString(", ")
    }

    private fun weekdayName(date: java.time.LocalDate): String = when (date.dayOfWeek) {
        java.time.DayOfWeek.MONDAY -> "Пн"
        java.time.DayOfWeek.TUESDAY -> "Вт"
        java.time.DayOfWeek.WEDNESDAY -> "Ср"
        java.time.DayOfWeek.THURSDAY -> "Чт"
        java.time.DayOfWeek.FRIDAY -> "Пт"
        java.time.DayOfWeek.SATURDAY -> "Сб"
        else -> "Вс"
    }
}

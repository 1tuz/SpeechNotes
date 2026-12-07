package com.example.speechnotes.entities

/**
 * One recognized piece of useful content in a note text. Entities are always computed on the fly
 * for the current text; [range] refers to that same text, so highlights and tap targets stay valid
 * until the text changes.
 */
data class DetectedEntity(
    val kind: EntityKind,
    /** Inclusive start / exclusive end inside the scanned text. */
    val start: Int,
    val end: Int,
    /** The exact substring, kept so entities survive short text edits and can be re-anchored. */
    val text: String,
    /** Absolute epoch millis for date-bearing kinds; null when the entity carries no time. */
    val epochMillis: Long? = null,
    /** Interval end, when the phrase expressed one ("с 13:00 до 15:00"). */
    val endEpochMillis: Long? = null,
    /** True when the value came from a relative phrase and was fixed against a known "now". */
    val relative: Boolean = false,
    /** True when the date phrase pointed into the past (no event intent should be offered). */
    val past: Boolean = false,
    /** EVENT/TASK/DEADLINE subject extracted from the sentence. */
    val title: String? = null,
    /** Normalized URL for link kinds, always kept whole including query parameters. */
    val url: String? = null,
    /** Conference service id from [ConferenceServices], when the link is a known meeting room. */
    val serviceId: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val address: String? = null,
    /** EVENT lifecycle: what the sentence says about it (cancelled/postponed dates make no chips). */
    val eventStatus: EventStatus = EventStatus.SCHEDULED,
) {
    val range: IntRange get() = start until end
}

enum class EntityKind {
    /** A date/time worth a calendar or reminder action, without event intent. */
    DATE_TIME,
    /** A sentence about a dated meeting or happening. */
    EVENT,
    /** A commitment phrase ("нужно подготовить отчёт"). */
    TASK,
    /** A task bound to a date ("отправить до пятницы"). */
    DEADLINE,
    /** A link into a known conferencing service. */
    CONFERENCE_LINK,
    URL,
    ADDRESS,
    PHONE,
    EMAIL,
}

enum class EventStatus { SCHEDULED, PAST, CANCELLED, RESCHEDULED }

/** Kinds whose chips make sense while recording or importing, where no editor exists. */
val NOTE_EDITOR_ONLY_KINDS = setOf(EntityKind.TASK, EntityKind.DEADLINE)

/** Stable comparator: left-to-right, stronger intent first on ties. */
internal val ENTITY_PRIORITY: Map<EntityKind, Int> = mapOf(
    EntityKind.CONFERENCE_LINK to 0,
    EntityKind.EVENT to 0,
    EntityKind.DEADLINE to 1,
    EntityKind.TASK to 1,
    EntityKind.EMAIL to 2,
    EntityKind.URL to 2,
    EntityKind.PHONE to 2,
    EntityKind.ADDRESS to 2,
    EntityKind.DATE_TIME to 3,
)

/** Chooses which candidate wins an overlapping range: earlier priority, then earlier position. */
internal fun resolveOverlaps(candidates: List<DetectedEntity>): List<DetectedEntity> {
    val accepted = mutableListOf<DetectedEntity>()
    for (candidate in candidates.sortedWith(
        compareBy({ ENTITY_PRIORITY[it.kind] ?: 9 }, { it.start }, { -(it.end - it.start) })
    )) {
        if (accepted.none { it.start < candidate.end && candidate.start < it.end }) accepted += candidate
    }
    return accepted.sortedBy { it.start }
}

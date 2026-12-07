package com.example.speechnotes.entities

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The single recognition engine every text source goes through (editor, dictation, transcripts,
 * OCR, shared text). Lightweight regex scanners run in one pass; sentence-level intent analysis
 * turns dated meeting sentences into events and commitment phrases into tasks. No network, no
 * models: pure string work over the given text.
 */
object EntityDetector {

    /** Guard rail for editor keystrokes: beyond this the note is scanned without intent analysis. */
    const val MAX_TEXT_CHARS = 120_000
    /** For very long texts the intent pass runs on the tail, where new content usually lands. */
    private const val INTENT_WINDOW_CHARS = 20_000

    /**
     * Detects entities in [text]. Ranges refer to the same string passed in. Arabic-Indic digits
     * and other digit variants are normalized before scanning, so ranges match either way.
     */
    fun detect(
        text: String,
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<DetectedEntity> {
        if (text.length > MAX_TEXT_CHARS) return emptyList()
        val normalized = ContactScanner.normalizeDigits(text)
        if (normalized.isBlank()) return emptyList()
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), zone)

        val candidates = mutableListOf<DetectedEntity>()

        val links = ContactScanner.findLinks(normalized)
        val emails = ContactScanner.findEmails(normalized)
        val protected = links.map { it.range } + emails
        val phones = ContactScanner.findPhones(normalized, protected)
        val addresses = ContactScanner.findAddresses(normalized, protected)
        val dates = DateTimeParser.find(normalized, now)

        for (link in links) {
            val service = ConferenceServices.resolve(link.url)
            candidates += DetectedEntity(
                kind = if (service != null) EntityKind.CONFERENCE_LINK else EntityKind.URL,
                start = link.range.first,
                end = link.range.last + 1,
                text = link.url,
                url = link.url,
                serviceId = service?.id,
            )
        }
        for (range in emails) {
            candidates += DetectedEntity(
                kind = EntityKind.EMAIL, start = range.first, end = range.last + 1, text = normalized.substring(range),
                email = normalized.substring(range),
            )
        }
        for (range in phones) {
            candidates += DetectedEntity(
                kind = EntityKind.PHONE, start = range.first, end = range.last + 1, text = normalized.substring(range),
                phone = normalized.substring(range),
            )
        }
        for (range in addresses) {
            candidates += DetectedEntity(
                kind = EntityKind.ADDRESS, start = range.first, end = range.last + 1, text = normalized.substring(range),
                address = normalized.substring(range),
            )
        }
        for (date in dates) {
            candidates += DetectedEntity(
                kind = EntityKind.DATE_TIME,
                start = date.range.first,
                end = date.range.last + 1,
                text = normalized.substring(date.range),
                epochMillis = date.epochMillis,
                endEpochMillis = date.endEpochMillis,
                relative = date.relative,
                past = date.past,
            )
        }

        detectIntent(normalized, now, dates, candidates)

        val seen = mutableSetOf<Pair<EntityKind, IntRange>>()
        return resolveOverlaps(candidates)
            .filter { seen.add(it.kind to it.range) }
    }

    /**
     * Sentence pass: dated meeting sentences become events, commitment phrases become tasks and
     * deadlines. The entity range stays on the concrete phrase (the date or the commitment), while
     * the sentence supplies the human-readable title.
     */
    private fun detectIntent(
        normalized: String,
        now: ZonedDateTime,
        dates: List<DateTimeParser.Match>,
        candidates: MutableList<DetectedEntity>,
    ) {
        val window = if (normalized.length <= INTENT_WINDOW_CHARS) 0 until normalized.length else
            (normalized.length - INTENT_WINDOW_CHARS) until normalized.length
        for (sentence in IntentScanner.sentences(normalized.substring(window))) {
            val offset = window.first
            val absolute = offset + sentence.range.first..offset + sentence.range.last
            val sentenceDates = dates.filter { it.range.first >= absolute.first && it.range.first <= absolute.last }
            val isEvent = IntentScanner.isEventSentence(sentence.text)
            val status = IntentScanner.eventStatus(sentence.text)

            if (isEvent && sentenceDates.isNotEmpty()) {
                // One event per sentence, anchored at the strongest dated phrase.
                val anchor = sentenceDates.maxByOrNull { (it.range.last - it.range.first) + if (it.hasTime) 1 else 0 }!!
                val epoch = anchor.epochMillis
                val past = epoch < now.toInstant().toEpochMilli()
                val visibleStatus = when {
                    status == EventStatus.CANCELLED -> EventStatus.CANCELLED
                    past -> EventStatus.PAST
                    else -> EventStatus.SCHEDULED
                }
                candidates += DetectedEntity(
                    kind = EntityKind.EVENT,
                    start = anchor.range.first,
                    end = anchor.range.last + 1,
                    text = normalized.substring(anchor.range),
                    epochMillis = epoch,
                    endEpochMillis = anchor.endEpochMillis,
                    relative = anchor.relative,
                    past = past,
                    title = IntentScanner.sentenceTitle(sentence),
                    eventStatus = visibleStatus,
                )
            }

            val taskRange = IntentScanner.findTaskRange(normalized.substring(window), sentence)
                ?.let { offset + it.first..offset + it.last }
            if (taskRange != null) {
                // A date in a commitment sentence is its due date; a marked one ("до пятницы") wins.
                val deadlineDate = sentenceDates.lastOrNull { date ->
                    IntentScanner.isDeadlineMarker(normalized, sentence.copy(range = absolute), date.range.first)
                } ?: sentenceDates.singleOrNull()
                if (deadlineDate != null) {
                    candidates += DetectedEntity(
                        kind = EntityKind.DEADLINE,
                        start = deadlineDate.range.first,
                        end = deadlineDate.range.last + 1,
                        text = normalized.substring(deadlineDate.range),
                        epochMillis = deadlineDate.epochMillis,
                        endEpochMillis = deadlineDate.endEpochMillis,
                        relative = deadlineDate.relative,
                        past = deadlineDate.past,
                        title = normalized.substring(taskRange),
                    )
                } else {
                    candidates += DetectedEntity(
                        kind = EntityKind.TASK,
                        start = taskRange.first,
                        end = taskRange.last + 1,
                        text = normalized.substring(taskRange),
                        title = normalized.substring(taskRange),
                    )
                }
            }
        }
    }
}

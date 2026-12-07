package com.example.speechnotes.entities

/**
 * Sentence-level recognition of intent around recognized content: which sentences speak about a
 * meeting, which about a commitment, and whether a date inside them is a deadline. Russian,
 * English and Arabic marker vocabulary; everything is word-bounded to avoid false positives.
 */
internal object IntentScanner {

    data class Sentence(val range: IntRange, val text: String)

    fun sentences(text: String): List<Sentence> {
        val result = mutableListOf<Sentence>()
        var start = 0
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            if (ch == '.' || ch == '!' || ch == '?' || ch == '…' || ch == '\n') {
                if (index > start) result += makeSentence(text, start, index)
                start = index + 1
            }
            index++
        }
        if (start < text.length) result += makeSentence(text, start, text.length)
        return result
    }

    private fun makeSentence(text: String, from: Int, to: Int): Sentence {
        var start = from
        var end = to
        while (start < end && (text[start] == ' ' || text[start] == '\u00A0' || text[start] == '-' || text[start] == '*')) start++
        while (end > start && (text[end - 1] == ' ' || text[end - 1] == '\u00A0')) end--
        return Sentence(start until end, text.substring(start, end))
    }

    private val ruTaskMarker = Regex(
        """(?:нужно|надо|необходимо|не\s+забыть|стоит|пора|запланировал[аи]?|собираюсь|планирую)""",
        RegexOption.IGNORE_CASE,
    )
    private val ruTaskVerb = Regex(
        """(?:подготовить|подготовлю|отправить|отправлю|выслать|вышлю|написать|напишу|позвонить|позвоню|купить|куплю|сделать|сделаю|проверить|проверю|заказать|закажу|записаться|запишусь|оплатить|оплачу|забрать|заберу|передать|передам|загрузить|загружу|прочитать|прочту|ответить|отвечу|согласовать|согласую|обновить|обновлю|исправить|исправлю|доделать|доделаю|созвониться|созвонюсь|встретиться|забронировать|забронирую|оформить|оформлю|зарегистрироваться|зарегистрируюсь|напомнить|напомню)""",
        RegexOption.IGNORE_CASE,
    )
    private val enTaskMarker = Regex(
        """(?:need\s+to|have\s+to|must|don'?t\s+forget\s+to|remember\s+to|should|todo:?|to-do:?|task:?)""",
        RegexOption.IGNORE_CASE,
    )
    private val enTaskVerb = Regex(
        """\b(?:prepare|send|write|call|buy|finish|check|submit|review|book|schedule|pay|clean|fix|update|email|order|complete|deliver|pick\s+up)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val arTaskMarker = Regex("""(?:يجب|لازم|لا\s+تنس[ىى]|تذكر\s+أن|مطلوب|أريد\s+أن)""")
    private val leadingPronouns = Regex(
        """^(?:мне|нам|тебе|ему|ей|им|нас|меня|тебя|его|её|их|я|мы|ты|вы|он|она|они|i|we|you|he|she|they)\s+""",
        RegexOption.IGNORE_CASE,
    )
    private val ruEventKeyword = Regex(
        """(?:встреч(?:а|аюсь|емся|у|е)|созвон|звонок|совещание|план[её]рк|конференц|собеседование|интервью|вебинар|лекци|мероприят|праздник|день\s+рождения|визит|при[её]м|рейс|вылет|посадка|обед|ужин|кофе|занятие|сеанс|экзамен|защит[аа]|презентация|демо|показ)""",
        RegexOption.IGNORE_CASE,
    )
    private val enEventKeyword = Regex(
        """\b(?:meeting|call|appointment|interview|conference|webinar|lecture|event|party|birthday|flight|lunch|dinner|coffee|visit|standup|sync|reservation|talk|demo|exam|defence|defense)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val arEventKeyword = Regex("""(?:اجتماع|مقابلة|مؤتمر|موعد|رحلة|حفلة|عشاء|غداء|محاضرة|امتحان|زيارة|عرض)""")
    private val cancelledMarker = Regex(
        """(?:отмен[её]н|отмен(?:ить|или|ят)|не\s+состоится|перенес(?:ена|ли|ён|ли\s+на)|переносится|cancell?ed|postponed|moved\s+to|reschedul\w*|أُلغيت|ألغيت|تم\s+تأجيل)""",
        RegexOption.IGNORE_CASE,
    )
    private val deadlinePreposition = Regex(
        """(?:^|\s)(?:до|к|перед|не\s+позднее|by|before|until|till|قبل)\s*$""",
        RegexOption.IGNORE_CASE,
    )

    private const val MAX_TITLE_CHARS = 90

    /** True when the sentence talks about a happening worth a calendar event. */
    fun isEventSentence(sentenceText: String): Boolean =
        ruEventKeyword.containsMatchIn(sentenceText) ||
            enEventKeyword.containsMatchIn(sentenceText) ||
            arEventKeyword.containsMatchIn(sentenceText)

    /** What the sentence says about its event: cancelled/postponed mentions never invite actions. */
    fun eventStatus(sentenceText: String): EventStatus = when {
        cancelledMarker.containsMatchIn(sentenceText) -> EventStatus.CANCELLED
        else -> EventStatus.SCHEDULED
    }

    /** A commitment phrase range inside the sentence, or null. The range is what gets highlighted. */
    fun findTaskRange(text: String, sentence: Sentence): IntRange? {
        val local = sentence.text
        val marker = ruTaskMarker.find(local) ?: enTaskMarker.find(local) ?: arTaskMarker.find(local)
        val verb = if (marker == null) ruTaskVerb.find(local) ?: enTaskVerb.find(local) else null
        if (marker == null) {
            if (verb == null) return null
            // A bare imperative only counts at the start of the sentence: "подготовить отчёт" is a
            // task, "пора подготовить отчёт" is covered by the marker branch above.
            if (verb.range.first > 0) return null
        }
        // The subject starts after the marker ("нужно", "need to"), or at the imperative verb.
        val startLocal = marker?.range?.last?.plus(1) ?: verb!!.range.first
        if (startLocal > local.length) return null
        var body = local.substring(startLocal)
        var skipped = 0
        // Drop a leading pronoun right after the marker ("нужно мне подготовить").
        leadingPronouns.find(body)?.let { pronoun -> skipped += pronoun.value.length; body = body.substring(pronoun.value.length) }
        val punctuation = " \u00A0.:;,—-"
        val trimmedStart = body.length - body.trimStart { it in punctuation }.length
        skipped += trimmedStart
        var title = body.trimStart { it in punctuation }.trimEnd(',', ';', ':', '-')
        if (title.length > MAX_TITLE_CHARS) title = title.take(MAX_TITLE_CHARS).trimEnd() + "…"
        if (title.isEmpty()) return null
        val rangeStart = sentence.range.first + startLocal + skipped
        return rangeStart until (rangeStart + title.length)
    }

    /** Is the word right before [dateStart] a deadline preposition ("до пятницы", "by Friday")? */
    fun isDeadlineMarker(text: String, sentence: Sentence, dateStart: Int): Boolean {
        if (dateStart !in sentence.range) return false
        val before = text.substring(sentence.range.first, dateStart)
        return deadlinePreposition.containsMatchIn(before)
    }

    /** Cuts a human-readable subject out of a sentence for chips and calendar titles. */
    fun sentenceTitle(sentence: Sentence, stripRange: IntRange? = null): String {
        var value = sentence.text
        if (stripRange != null && sentence.range.contains(stripRange)) {
            value = value.substring(0, (stripRange.first - sentence.range.first).coerceAtMost(value.length)).trim()
        }
        value = value.trim().trimEnd(',', ';', ':', '-')
        if (value.length > MAX_TITLE_CHARS) value = value.take(MAX_TITLE_CHARS).trimEnd() + "…"
        return value.ifEmpty { sentence.text.take(MAX_TITLE_CHARS) }
    }

    private fun IntRange.contains(other: IntRange): Boolean = first <= other.first && last >= other.last
}

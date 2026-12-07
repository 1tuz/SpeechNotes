package com.example.speechnotes.entities

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Natural-language date/time recognition for Russian, English and Arabic: absolute dates
 * ("12 мая", "May 5, 2026", "٨ مايو"), ISO forms, weekdays ("в пятницу", "next Tuesday"),
 * relative phrases ("завтра в 9", "in 2 hours", "بعد ساعتين"), clock times with meridiem
 * ("в 9:30 вечера", "3:30 pm", "٧ م") and intervals ("с 13:00 до 15:00", "13:00–15:00").
 *
 * Detection runs on a digit-normalized copy of the text: Arabic-Indic digits map 1:1 onto ASCII,
 * so ranges stay valid in the original string. Links and emails are protected — a blog URL with
 * "/2026/12/08/" never becomes a date.
 */
internal object DateTimeParser {

    /** One resolved moment (or interval) with its source range. */
    data class Match(
        val range: IntRange,
        val epochMillis: Long,
        val endEpochMillis: Long?,
        val hasTime: Boolean,
        val relative: Boolean,
        val past: Boolean,
    )

    private class Anchor(
        var range: IntRange,
        var epochMillis: Long,
        var endEpochMillis: Long? = null,
        var hasTime: Boolean = false,
        val relative: Boolean = false,
        /** "через час" style spans never merge into a nearby date. */
        val through: Boolean = false,
        /** Pure clock times ("в 9:30") may merge into a nearby date; "завтра вечером" never does. */
        val pureTime: Boolean = false,
    )

    fun find(text: String, now: ZonedDateTime): List<Match> {
        val normalized = ContactScanner.normalizeDigits(text)
        val protected = ContactScanner.findLinks(normalized).map { it.range } +
            ContactScanner.findEmails(normalized) + ContactScanner.findPhones(normalized, emptyList())
        val anchors = mutableListOf<Anchor>()
        findIsoDates(normalized, now, protected, anchors)
        findNumericDates(normalized, now, protected, anchors)
        findMonthNameDates(normalized, now, protected, anchors)
        findWeekdays(normalized, now, protected, anchors)
        findRelativePhrases(normalized, now, protected, anchors)
        findIntervalsAndTimes(normalized, now, protected, anchors)
        mergeTimesIntoDates(anchors, normalized, now)
        val seen = mutableSetOf<IntRange>()
        val nowMillis = now.toInstant().toEpochMilli()
        return anchors.map { anchor ->
            Match(
                range = anchor.range,
                epochMillis = anchor.epochMillis,
                endEpochMillis = anchor.endEpochMillis,
                hasTime = anchor.hasTime,
                relative = anchor.relative,
                past = anchor.epochMillis < nowMillis,
            )
        }
            .filter { seen.add(it.range) }
            .sortedBy { it.range.first }
    }

    // ---- shared vocabulary ----------------------------------------------------------------
    // Every group inside these tables is non-capturing: callers count groups positionally.

    private const val NBSP = '\u00A0'
    private val sp = """[ $NBSP]"""
    private val notLetter = """(?<![A-Za-zА-Яа-яЁё])"""
    private val letterEnd = """(?![A-Za-zА-Яа-яЁё])"""

    private val ruMonths = listOf(
        "январ(?:ь|я|е|ю)", "феврал(?:ь|я|е|ю)", "март(?:а|е)?", "апрел(?:ь|я|е|ю)", "ма(?:й|я|е|ю)",
        "июн(?:ь|я|е|ю)", "июл(?:ь|я|е|ю)", "август(?:а|е)?", "сентябр(?:ь|я|е|ю)", "октябр(?:ь|я|е|ю)",
        "ноябр(?:ь|я|е|ю)", "декабр(?:ь|я|е|ю)",
    )
    private val enMonths = listOf(
        "jan(?:uary)?", "feb(?:ruary)?", "mar(?:ch)?", "apr(?:il)?", "may", "jun(?:e)?", "jul(?:y)?",
        "aug(?:ust)?", "sep(?:t|tember)?", "oct(?:ober)?", "nov(?:ember)?", "dec(?:ember)?",
    )
    private val arMonths = listOf(
        "يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس", "سبتمبر",
        "أكتوبر", "نوفمبر", "ديسمبر",
    )
    private val ruWeekdays = listOf(
        "понедельник(?:а|у)?", "вторник(?:а|у)?", "сред(?:у|а)", "четверг(?:а)?", "пятниц(?:у|а)",
        "суббот(?:у|а)", "воскресень(?:е|я)",
    )
    private val enWeekdays = listOf(
        "mon(?:day)?", "tues?(?:day)?", "wed(?:nesday)?", "thur?s(?:day)?", "fri(?:day)?",
        "sat(?:urday)?", "sun(?:day)?",
    )
    private val arWeekdays = listOf(
        "الاثنين" to 1, "الثلاثاء" to 2, "الأربعاء" to 3, "الاربعاء" to 3, "الخميس" to 4,
        "الجمعة" to 5, "الجمعه" to 5, "السبت" to 6, "الأحد" to 7, "الاحد" to 7,
    )

    private val ruMonthPattern = ruMonths.joinToString("|")
    private val enMonthPattern = enMonths.joinToString("|")
    private val arMonthPattern = arMonths.joinToString("|")
    private val ruWeekdayPattern = ruWeekdays.joinToString("|")
    private val enWeekdayPattern = enWeekdays.joinToString("|")
    private val arWeekdayPattern = arWeekdays.joinToString("|") { it.first }

    private val meridiemRu = "утра|утром|дня|дн[её]м|вечера|вечером|ночи|ночью"
    private val meridiemEn = "a\\.m\\.|p\\.m\\.|am|pm"

    /** Returns the 1-based month for a matched month word, or null when the word is unknown. */
    private fun monthIndexOf(word: String): Int? {
        val lower = word.lowercase().replace('ё', 'е')
        ruMonths.forEachIndexed { index, pattern ->
            if (Regex("^(?:$pattern)$").matches(lower)) return index + 1
        }
        enMonths.forEachIndexed { index, pattern ->
            if (Regex("^(?:$pattern)$", RegexOption.IGNORE_CASE).matches(lower)) return index + 1
        }
        arMonths.forEachIndexed { index, name -> if (name == word) return index + 1 }
        return null
    }

    private fun weekdayIndexOf(word: String): Int? {
        val lower = word.lowercase()
        ruWeekdays.forEachIndexed { index, pattern ->
            if (Regex("^(?:$pattern)$").matches(lower)) return index + 1
        }
        enWeekdays.forEachIndexed { index, pattern ->
            if (Regex("^(?:$pattern)$", RegexOption.IGNORE_CASE).matches(lower)) return index + 1
        }
        return arWeekdays.firstOrNull { it.first == word }?.second
    }

    /** Numeric d.m versus m.d follows the dominant script of the note. */
    private fun looksLatin(text: String): Boolean {
        var latin = 0
        var other = 0
        for (ch in text) when {
            ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
            ch.code in 0x400..0x4FF || ch.code in 0x600..0x6FF -> other++
        }
        return latin > other
    }

    // ---- absolute dates -------------------------------------------------------------------

    private fun findIsoDates(text: String, now: ZonedDateTime, protected: List<IntRange>, out: MutableList<Anchor>) {
        val pattern = Regex("""(?<![\d./-])(\d{4})[-./](\d{2})[-./](\d{2})(?![\d./])""")
        for (match in pattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val date = runCatching {
                LocalDate.of(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt())
            }.getOrNull() ?: continue
            out += Anchor(match.range, now.with(date).toDayStartMillis())
        }
    }

    private fun findNumericDates(text: String, now: ZonedDateTime, protected: List<IntRange>, out: MutableList<Anchor>) {
        val pattern = Regex("""(?<![\d./-])(\d{1,2})[./](\d{1,2})(?:[./](\d{2,4}))?(?![\d./])""")
        val latin = looksLatin(text)
        for (match in pattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val first = match.groupValues[1].toInt()
            val second = match.groupValues[2].toInt()
            // "25.12" reads day.month in RU/AR notes; in latin-only notes "12/25" is month.day.
            val (day, month) = when {
                first > 12 && second <= 12 -> first to second
                second > 12 && first <= 12 -> second to first
                latin -> second to first
                else -> first to second
            }
            if (month !in 1..12 || day !in 1..31) continue
            val yearText = match.groupValues[3]
            val base = now.with(LocalDate.of(resolveYear(yearText, now), month, day))
            // A bare day.month means the nearest occurrence within ±1 year.
            val date = if (yearText.isEmpty()) nearestYear(base, now) else base
            out += Anchor(match.range, date.toDayStartMillis())
        }
    }

    private fun resolveYear(text: String, now: ZonedDateTime): Int {
        if (text.isEmpty()) return now.year
        val value = text.toInt()
        return when {
            text.length == 2 -> if (value < 70) 2000 + value else 1900 + value
            value in 1900..2200 -> value
            else -> now.year
        }
    }

    private fun nearestYear(base: ZonedDateTime, now: ZonedDateTime): ZonedDateTime = when {
        base.isBefore(now.minusYears(1).plusMonths(1)) -> base.plusYears(1)
        base.isAfter(now.plusYears(1)) -> base.minusYears(1)
        else -> base
    }

    private fun findMonthNameDates(text: String, now: ZonedDateTime, protected: List<IntRange>, out: MutableList<Anchor>) {
        val dayFirst = Regex(
            """(?<!\d)(\d{1,2})$sp+((?:$ruMonthPattern)|(?:$enMonthPattern)|(?:$arMonthPattern))$letterEnd(?:$sp+год(?:у|а)?|,?$sp*(\d{4}))?""",
            RegexOption.IGNORE_CASE,
        )
        val monthFirst = Regex(
            """((?:$ruMonthPattern)|(?:$enMonthPattern)|(?:$arMonthPattern))$letterEnd$sp+(\d{1,2})(?!\d)(?:,?$sp*(\d{4}))?""",
            RegexOption.IGNORE_CASE,
        )
        for (match in dayFirst.findAll(text)) {
            if (match.range overlaps protected) continue
            val day = match.groupValues[1].toInt()
            val month = monthIndexOf(match.groupValues[2]) ?: continue
            if (day !in 1..31) continue
            val base = now.with(LocalDate.of(resolveYear(match.groupValues[3], now), month, day))
            out += Anchor(match.range, nearestYear(base, now).toDayStartMillis())
        }
        for (match in monthFirst.findAll(text)) {
            if (match.range overlaps protected) continue
            val month = monthIndexOf(match.groupValues[1]) ?: continue
            val day = match.groupValues[2].toInt()
            if (day !in 1..31) continue
            val base = now.with(LocalDate.of(resolveYear(match.groupValues[3], now), month, day))
            out += Anchor(match.range, nearestYear(base, now).toDayStartMillis())
        }
    }

    // ---- weekdays -------------------------------------------------------------------------

    private fun findWeekdays(text: String, now: ZonedDateTime, protected: List<IntRange>, out: MutableList<Anchor>) {
        val pattern = Regex(
            """$notLetter(?:в|во|на)?$sp*((?:следующ|след|прошл)(?:[а-яё]{1,3})?$sp*)?((?:$ruWeekdayPattern)|(?:$enWeekdayPattern)|(?:$arWeekdayPattern))$letterEnd""",
            RegexOption.IGNORE_CASE,
        )
        for (match in pattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val weekday = weekdayIndexOf(match.groupValues[2]) ?: continue
            val modifier = match.groupValues[1]
            val base = when {
                modifier.startsWith("прошл", true) || modifier.equals("last", true) ->
                    shiftToWeekday(now, weekday, backward = true)
                else -> shiftToWeekday(now, weekday, backward = false).let {
                    if (modifier.startsWith("след", true) || modifier.equals("next", true)) it.plusWeeks(1) else it
                }
            }
            out += Anchor(match.range, base.toDayStartMillis(), relative = true)
        }
    }

    /** Nearest day strictly after (or before) now carrying [weekday] (Monday = 1). */
    private fun shiftToWeekday(now: ZonedDateTime, weekday: Int, backward: Boolean): ZonedDateTime {
        var day = now
        do {
            day = if (backward) day.minusDays(1) else day.plusDays(1)
        } while (day.dayOfWeek.value != weekday)
        return day
    }

    // ---- relative phrases -----------------------------------------------------------------

    private fun findRelativePhrases(text: String, now: ZonedDateTime, protected: List<IntRange>, out: MutableList<Anchor>) {
        findRuRelative(text, now, protected, out)
        findEnRelative(text, now, protected, out)
        findArRelative(text, now, protected, out)
    }

    private fun dayMoment(base: ZonedDateTime, hour: Int?): ZonedDateTime =
        if (hour == null) base.with(LocalTime.MIN) else base.with(LocalTime.of(hour.coerceIn(0, 23), 0))

    private fun findRuRelative(text: String, now: ZonedDateTime, protected: List<IntRange>, out: MutableList<Anchor>) {
        val dayPattern = Regex(
            """$notLetter(позавчера|вчера|завтра|послезавтра|сегодня)(?:$sp+(утром|дн[её]м|вечером|ночью))?$letterEnd""",
            RegexOption.IGNORE_CASE,
        )
        for (match in dayPattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val base = when (match.groupValues[1].lowercase()) {
                "позавчера" -> now.minusDays(2)
                "вчера" -> now.minusDays(1)
                "завтра" -> now.plusDays(1)
                "послезавтра" -> now.plusDays(2)
                else -> now
            }
            val hour = when (match.groupValues[2].lowercase().replace('ё', 'е')) {
                "утром" -> 9
                "днем" -> 13
                "вечером" -> 18
                "ночью" -> 22
                else -> null
            }
            val resolved = dayMoment(base, hour)
            out += Anchor(match.range, resolved.toInstant().toEpochMilli(), hasTime = hour != null, relative = true)
        }
        val throughPattern = Regex(
            """через$sp+(полчаса|полтора$sp+часа|час(?:а|ов)?|пару$sp+недел[юию]*|(\d{1,3})$sp*(минут[уы]?|час(?:а|ов)?|дн[яей]+|недел[юию]*|месяц[а-яеё]*))""",
            RegexOption.IGNORE_CASE,
        )
        for (match in throughPattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val millis = ruThroughMillis(match.groupValues[1], match.groupValues[2]?.toIntOrNull(), match.groupValues[3]) ?: continue
            val resolved = now.plusSeconds(millis / 1000)
            out += Anchor(match.range, resolved.toInstant().toEpochMilli(), hasTime = true, relative = true, through = true)
        }
        val nextWeek = Regex("""следующ(?:[а-яё]+)?$sp*(недел[юию]|месяц[ау]?)""", RegexOption.IGNORE_CASE)
        for (match in nextWeek.findAll(text)) {
            if (match.range overlaps protected) continue
            val base = if (match.groupValues[1].startsWith("месяц", true)) now.plusMonths(1) else now.plusWeeks(1)
            out += Anchor(match.range, base.toDayStartMillis(), relative = true)
        }
    }

    /** Millis for "через X"; unknown words return null and the phrase is skipped. */
    private fun ruThroughMillis(whole: String, count: Int?, unit: String?): Long? = when {
        whole.startsWith("полчаса", true) -> 30L * 60_000
        whole.startsWith("полтора", true) -> 90L * 60_000
        whole.startsWith("пару", true) -> 14L * 86_400_000
        whole.equals("час", true) -> 60L * 60_000
        count == null || unit == null -> null
        unit.startsWith("минут", true) -> count * 60_000L
        unit.startsWith("час", true) -> count * 3_600_000L
        unit.startsWith("дн", true) -> count * 86_400_000L
        unit.startsWith("недел", true) -> count * 7L * 86_400_000L
        unit.startsWith("месяц", true) -> count * 30L * 86_400_000L
        else -> null
    }

    private fun findEnRelative(text: String, now: ZonedDateTime, protected: List<IntRange>, out: MutableList<Anchor>) {
        val dayPattern = Regex(
            """(?:tonight|tomorrow(?:$sp+(?:morning|afternoon|evening|night))?|today|yesterday|day$sp+after$sp+tomorrow)""",
            RegexOption.IGNORE_CASE,
        )
        for (match in dayPattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val value = match.value.lowercase()
            val base = when {
                "day after tomorrow" in value -> now.plusDays(2)
                value.startsWith("tomorrow") -> now.plusDays(1)
                value.startsWith("yesterday") -> now.minusDays(1)
                else -> now
            }
            val hour = when {
                value.endsWith("morning") -> 9
                value.endsWith("afternoon") -> 14
                value.endsWith("evening") -> 18
                value.endsWith("night") || value == "tonight" -> 20
                else -> null
            }
            val resolved = dayMoment(base, hour)
            out += Anchor(match.range, resolved.toInstant().toEpochMilli(), hasTime = hour != null, relative = true)
        }
        val throughPattern = Regex(
            """in$sp+(a$sp+couple$sp+of$sp+|an?$sp+|\d{1,3}$sp+)(minute|hour|day|week|month)s?""",
            RegexOption.IGNORE_CASE,
        )
        for (match in throughPattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val multiplier = if (match.value.contains("couple", true)) 2L else 1L
            val minutes = when (match.groupValues[1].lowercase()) {
                "minute" -> 1L
                "hour" -> 60L
                "day" -> 1_440L
                "week" -> 10_080L
                "month" -> 43_200L
                else -> null
            } ?: continue
            val resolved = now.plusSeconds(minutes * multiplier * 60)
            out += Anchor(match.range, resolved.toInstant().toEpochMilli(), hasTime = true, relative = true, through = true)
        }
        val nextPattern = Regex("""(?:next|this)$sp+(week|month)\b""", RegexOption.IGNORE_CASE)
        for (match in nextPattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val base = if (match.groupValues[1].equals("month", true)) now.plusMonths(1) else now.plusWeeks(1)
            out += Anchor(match.range, base.toDayStartMillis(), relative = true)
        }
    }

    private fun findArRelative(text: String, now: ZonedDateTime, protected: List<IntRange>, out: MutableList<Anchor>) {
        val dayPattern = Regex("""(?:الليلة|اليوم|بعد$sp*غد|غداً?|أمس)""")
        for (match in dayPattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val base = when {
                match.value.startsWith("أمس") -> now.minusDays(1)
                match.value.startsWith("بعد") -> now.plusDays(2)
                match.value.startsWith("غد") -> now.plusDays(1)
                else -> now
            }
            val hour = if (match.value == "الليلة") 20 else null
            val resolved = dayMoment(base, hour)
            out += Anchor(match.range, resolved.toInstant().toEpochMilli(), hasTime = hour != null, relative = true)
        }
        val throughPattern = Regex(
            """بعد$sp+(ساعتين|ساعة|دقيقتين|دقيقة|يومين|يوم|أسبوعين|أسبوع|شهرين|شهر|(\d{1,3})$sp*(دقائق?|ساعات?|أيام|يوم|أسابيع|أسبوع|أشهر|شهر))"""
        )
        for (match in throughPattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val millis = arThroughMillis(match.groupValues[1], match.groupValues[2]?.toIntOrNull(), match.groupValues[3]) ?: continue
            val resolved = now.plusSeconds(millis / 1000)
            out += Anchor(match.range, resolved.toInstant().toEpochMilli(), hasTime = true, relative = true, through = true)
        }
        val nextPattern = Regex("""(?:الأسبوع|الشهر)$sp*(?:القادم|المقبل)""")
        for (match in nextPattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val base = if (match.value.startsWith("الشهر")) now.plusMonths(1) else now.plusWeeks(1)
            out += Anchor(match.range, base.toDayStartMillis(), relative = true)
        }
    }

    private fun arThroughMillis(whole: String, count: Int?, unit: String?): Long? = when {
        whole.startsWith("ساعتين") -> 2L * 3_600_000
        whole.startsWith("ساعة") -> 3_600_000L
        whole.startsWith("دقيقتين") -> 2L * 60_000
        whole.startsWith("دقيقة") -> 60_000L
        whole.startsWith("يومين") -> 2L * 86_400_000
        whole.startsWith("يوم") -> 86_400_000L
        whole.startsWith("أسبوعين") -> 14L * 86_400_000
        whole.startsWith("أسبوع") -> 7L * 86_400_000
        whole.startsWith("شهرين") -> 60L * 86_400_000
        whole.startsWith("شهر") -> 30L * 86_400_000
        count == null || unit == null -> null
        unit.startsWith("دقائ", true) || unit == "دقيقة" || unit == "دقائق" -> count * 60_000L
        unit.startsWith("ساع", true) -> count * 3_600_000L
        unit.startsWith("أيام") || unit == "يوم" -> count * 86_400_000L
        unit.startsWith("أسبوع") -> count * 7L * 86_400_000L
        unit.startsWith("أشهر") || unit == "شهر" -> count * 30L * 86_400_000L
        else -> null
    }

    // ---- clock times and intervals ----------------------------------------------------------

    private fun findIntervalsAndTimes(text: String, now: ZonedDateTime, protected: List<IntRange>, out: MutableList<Anchor>) {
        val timePattern = """(?:в|في|at)?$sp*(\d{1,2})[:.](\d{2})($sp*(?:$meridiemRu|$meridiemEn|ص|م))?"""
        val intervalRanges = mutableListOf<IntRange>()
        val intervalPattern = Regex(
            """(?<![\d:.])$sp*(?:с|от|from)?$sp*(\d{1,2}[:.]\d{2})$sp*(?:-|–|—|до$sp+|to$sp+|until$sp+|till$sp+)(\d{1,2}[:.]\d{2})(?![\d:.])""",
            RegexOption.IGNORE_CASE,
        )
        for (match in intervalPattern.findAll(text)) {
            if (match.range overlaps protected) continue
            val startHour = match.groupValues[1].substringBefore(':').substringBefore('.').toIntOrNull() ?: continue
            val startMinute = match.groupValues[1].takeLast(2).toIntOrNull() ?: continue
            val endHour = match.groupValues[2].substringBefore(':').substringBefore('.').toIntOrNull() ?: continue
            val endMinute = match.groupValues[2].takeLast(2).toIntOrNull() ?: continue
            if (startHour > 23 || endHour > 23 || startMinute > 59 || endMinute > 59) continue
            val start = now.with(LocalTime.of(startHour, startMinute))
            val end = now.with(LocalTime.of(endHour, endMinute))
                .let { if (!it.isAfter(start.plusMinutes(1))) it.plusHours(12) else it }
            intervalRanges += match.range
            out += Anchor(
                match.range, start.toInstant().toEpochMilli(), end.toInstant().toEpochMilli(),
                hasTime = true, relative = true, pureTime = true,
            )
        }
        // Standalone clock times ("в 9:30", "3:30 pm", "في ٧ م"), including bare "9:30".
        val timeRegex = Regex("""(?<![\d:.])$timePattern(?![\d:.])""", RegexOption.IGNORE_CASE)
        val bareHourRegex = Regex(
            """(?:в|at)$sp*(\d{1,2})$sp*((?:час(?:а|ов)?|(?:$meridiemRu)|(?:$meridiemEn)|ص|м))(?![а-яё])""",
            RegexOption.IGNORE_CASE,
        )
        for (match in timeRegex.findAll(text)) {
            if (match.range overlaps protected || match.range overlaps intervalRanges) continue
            val hour = match.groupValues[1].toIntOrNull() ?: continue
            val minute = match.groupValues[2].toIntOrNull() ?: continue
            if (hour > 23 || minute > 59) continue
            val resolvedHour = applyMeridiem(hour, match.groupValues[3])
            val resolved = now.with(LocalTime.of(resolvedHour, minute))
            out += Anchor(match.range, resolved.toInstant().toEpochMilli(), hasTime = true, relative = true, pureTime = true)
        }
        for (match in bareHourRegex.findAll(text)) {
            if (match.range overlaps protected || match.range overlaps intervalRanges) continue
            val hour = match.groupValues[1].toIntOrNull() ?: continue
            val resolvedHour = applyMeridiem(hour, match.groupValues[2])
            if (resolvedHour !in 0..23) continue
            val resolved = now.with(LocalTime.of(resolvedHour, 0))
            out += Anchor(match.range, resolved.toInstant().toEpochMilli(), hasTime = true, relative = true, pureTime = true)
        }
    }

    /** Russian/English/Arabic meridiem words fold a 1..12 clock reading into the right half-day. */
    private fun applyMeridiem(hour: Int, meridiem: String): Int {
        val m = meridiem.lowercase().replace('ё', 'е').trim()
        if (m.isEmpty()) return hour
        return when {
            m == "утра" || m == "утром" || m.startsWith("a") -> if (hour == 12) 0 else hour
            m == "дня" || m == "днем" || m == "вечера" || m == "вечером" || m.startsWith("p") || m == "м" ->
                if (hour < 12) hour + 12 else hour
            m == "ночи" || m == "ночью" -> when {
                hour == 12 -> 0
                hour in 1..5 -> hour
                else -> hour + 12
            }
            else -> hour
        }
    }

    // ---- merging ---------------------------------------------------------------------------

    /**
     * A date and a clock time close together name one moment: "5 декабря в 15:00", "at 3pm on May 5".
     * The time anchor folds into the date anchor; a sentence break between them blocks the merge.
     */
    private fun mergeTimesIntoDates(anchors: MutableList<Anchor>, normalized: String, now: ZonedDateTime) {
        val zone = now.zone
        fun localMoment(millis: Long): ZonedDateTime = Instant.ofEpochMilli(millis).atZone(zone)
        val times = anchors.filter { it.hasTime && it.pureTime && !it.through }
        val consumed = mutableSetOf<Anchor>()
        for (date in anchors) {
            if (date.hasTime || date.through) continue
            val partner = times.filter { time ->
                time !in consumed && lineOf(normalized, time.range.first) == lineOf(normalized, date.range.first) &&
                    gapBetween(date.range, time.range) in 1..60
            }.filter { time ->
                val between = normalized.substring(
                    minOf(date.range.last, time.range.first),
                    maxOf(date.range.first, time.range.last),
                )
                between.none { it == '.' || it == '!' || it == '?' || it == '…' }
            }.minByOrNull { gapBetween(date.range, it.range) } ?: continue
            consumed += partner
            val day = localMoment(date.epochMillis).toLocalDate()
            // Rebase the moment (and an interval end) onto the date's own day.
            val startTime = localMoment(partner.epochMillis).toLocalTime()
            val endOffset = partner.endEpochMillis?.let { end ->
                java.time.Duration.between(
                    localMoment(partner.epochMillis).toLocalDateTime(),
                    localMoment(end).toLocalDateTime(),
                )
            }
            date.epochMillis = day.atTime(startTime).atZone(zone).toInstant().toEpochMilli()
            date.endEpochMillis = endOffset?.let { day.atTime(startTime).plus(it).atZone(zone).toInstant().toEpochMilli() }
            date.hasTime = true
            date.range = minOf(date.range.first, partner.range.first)..maxOf(date.range.last, partner.range.last)
        }
        anchors.removeAll(consumed)
    }

    private fun lineOf(text: String, offset: Int): Int {
        var line = 0
        for (index in 0 until offset.coerceAtMost(text.length)) if (text[index] == '\n') line++
        return line
    }

    private fun gapBetween(first: IntRange, second: IntRange): Int = when {
        second.first >= first.last -> second.first - first.last
        first.first >= second.last -> first.first - second.last
        else -> 0
    }

    // ---- helpers ---------------------------------------------------------------------------

    private fun ZonedDateTime.toDayStartMillis(): Long = with(LocalTime.MIN).toInstant().toEpochMilli()

    private fun ZonedDateTime.with(date: LocalDate): ZonedDateTime = withYear(date.year)
        .withMonth(date.monthValue)
        .withDayOfMonth(date.dayOfMonth)

    private infix fun IntRange.overlaps(other: List<IntRange>): Boolean =
        other.any { first <= it.last && it.first <= last }
}

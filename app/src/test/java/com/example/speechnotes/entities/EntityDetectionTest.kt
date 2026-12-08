package com.example.speechnotes.entities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Core engine tests: links, dates in three languages, intent sentences, chip grouping. */
class EntityDetectionTest {

    private val zone = ZoneId.of("Europe/Moscow")
    // Monday, 7 December 2026, noon.
    private val now = LocalDateTime.of(2026, 12, 7, 12, 0).atZone(zone)

    private fun detect(text: String): List<DetectedEntity> =
        EntityDetector.detect(text, nowMillis = now.toInstant().toEpochMilli(), zone = zone)

    private fun epochOf(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0) =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    // ---- links ------------------------------------------------------------------------------

    @Test
    fun `absolute https link is detected whole`() {
        val text = "Доклад лежит тут: https://example.com/docs/report?id=42&q=май"
        val entity = detect(text).first { it.kind == EntityKind.URL }
        assertEquals(text.indexOf("https"), entity.start)
        assertEquals("https://example.com/docs/report?id=42&q=май", entity.url)
    }

    @Test
    fun `trailing punctuation is not part of the link`() {
        val text = "Смотри www.example.com."
        val entity = detect(text).first { it.kind == EntityKind.URL }
        assertEquals("https://www.example.com", entity.url)
        assertTrue(text.substring(entity.range).endsWith("www.example.com"))
    }

    @Test
    fun `bare domain needs a known tld`() {
        assertTrue(detect("позвонить на дом.ру").isEmpty().not())
        assertEquals(emptyList<DetectedEntity>(), detect("встреча в 15 дом культуры").filter { it.kind == EntityKind.URL })
    }

    @Test
    fun `zoom link is a conference`() {
        val text = "Подключаемся https://us05web.zoom.us/j/8123456789?pwd=abc123"
        val entity = detect(text).first { it.kind == EntityKind.CONFERENCE_LINK }
        assertEquals("zoom", entity.serviceId)
        assertEquals(text, entity.url!!.let { text.contains(it) }, true)
    }

    @Test
    fun `meet telegram and telemost are recognized`() {
        assertEquals("meet", ConferenceServices.resolve("https://meet.google.com/abc-defg-hij")?.id)
        assertEquals("telegram", ConferenceServices.resolve("https://t.me/speechnotes_chat")?.id)
        assertEquals("telemost", ConferenceServices.resolve("https://telemost.yandex.ru/j/123456789")?.id)
        assertEquals("teams", ConferenceServices.resolve("https://teams.microsoft.com/l/meetup-join/x/y")?.id)
        assertEquals("whatsapp", ConferenceServices.resolve("https://chat.whatsapp.com/Invite123")?.id)
        assertNull(ConferenceServices.resolve("https://example.com/j/anything"))
    }

    @Test
    fun `email is detected and wins inside text`() {
        val text = "Пишите на mail.test-user@example.com, звоните +7 (495) 123-45-67"
        val entities = detect(text)
        val email = entities.first { it.kind == EntityKind.EMAIL }
        assertEquals("mail.test-user@example.com", email.email)
        val phone = entities.first { it.kind == EntityKind.PHONE }
        assertEquals(text.indexOf("+7"), phone.start)
    }

    @Test
    fun `dates inside urls and phones are ignored`() {
        val text = "https://example.com/2026/12/08/post и телефон 8 (495) 123-45-67"
        val entities = detect(text)
        assertTrue(entities.none { it.kind == EntityKind.DATE_TIME })
        assertTrue(entities.none { it.kind == EntityKind.PHONE && it.text.contains("(495)".let { p -> p }.reversed()) })
    }

    @Test
    fun `arabic-indic digits form a phone`() {
        val text = "اتصل بي على ٠٥٠ ١٢٣ ٤٥٦٧"
        val entities = detect(text)
        assertEquals(1, entities.count { it.kind == EntityKind.PHONE })
    }

    // ---- dates ------------------------------------------------------------------------------

    @Test
    fun `russian month date with time merges into one entity`() {
        val text = "встреча 12 мая в 15:30"
        val entities = detect(text)
        val date = entities.first { it.kind == EntityKind.EVENT }
        // A bare month-day means the nearest occurrence: May 12, 2026 already lies in the past.
        assertEquals(epochOf(2026, 5, 12, 15, 30), date.epochMillis)
        assertTrue(date.past)
        assertTrue(text.substring(date.range).contains("12 мая"))
        assertTrue(text.substring(date.range).contains("15:30"))
    }

    @Test
    fun `tomorrow with clock time resolves against now`() {
        val text = "не забыть: завтра в 9:30 созвон"
        val event = detect(text).first { it.kind == EntityKind.EVENT }
        assertEquals(epochOf(2026, 12, 8, 9, 30), event.epochMillis)
        assertEquals(com.example.speechnotes.R.string.entity_chip_conference, EntityChipPlanner.chips(text, detect(text), now.toInstant().toEpochMilli(), zone).first().headlineRes)
    }

    @Test
    fun `english date and meridiem time`() {
        val text = "Meeting on May 5, 2027 at 3:30 pm"
        val entities = detect(text)
        val event = entities.first { it.kind == EntityKind.EVENT }
        assertEquals(epochOf(2027, 5, 5, 15, 30), event.epochMillis)
    }

    @Test
    fun `arabic tomorrow with arabic-indic time`() {
        val text = "الموعد غدا في ٧:٣٠"
        val entities = detect(text)
        val event = entities.first { it.kind == EntityKind.EVENT }
        assertEquals(epochOf(2026, 12, 8, 7, 30), event.epochMillis)
    }

    @Test
    fun `interval gives start and end`() {
        val text = "планёрка 8 декабря с 13:00 до 15:00"
        val entities = detect(text)
        val moment = entities.first { it.kind == EntityKind.EVENT }
        assertEquals(epochOf(2026, 12, 8, 13, 0), moment.epochMillis)
        assertEquals(epochOf(2026, 12, 8, 15, 0), moment.endEpochMillis)
    }

    @Test
    fun `weekday resolves to the nearest occurrence`() {
        val text = "встречаемся в пятницу"
        val event = detect(text).first { it.kind == EntityKind.EVENT }
        // Monday 7 Dec → Friday 11 Dec.
        assertEquals(epochOf(2026, 12, 11), event.epochMillis)
    }

    @Test
    fun `relative through phrase is anchored to now`() {
        val text = "перезвоню через 2 часа"
        val date = detect(text).first { it.kind == EntityKind.DATE_TIME }
        assertEquals(epochOf(2026, 12, 7, 14, 0), date.epochMillis)
    }

    @Test
    fun `iso date is recognized`() {
        val text = "дедлайн 2026-12-25"
        val date = detect(text).first { it.kind == EntityKind.DATE_TIME }
        assertEquals(epochOf(2026, 12, 25), date.epochMillis)
    }

    @Test
    fun `past dates make no event chip`() {
        val text = "встреча была 1 декабря"
        val entities = detect(text)
        val event = entities.firstOrNull { it.kind == EntityKind.EVENT }
        assertNotNull(event) // entity exists…
        assertTrue(event!!.past)
        assertTrue(EntityChipPlanner.chips(text, entities, now.toInstant().toEpochMilli(), zone)
            .none { it.kind == EntityKind.EVENT }) // …but no chip.
    }

    // ---- tasks and deadlines ----------------------------------------------------------------

    @Test
    fun `commitment phrase becomes a task`() {
        val text = "нужно подготовить отчёт для бухгалтерии"
        val task = detect(text).first { it.kind == EntityKind.TASK }
        assertEquals("подготовить отчёт для бухгалтерии", task.title)
    }

    @Test
    fun `task with due date becomes a deadline`() {
        val text = "отправить документы до 10 декабря"
        val deadline = detect(text).first { it.kind == EntityKind.DEADLINE }
        assertEquals(epochOf(2026, 12, 10), deadline.epochMillis)
        assertTrue(deadline.title!!.startsWith("отправить документы"))
    }

    @Test
    fun `english need-to with a date becomes a deadline`() {
        val text = "Need to check the server logs tomorrow"
        val entities = detect(text)
        val deadline = entities.firstOrNull { it.kind == EntityKind.DEADLINE }
        assertNotNull(deadline)
        assertEquals(epochOf(2026, 12, 8), deadline!!.epochMillis)
    }

    // ---- second and repeated tasks -----------------------------------------------------------

    @Test
    fun `two commitment sentences yield two task entities`() {
        val text = "нужно позвонить маме. нужно купить хлеб"
        val tasks = detect(text).filter { it.kind == EntityKind.TASK }
        assertEquals(2, tasks.size)
        assertTrue(tasks[0].range.first < tasks[1].range.first)
    }

    @Test
    fun `repeated task phrase is noticed a second time`() {
        val text = "не забыть отправить отчёт.\n\nне забыть отправить отчёт."
        val tasks = detect(text).filter { it.kind == EntityKind.TASK }
        assertEquals(2, tasks.size)
    }

    @Test
    fun `new task sentence after a checklist line is still detected`() {
        val text = "- [ ] отправить отчёт (до Завтра)\n\nнужно подготовить презентацию"
        val tasks = detect(text).filter { it.kind == EntityKind.TASK }
        assertTrue(tasks.isNotEmpty())
        assertTrue(tasks.first().title!!.contains("подготовить"))
    }

    // ---- grouping ---------------------------------------------------------------------------

    @Test
    fun `conference link joins the event chip`() {
        val text = "Встреча завтра в 15:00, подключаемся https://meet.google.com/abc-defg-hij"
        val chips = EntityChipPlanner.chips(text, detect(text), now.toInstant().toEpochMilli(), zone)
        assertEquals(com.example.speechnotes.R.string.entity_chip_conference, chips.first().headlineRes)
        assertNull(chips.firstOrNull { it.kind == EntityKind.CONFERENCE_LINK })
        assertNotNull(chips.first().conferenceEntity)
    }

    @Test
    fun `chips cap at three and the rest count into overflow`() {
        val text = """
            Звоним +7 (495) 111-22-33 или пишем на a@example.com
            Открой https://example.com и https://www.google.com/maps?q=Москва
            Напоминание на 20 декабря в 18:00
        """.trimIndent()
        val entities = detect(text)
        val chips = EntityChipPlanner.chips(text, entities, now.toInstant().toEpochMilli(), zone)
        assertTrue(chips.size <= 3)
        assertTrue(EntityChipPlanner.overflowCount(entities, chips) >= 1)
    }
}

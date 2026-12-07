package com.example.speechnotes.entities

/**
 * Registry of conferencing and messenger services recognized by host and path — never by substring.
 * The list is open: any correct HTTPS link still resolves through [ConferenceServices.resolve]
 * returning null and is treated as a plain URL.
 */
data class ConferenceService(
    val id: String,
    val name: String,
    /** Host suffixes ("zoom.us" matches "us02web.zoom.us"). Lowercase, no scheme. */
    val hostSuffixes: List<String>,
    /** Path patterns a link must satisfy in addition to the host; empty means any path. */
    val pathPatterns: List<Regex> = emptyList(),
)

object ConferenceServices {
    val ALL: List<ConferenceService> = listOf(
        ConferenceService(
            id = "zoom",
            name = "Zoom",
            hostSuffixes = listOf("zoom.us", "zoom.com", "zoom.com.cn"),
            pathPatterns = listOf(Regex("""/(\S*/)?(j|my|wc|postAttendee)/""")),
        ),
        ConferenceService(
            id = "meet",
            name = "Google Meet",
            hostSuffixes = listOf("meet.google.com"),
        ),
        ConferenceService(
            id = "teams",
            name = "Microsoft Teams",
            hostSuffixes = listOf("teams.microsoft.com", "teams.live.com"),
            pathPatterns = listOf(Regex("""/(l/meetup-join|meet)/""")),
        ),
        ConferenceService(
            id = "telemost",
            name = "Яндекс Телемост",
            hostSuffixes = listOf("telemost.yandex.ru"),
        ),
        ConferenceService(
            id = "kontur-talk",
            name = "Контур.Толк",
            hostSuffixes = listOf("kontur.talk", "talk.kontur.ru"),
            pathPatterns = listOf(Regex("""/.""")),
        ),
        ConferenceService(
            id = "webex",
            name = "Cisco Webex",
            hostSuffixes = listOf("webex.com"),
            pathPatterns = listOf(Regex("""/meet/"""), Regex("""/j\.php""")),
        ),
        ConferenceService(
            id = "mts-link",
            name = "МТС Линк",
            hostSuffixes = listOf("mts-link.ru", "islink.mts.ru", "link.mts.ru"),
            pathPatterns = listOf(Regex("""/.""")),
        ),
        ConferenceService(
            id = "telegram",
            name = "Telegram",
            hostSuffixes = listOf("t.me", "telegram.me", "telegram.dog"),
            pathPatterns = listOf(Regex("""^/(s/)?\S""")),
        ),
        ConferenceService(
            id = "whatsapp",
            name = "WhatsApp",
            hostSuffixes = listOf("wa.me", "chat.whatsapp.com", "whatsapp.com"),
            pathPatterns = listOf(Regex("""/(chat/\S|group/\S|invite/\S|\S+)""")),
        ),
    )

    private val byId = ALL.associateBy { it.id }

    fun byId(id: String?): ConferenceService? = id?.let(byId::get)

    /**
     * Resolves a full URL to a known service. The URL itself is never rewritten: the original
     * form, including conference parameters and passwords, is what gets opened later. Parsing is
     * deliberately string-based so the engine stays testable on the JVM.
     */
    fun resolve(url: String): ConferenceService? {
        val match = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://([^/?#]*)([^#]*)""").find(url) ?: return null
        val scheme = url.substringBefore("://").lowercase()
        if (scheme !in setOf("http", "https")) return null
        val authority = match.groupValues[1]
        val host = authority.substringBefore(':').let { if (it.contains('@')) it.substringAfterLast('@') else it }.lowercase()
        if (host.isEmpty()) return null
        val path = match.groupValues[2].ifEmpty { "/" }
        return ALL.firstOrNull { service ->
            service.hostSuffixes.any { host == it || host.endsWith(".$it") } &&
                (service.pathPatterns.isEmpty() || service.pathPatterns.any { it.containsMatchIn(path) })
        }
    }
}

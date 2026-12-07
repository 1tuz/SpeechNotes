package com.example.speechnotes.entities

/**
 * Lightweight regex scanners for links, mail, phones and addresses. Everything here runs on plain
 * strings and returns raw ranges; [EntityDetector] turns them into entities and settles overlaps.
 */
internal object ContactScanner {

    // Curated TLD list: bare-domain detection stays conservative on purpose, so prose like
    // "встретимся в 15:00 по дому.ру" never becomes a link.
    private val COMMON_TLDS = setOf(
        "com", "org", "net", "edu", "gov", "info", "biz", "name", "pro", "me", "io", "dev", "app",
        "ru", "su", "рф", "москва", "moscow", "by", "ua", "kz", "uz", "am", "ge", "md", "tj", "kg",
        "uk", "de", "fr", "es", "it", "pl", "cz", "sk", "pt", "nl", "be", "at", "ch", "se", "no",
        "fi", "dk", "ie", "eu", "gr", "ro", "hu", "bg", "hr", "tr", "il", "ae", "sa", "eg", "ma",
        "co", "tv", "fm", "ai", "cloud", "site", "online", "store", "tech", "media", "news", "blog",
        "link", "page", "one", "space", "website", "xyz", "top", "club", "live", "life", "world",
        "us", "ca", "au", "nz", "jp", "cn", "in", "br", "mx", "za", "travel", "mobi", "tel", "jobs",
    )

    private const val URL_BLOCKED_BEFORE = "\\w" // keeps "abc.https://x" and identifiers whole

    private val absoluteUrlPattern = Regex(
        """(?<!$URL_BLOCKED_BEFORE)(https?://)[^\s<>"'«»\p{Cntrl}]+""",
        RegexOption.IGNORE_CASE,
    )
    private val wwwUrlPattern = Regex(
        """(?<![\w@.])(www\.)[a-z0-9-]+(\.[a-z0-9-]+)*\.[a-zа-яё]{2,24}(?::\d{2,5})?(/[^\s<>"'«»\p{Cntrl}]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val bareDomainPattern = Regex(
        """(?<![\w@.:/-])[a-z0-9][a-z0-9-]*(\.[a-z0-9-]+)+(?![\w-])""",
        RegexOption.IGNORE_CASE,
    )
    private val markdownLinkPattern = Regex("""\[([^\]\n]+)]\(([^)\s]+)(?:\s+[^)]*)?\)""")
    private val emailPattern = Regex(
        """(?<![\w.+-])[a-z0-9][a-z0-9._%+-]{0,63}[a-z0-9._%+-]?@[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+""",
        RegexOption.IGNORE_CASE,
    )
    private val phonePattern = Regex(
        """(?<![\w:+])\+?\d{1,3}[ \u00A0-]?(?:\([ \u00A0]?\d{1,4}[ \u00A0]?\)|\d{1,4})[ \u00A0-]?(?:\d[ \u00A0-]?){4,9}\d""",
    )
    private val ruStreetPattern = Regex(
        """(?<![\wа-яё])(?:ул\.?|улиц[ауые]|проспект|пр-кт|пр-т|пр\.?|шоссе|ш\.?|бульвар|б-р|набережная|наб\.?|переулок|пер\.?|площадь|пл\.?)\s+[A-Za-zА-Яа-яЁё0-9][\wа-яёЁ.\- ]{1,60}?[,.]?[ \u00A0]?(?:д\.?\s?\d+[а-яё]?|дом\s?\d+[а-яё]?|№\s?\d+[а-яё]?|\d{1,4}\s?(?:к|к\.|стр)\.?\d*)?(?=[,.:;)\n\s]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val latinStreetPattern = Regex(
        """(?<![\wA-Z])\d{1,5}\s+[A-Z][\w.'-]*(?:\s+[A-Z][\w.'-]*){0,3}\s(?:street|st\.?|avenue|ave\.?|road|rd\.?|boulevard|blvd\.?|lane|ln\.?|drive|dr\.?|court|ct\.?|square|sq\.?|way|terrace|plaza|circle)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val coordsPattern = Regex(
        """(?<![\w.\d-])\d{1,2}\.\d{3,}\s*,\s*\d{1,3}\.\d{3,}(?![\w.])""",
    )

    /** A URL candidate; [markdown] marks links that came from `[label](url)` parens. */
    internal data class LinkMatch(val range: IntRange, val url: String, val markdown: Boolean)

    internal fun findLinks(text: String): List<LinkMatch> {
        val links = mutableListOf<LinkMatch>()
        for (match in markdownLinkPattern.findAll(text)) {
            val url = match.groupValues[2].normalizeUrl()
            if (isUrlLike(url)) links += LinkMatch(match.groups[2]!!.range, url, markdown = true)
        }
        for (match in absoluteUrlPattern.findAll(text)) {
            if (insideExisting(text, match.range, links)) continue
            links += LinkMatch(match.range, match.value.trimUrl().normalizeUrl(), markdown = false)
        }
        for (match in wwwUrlPattern.findAll(text)) {
            if (insideExisting(text, match.range, links)) continue
            val trimmed = match.value.trimUrl()
            if (isUrlLike(trimmed)) links += LinkMatch(match.range, trimmed.normalizeUrl(), markdown = false)
        }
        for (match in bareDomainPattern.findAll(text)) {
            if (insideExisting(text, match.range, links)) continue
            val value = match.value.trimUrl()
            val tld = value.substringAfterLast('.', "").lowercase()
            if (tld !in COMMON_TLDS) continue
            if (!isUrlLike(value)) continue
            // A bare domain counts only at a phrase boundary: "звоните по номеру" must not match.
            links += LinkMatch(match.range, "https://${value.normalizeUrl()}", markdown = false)
        }
        return links
    }

    internal fun findEmails(text: String): List<IntRange> =
        emailPattern.findAll(text).map { it.range }.filter { isEmailLike(text.substring(it)) }.toList()

    internal fun findPhones(text: String, protectedRanges: List<IntRange>): List<IntRange> =
        phonePattern.findAll(text)
            .map { it.range }
            .filter { range -> range.digitCount(text) in 7..15 && protectedRanges.none { range.overlaps(it) } }
            .filter { isPhoneLike(text.substring(it)) }
            .toList()

    internal fun findAddresses(text: String, protectedRanges: List<IntRange>): List<IntRange> =
        (coordsPattern.findAll(text).map { it.range } +
            ruStreetPattern.findAll(text).map { it.range } +
            latinStreetPattern.findAll(text).map { it.range })
            .filter { range -> protectedRanges.none { range.overlaps(it) } }
            .distinct()
            .toList()

    private fun insideExisting(text: String, range: IntRange, links: List<LinkMatch>) =
        links.any { range.overlaps(it.range) || text.substring(range).contains(it.url, ignoreCase = true) }

    private fun IntRange.overlaps(other: IntRange): Boolean = first <= other.last && other.first <= last

    /** Offsets are 1:1, so substitutions never move detection ranges. */
    internal fun normalizeDigits(text: String): String = buildString(text.length) {
        for (ch in text) append(when (ch) {
            in '\u0660'..'\u0669' -> '0' + (ch - '\u0660')
            in '\u06F0'..'\u06F9' -> '0' + (ch - '\u06F0')
            else -> ch
        })
    }

    private fun String.trimUrl(): String {
        var value = this
        while (value.isNotEmpty() && value.last() in ",.;:!?)]}»\"'") value = value.dropLast(1)
        return value
    }

    private fun String.normalizeUrl(): String {
        val schemeless = startsWith("http://", true) || startsWith("https://", true)
        return if (schemeless) this else "https://$this"
    }

    private val hostShape = Regex("""^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$""")

    /** Host-only validation over a schemeless value; [url] gets a scheme when missing. */
    private fun isUrlLike(url: String): Boolean {
        if (url.length !in 4..2048) return false
        if (url.contains("..")) return false
        val withScheme = if (url.startsWith("http://", true) || url.startsWith("https://", true)) url else "https://$url"
        val host = runCatching { java.net.URI(withScheme) }.getOrNull()?.host ?: return false
        if (!hostShape.matches(host)) return false
        val tld = host.substringAfterLast('.', "")
        return tld.length in 2..24 && tld.none { it.isDigit() }
    }

    private fun isEmailLike(value: String): Boolean {
        if (value.length !in 6..254) return false
        val domain = value.substringAfter('@', "")
        val tld = domain.substringAfterLast('.', "")
        return domain.contains('.') && tld.length in 2..24 && tld.none { it.isDigit() }
    }

    /**
     * Phone-shaped strings are everywhere (times "13:00-15:00", ISO dates, model numbers), so the
     * candidates are re-validated against the separators they actually contain.
     */
    private fun isPhoneLike(value: String): Boolean {
        if (value.contains(':')) return false
        val digitsOnly = value.filter { it.isDigit() }
        // "12.05.2026" and friends: pure dot separators without a plus or brackets are dates, not phones.
        val hasRealSeparator = value.any { it == '-' || it == '(' || it == ')' || it == '+' || it == ' ' || it == '\u00A0' }
        if (!hasRealSeparator) return false
        // A leading 8/+/1-3 digit country code guards against accidental snippets of longer numbers.
        val plausible = value.startsWith('+') ||
            value.startsWith('8') ||
            value.startsWith('7') ||
            Regex("""^\d{1,3}[ (\u00A0]""").containsMatchIn(value)
        return plausible && digitsOnly.length in 7..15
    }

    private fun IntRange.digitCount(text: String): Int = count { text[it].isDigit() }
}

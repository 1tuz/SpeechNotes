package com.example.speechnotes.speech.languages

/**
 * Stabilizes raw language evidence into one [SpeechLanguageStatus] per recognition session.
 *
 * The tinyasr recognizer emits a "language" event on every hypothesis switch, including single
 * foreign words and names inside otherwise same-language speech (see the probe README), so events
 * alone never move the UI. The evidence ranks like this:
 *
 * - [lidVerdict] — the dedicated tinylid classifier over a window of voiced audio; confident
 *   verdicts confirm immediately.
 * - [segmentDecoded] — the decoder's own session language polled at a finalized segment
 *   (tinyasr_session_lang). The first one confirms (there was nothing shown before); a switch
 *   away from the confirmed language needs agreement with a recognizer event or a second
 *   consecutive segment in the new language.
 * - [decoderLanguageEvent] and [unverifiedLanguage] — weak evidence; they only nominate a
 *   candidate that the stronger sources confirm. Candidates expire, so a stale nomination can
 *   not confirm against later contradicting evidence.
 *
 * Pure and single-threaded: engines call it from their worker thread and report [status] changes
 * to the UI themselves.
 */
class SpeechLanguageTracker(private val nowMillis: () -> Long = System::currentTimeMillis) {

    var status: SpeechLanguageStatus = SpeechLanguageStatus.WaitingForSpeech
        private set

    private var confirmed: String? = null
    private var pendingTag: String? = null
    private var pendingAt = 0L
    private var pendingVotes = 0
    private var speechActive = false

    /** Speech began. One allowed language locks the decoder: that is configuration fact, not a guess. */
    fun speechStarted(fixedLanguage: String?) {
        if (speechActive) return
        speechActive = true
        if (fixedLanguage != null) confirm(normalize(fixedLanguage))
        else if (status == SpeechLanguageStatus.WaitingForSpeech) status = SpeechLanguageStatus.Detecting
    }

    fun speechEnded() {
        speechActive = false
    }

    /** Verdict of the dedicated tinylid classifier over voiced audio. */
    fun lidVerdict(tag: String, confidencePercent: Int) {
        if (confidencePercent < MIN_LID_CONFIDENCE) return
        confirm(normalize(tag))
    }

    /** A recognizer hypothesis switch (tinyasr "language" event); never confirms alone. */
    fun decoderLanguageEvent(tag: String) {
        nominate(normalize(tag))
    }

    /** A detection from an untrusted source (unknown or low confidence); repeats confirm it. */
    fun unverifiedLanguage(tag: String) {
        val tag0 = normalize(tag)
        if (tag0 == confirmed) {
            clearPending()
            return
        }
        val repeatsFreshNomination = pendingTag == tag0 && !pendingExpired()
        if (repeatsFreshNomination && pendingVotes + 1 >= UNVERIFIED_VOTES_TO_CONFIRM) confirm(tag0)
        else nominate(tag0)
    }

    /** The language the decoder actually used for a finalized segment (tinyasr_session_lang). */
    fun segmentDecoded(tag: String) {
        val tag0 = normalize(tag)
        if (tag0 == confirmed) {
            clearPending()
            return
        }
        val agreesWithFreshNomination = pendingTag == tag0 && !pendingExpired()
        if (confirmed == null || agreesWithFreshNomination) confirm(tag0)
        else nominate(tag0)
    }

    /** No reliable detection source exists for this session; show the neutral auto state. */
    fun evidenceUnavailable() {
        if (status == SpeechLanguageStatus.Detecting) status = SpeechLanguageStatus.Auto
    }

    /** New recognition session: everything starts over. */
    fun reset() {
        confirmed = null
        clearPending()
        speechActive = false
        status = SpeechLanguageStatus.WaitingForSpeech
    }

    /** Nominates a candidate language; the stronger evidence sources do the confirming. */
    private fun nominate(tag: String) {
        if (tag == confirmed) {
            clearPending()
            return
        }
        if (pendingTag == tag && !pendingExpired()) {
            pendingVotes += 1
            pendingAt = nowMillis()
        } else {
            pendingTag = tag
            pendingAt = nowMillis()
            pendingVotes = 1
        }
    }

    private fun pendingExpired(): Boolean =
        pendingTag != null && nowMillis() - pendingAt > PENDING_TTL_MILLIS

    private fun confirm(tag: String) {
        clearPending()
        if (confirmed == tag) return
        confirmed = tag
        status = SpeechLanguageStatus.Detected(tag)
    }

    private fun clearPending() {
        pendingTag = null
        pendingVotes = 0
        pendingAt = 0L
    }

    private fun normalize(tag: String): String =
        tag.trim().lowercase().substringBefore('-').substringBefore('_')

    private companion object {
        /** Matches TinylidLanguageSelector: below this the tinylid verdict is not trusted. */
        const val MIN_LID_CONFIDENCE = 60

        /** Weak evidence older than this can not agree with anything anymore. */
        const val PENDING_TTL_MILLIS = 10_000L

        /** Unverified detections confirm after this many repeats. */
        const val UNVERIFIED_VOTES_TO_CONFIRM = 2
    }
}

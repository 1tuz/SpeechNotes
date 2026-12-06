package com.example.speechnotes.speech.languages

/**
 * UI-facing language state of a live recognition. The whitelist (what the user allowed) and the
 * configured start language are settings and never surface here — the status line reports only
 * what the speech pipeline actually established.
 */
sealed interface SpeechLanguageStatus {
    /** Recording is live, no speech has been heard yet. */
    data object WaitingForSpeech : SpeechLanguageStatus

    /** Speech is underway; no reliable verdict has arrived yet. */
    data object Detecting : SpeechLanguageStatus

    /** The pipeline confirmed this language from actual recognition evidence. */
    data class Detected(val tag: String) : SpeechLanguageStatus

    /** No reliable detection source is available; the recognizer runs in its auto mode. */
    data object Auto : SpeechLanguageStatus
}

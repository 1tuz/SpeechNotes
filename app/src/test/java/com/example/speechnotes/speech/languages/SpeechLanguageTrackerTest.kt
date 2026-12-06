package com.example.speechnotes.speech.languages

import com.example.speechnotes.speech.languages.SpeechLanguageStatus.Auto
import com.example.speechnotes.speech.languages.SpeechLanguageStatus.Detected
import com.example.speechnotes.speech.languages.SpeechLanguageStatus.Detecting
import com.example.speechnotes.speech.languages.SpeechLanguageStatus.WaitingForSpeech
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechLanguageTrackerTest {
    private var now = 0L
    private val tracker = SpeechLanguageTracker { now }

    @Test
    fun startsWaitingAndTurnsDetectingWhenSpeechBegins() {
        assertEquals(WaitingForSpeech, tracker.status)
        tracker.speechStarted(fixedLanguage = null)
        assertEquals(Detecting, tracker.status)
    }

    @Test
    fun singleAllowedLanguageIsFactFromTheStart() {
        tracker.speechStarted(fixedLanguage = "ru")
        assertEquals(Detected("ru"), tracker.status)
    }

    @Test
    fun confidentLidVerdictConfirmsImmediately() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.lidVerdict("ru", 84)
        assertEquals(Detected("ru"), tracker.status)
    }

    @Test
    fun lowConfidenceLidVerdictIsIgnored() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.lidVerdict("ru", 40)
        assertEquals(Detecting, tracker.status)
    }

    @Test
    fun decoderEventAloneNeverConfirms() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.decoderLanguageEvent("en")
        tracker.decoderLanguageEvent("en")
        assertEquals(Detecting, tracker.status)
    }

    @Test
    fun firstFinalizedSegmentConfirmsItsLanguage() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.segmentDecoded("ru")
        assertEquals(Detected("ru"), tracker.status)
    }

    @Test
    fun switchEventAgreeingWithSegmentConfirmsAtOnce() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.segmentDecoded("ru")
        tracker.decoderLanguageEvent("en")
        tracker.segmentDecoded("en")
        assertEquals(Detected("en"), tracker.status)
    }

    @Test
    fun loneForeignWordInsideRussianDoesNotMoveTheLine() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.segmentDecoded("ru")
        // A "hello" mid-sentence: the recognizer flips its hypothesis, the segment stays Russian.
        tracker.decoderLanguageEvent("en")
        tracker.segmentDecoded("ru")
        assertEquals(Detected("ru"), tracker.status)
    }

    @Test
    fun sustainedSwitchConfirmsOnTheSecondSegment() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.segmentDecoded("ru")
        tracker.segmentDecoded("en")
        // One segment in another language may be a foreign phrase inside Russian speech.
        assertEquals(Detected("ru"), tracker.status)
        tracker.segmentDecoded("en")
        assertEquals(Detected("en"), tracker.status)
    }

    @Test
    fun staleNominationCanNotConfirm() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.segmentDecoded("ru")
        tracker.decoderLanguageEvent("en")
        now += 11_000
        tracker.segmentDecoded("ru")
        assertEquals(Detected("ru"), tracker.status)
        tracker.segmentDecoded("ru")
        // The expired "en" nomination is gone; the repeated "ru" segments keep the language.
        assertEquals(Detected("ru"), tracker.status)
    }

    @Test
    fun unverifiedDetectionsConfirmAfterRepeating() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.unverifiedLanguage("en-US")
        assertEquals(Detecting, tracker.status)
        tracker.unverifiedLanguage("en")
        assertEquals(Detected("en"), tracker.status)
    }

    @Test
    fun staleUnverifiedDetectionsDoNotConfirm() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.unverifiedLanguage("en-US")
        now += 11_000
        tracker.unverifiedLanguage("en")
        assertEquals(Detecting, tracker.status)
    }

    @Test
    fun evidenceUnavailableShowsNeutralAuto() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.evidenceUnavailable()
        assertEquals(Auto, tracker.status)
    }

    @Test
    fun evidenceUnavailableDoesNotOverrideConfirmedLanguage() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.segmentDecoded("ru")
        tracker.evidenceUnavailable()
        assertEquals(Detected("ru"), tracker.status)
    }

    @Test
    fun detectedLanguageSurvivesSpeechPauses() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.segmentDecoded("ru")
        tracker.speechEnded()
        tracker.speechStarted(fixedLanguage = null)
        assertEquals(Detected("ru"), tracker.status)
    }

    @Test
    fun resetReturnsToWaiting() {
        tracker.speechStarted(fixedLanguage = null)
        tracker.segmentDecoded("ru")
        tracker.reset()
        assertEquals(WaitingForSpeech, tracker.status)
    }
}

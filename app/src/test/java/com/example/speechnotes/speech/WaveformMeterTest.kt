package com.example.speechnotes.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class WaveformMeterTest {

    /** Linear RMS for a level in dBFS. */
    private fun db(value: Float) = 10f.pow(value / 20f)

    private fun meter() = WaveformMeter(releaseMillis = 330L)

    /** Pushes the windows 20 ms apart and returns the time after the last one. */
    private fun feed(meter: WaveformMeter, startMillis: Long, vararg rmsPerWindow: Float): Long {
        var time = startMillis
        for (rms in rmsPerWindow) {
            meter.push(rms, time)
            time += 20L
        }
        return time
    }

    @Test
    fun silenceStaysAtZero() {
        val meter = meter()
        feed(meter, 0L, 0f, 0f, 0f, db(-70f), db(-80f))
        assertEquals(0f, meter.level, 0f)
    }

    @Test
    fun nanAndInfinityRmsCountAsSilence() {
        val meter = meter()
        meter.push(Float.NaN, 0L)
        meter.push(Float.POSITIVE_INFINITY, 20L)
        meter.push(Float.NEGATIVE_INFINITY, 40L)
        assertEquals(0f, meter.level, 0f)
        feed(meter, 60L, db(-12f), db(-12f))
        assertTrue(meter.level > 0.8f)
        assertTrue(meter.level.isFinite())
    }

    @Test
    fun withinAnUtteranceSofterWindowsSitLowerThanLouderOnes() {
        fun levelOf(window: Float): Float {
            val meter = meter()
            var time = feed(meter, 0L, db(-60f)) // a quiet background to measure against
            time = feed(meter, time, db(-8f), db(-8f), db(-8f))
            feed(meter, time, db(window))
            return meter.level
        }
        val soft = levelOf(-32f)
        val normal = levelOf(-20f)
        val loud = levelOf(-8f)
        assertTrue("soft $soft < normal $normal", soft < normal)
        assertTrue("normal $normal < loud $loud", normal < loud)
    }

    @Test
    fun speechPeaksLandNearTheTopOfTheScale() {
        val meter = meter()
        val time = feed(meter, 0L, 0f, 0f, 0f)
        feed(meter, time, db(-12f), db(-12f), db(-12f))
        assertEquals(0.909f, meter.level, 0.01f)
    }

    @Test
    fun quietMicrophoneIsBoostedToTheSameScale() {
        val meter = meter()
        val time = feed(meter, 0L, db(-65f), db(-65f), db(-65f))
        feed(meter, time, db(-34f), db(-34f), db(-34f))
        assertTrue("quiet speech must fill the wave, got ${meter.level}", meter.level > 0.85f)
    }

    @Test
    fun hotInputSaturatesButNeverLeavesTheScale() {
        val meter = meter()
        val time = feed(meter, 0L, 0f, 0f)
        feed(meter, time, 1f, 1f, 1f)
        assertEquals(1f, meter.level, 0f)
    }

    @Test
    fun softerSpeechAfterALoudBurstBecomesVisibleAgain() {
        val meter = meter()
        // 1 s of loud speech, then speech 20 dB quieter.
        var time = feed(meter, 0L, 0f)
        time = feed(meter, time, *FloatArray(50) { db(-6f) })
        time = feed(meter, time, db(-26f), db(-26f), db(-26f))
        val rightAfter = meter.level
        feed(meter, time, *FloatArray(200) { db(-26f) })
        assertTrue("the peak must ease down to softer speech", meter.level > rightAfter + 0.3f)
        assertEquals(0.909f, meter.level, 0.02f)
    }

    @Test
    fun roomNoiseAfterSpeechIsSilenceHoweverStrongTheGain() {
        val meter = meter()
        // Quiet speech over room noise 25 dB quieter, then the noise alone.
        var time = feed(meter, 0L, *FloatArray(10) { db(-55f) })
        time = feed(meter, time, *FloatArray(60) { if (it % 4 == 0) db(-30f) else db(-55f) })
        feed(meter, time, *FloatArray(30) { db(-55f) })
        assertEquals("the wave must lay down when the sound stops", 0f, meter.level, 0.001f)
    }

    @Test
    fun steadySoundStaysVisibleWhileItIsNew() {
        val meter = meter()
        val time = feed(meter, 0L, *FloatArray(10) { 0f })
        feed(meter, time, *FloatArray(100) { db(-20f) }) // 2 s of a held vowel
        assertEquals(0.909f, meter.level, 0.01f)
    }

    @Test
    fun aConstantToneFromADeadCapturePathCountsAsSilence() {
        val meter = meter()
        // The emulator without a host microphone delivers a frozen full-scale tone.
        var time = 0L
        for (second in 0 until 6) {
            time = feed(meter, time, *FloatArray(50) { if (it % 5 == 4) 0.7146f else 0.7003f })
        }
        assertEquals(0f, meter.level, 0f)
        // Once the tone is gone, speech is measured against silence again.
        time = feed(meter, time, 0f, 0f, 0f)
        feed(meter, time, db(-12f), db(-12f))
        assertEquals(0.909f, meter.level, 0.01f)
    }

    @Test
    fun levelRisesAtOnceAndFallsOverTheReleaseTime() {
        val meter = meter()
        var time = feed(meter, 0L, 0f)
        feed(meter, time, db(-12f))
        assertEquals("one window is enough to rise", 0.909f, meter.level, 0.001f)
        time += 20L
        feed(meter, time, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f) // 160 ms of silence: a linear fall
        assertEquals(0.909f - 160f / 330f, meter.level, 0.01f)
        feed(meter, time + 160L, *FloatArray(9) { 0f })
        assertEquals(0f, meter.level, 0f)
    }

    @Test
    fun windowsDeliveredBackToBackStillStandForTheirAudioTime() {
        val split = meter()
        var time = feed(split, 0L, db(-12f))
        feed(split, time, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f) // one window per 20 ms
        val burst = meter()
        feed(burst, 0L, db(-12f))
        repeat(8) { burst.push(0f, 20L) } // the same eight windows, all stamped with one instant
        assertEquals(split.level, burst.level, 0.001f)
    }

    @Test
    fun resetStartsFresh() {
        val meter = meter()
        feed(meter, 0L, db(-12f), db(-12f))
        meter.reset()
        assertEquals(0f, meter.level, 0f)
        // A new dictation measures against its own background: a quiet hum is silence again.
        feed(meter, 100_000L, db(-50f), db(-50f))
        assertEquals(0f, meter.level, 0f)
    }
}

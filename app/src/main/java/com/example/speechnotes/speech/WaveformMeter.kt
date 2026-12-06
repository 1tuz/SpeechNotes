package com.example.speechnotes.speech

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * Live loudness meter behind the dictation wave. The engine feeds the linear RMS of every ~20 ms
 * microphone window; [level] is the display value in 0..1 that the pinned bars follow.
 *
 * The meter works in decibels, so a quiet and a hot microphone both fill the wave:
 * - everything under the background level plus [gateAboveFloorDb] (and everything under
 *   [silenceDb]) is silence → 0. The background drops at once when a quieter window comes and
 *   creeps up at [floorRiseDbPerSecond], so room noise stays flat however strong the gain is, and
 *   a dead capture path that delivers one constant tone counts as silence too;
 * - an automatic gain places the recent speech peak near the top of the scale ([peakRefDb]); it only
 *   follows windows loud enough to be shown, so pauses never turn into amplified noise;
 * - [level] rises at once and falls over [releaseMillis], which keeps a syllable visible between
 *   the 20 ms windows.
 *
 * Pure Kotlin, main-thread only, no Compose state: [push] runs on the main thread and the Canvas
 * reads [level] during the draw phase.
 */
class WaveformMeter(
    private val windowMillis: Long = 20L,        // audio time one push stands for
    private val silenceDb: Float = -60f,         // quieter than this is always silence
    private val gateAboveFloorDb: Float = 10f,   // a window must beat the background by this much
    private val floorRiseDbPerSecond: Float = 3f,
    private val peakRefDb: Float = -12f,         // where the recent speech peak lands on the scale
    private val minGainDb: Float = -6f,
    private val maxGainDb: Float = 24f,
    private val peakDecayDbPerSecond: Float = 12f, // the recent peak eases down to softer speech
    private val releaseMillis: Long = 330L,      // full fall of [level] when the sound stops
) {
    /** Display level of the newest window in 0..1; 0 while the input counts as silence. */
    var level = 0f
        private set

    // Background and recent speech peak in dBFS; the first window starts the background.
    private var floorDb = Float.POSITIVE_INFINITY
    private var peakDb = Float.NEGATIVE_INFINITY
    private var lastTimeMillis = 0L
    private var hasWindow = false
    private val releasePerWindow = windowMillis.toFloat() / releaseMillis
    private val peakDecayPerWindow = peakDecayDbPerSecond / 1_000f * windowMillis
    private val floorRisePerWindow = floorRiseDbPerSecond / 1_000f * windowMillis

    /** Feeds one microphone window: [rms] is its linear RMS in 0..1 (NaN/Infinity count as silence). */
    fun push(rms: Float, timestampMillis: Long) {
        val db = if (rms.isFinite() && rms > 0f) (20f * log10(rms)).coerceIn(SILENCE_DB, 0f) else SILENCE_DB
        // Windows that arrive back-to-back (the recognizer holds the audio thread) each still stand
        // for [windowMillis] of audio, so the meter's time is audio time, not delivery time.
        val windows = if (!hasWindow) 1f else
            ((timestampMillis - lastTimeMillis).toFloat() / windowMillis).coerceIn(1f, 25f)
        hasWindow = true
        lastTimeMillis = timestampMillis
        // A quieter window lowers the background at once; a louder one only creeps it up.
        floorDb = if (db < floorDb) db else min(floorDb + floorRisePerWindow * windows, db)
        if (db < max(silenceDb, floorDb + gateAboveFloorDb)) {
            level = max(0f, level - releasePerWindow * windows)
            return
        }
        peakDb = max(db, peakDb - peakDecayPerWindow * windows)
        val gainDb = (peakRefDb - peakDb).coerceIn(minGainDb, maxGainDb)
        level = ((db + gainDb - SCALE_LOW_DB) / (SCALE_HIGH_DB - SCALE_LOW_DB)).coerceIn(0f, 1f)
    }

    fun reset() {
        level = 0f
        floorDb = Float.POSITIVE_INFINITY
        peakDb = Float.NEGATIVE_INFINITY
        lastTimeMillis = 0L
        hasWindow = false
    }

    private companion object {
        const val SILENCE_DB = -100f
        // Display scale: these input levels (after the gain) map to 0 and 1.
        const val SCALE_LOW_DB = -48f
        const val SCALE_HIGH_DB = -8.4f
    }
}

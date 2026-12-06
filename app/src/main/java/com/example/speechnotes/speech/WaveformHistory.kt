package com.example.speechnotes.speech

/**
 * Ring of time slots behind the live waveform: one slot = one drawn bar = [slotMillis] of audio.
 * The engine pushes the linear RMS of every ~20 ms microphone window with its capture time; pushes
 * inside the same [slotMillis] window are merged into the open slot by keeping their maximum, so a
 * bar reflects the loudest moment of its slice. Levels are normalised against an adaptive recent
 * peak, so sustained loud speech lands near 0.74 and silence decays to exactly 0 — a global min-max
 * normalisation would instead amplify room noise.
 *
 * Pure Kotlin, main-thread only, no Compose state: the engine calls [push] on the main thread and
 * the Canvas reads the arrays during the draw phase, so no snapshot or allocation is needed per push.
 *
 * For the waveform's noise gate the raw (ungated) peak of each slot is also kept — see
 * [audioLevelAboveFloor], which measures a slot against the quietest recent slot instead of the
 * fixed floor, so constant background hum counts as silence on noisy inputs.
 */
class WaveformHistory(
    val capacity: Int = 200,                // slots kept (bounded ring buffer)
    val slotMillis: Long = 150L,            // audio time per bar; with a 5 dp pitch ≈33 dp/s
    private val noiseFloor: Float = 0.006f, // RMS below this is silence
    private val minimumPeak: Float = 0.03f, // adaptive normaliser never amplifies below this
    private val peakDecay: Float = 0.90f,   // per-slot decay of the recent peak
) {
    /** Slots currently stored, including the open (still being filled) one. */
    var count: Int = 0
        private set

    /** Index of the open slot ([count] - 1), or -1 when there is none. */
    val openSlotIndex: Int
        get() = count - 1

    /** Start time of the open slot, 0 when there is none. */
    val openStartMillis: Long
        get() = openStart

    // Ring storage; the physical cell of logical index i is (oldest + i) % capacity.
    private val times = LongArray(capacity)
    private val levels = FloatArray(capacity) // frozen level of a closed slot; 0 while open (see levelAt)
    private val rawPeaks = FloatArray(capacity) // ungated peak RMS of a stored slot, for the wave's floor
    // Display levels for the draw-phase smoothing share the ring indexing and rotate together with
    // the slots (no shift needed); a freshly opened slot inherits its left neighbour's value so new
    // bars grow from where the waveform already is instead of popping up from zero.
    private val display = FloatArray(capacity)
    private var oldest = 0
    private var openStart = 0L
    private var openPeakRms = 0f // loudest raw RMS fed into the open slot so far
    private var recentPeak = minimumPeak

    fun reset() {
        oldest = 0
        count = 0
        openStart = 0L
        openPeakRms = 0f
        recentPeak = minimumPeak
    }

    /**
     * Feeds one PCM window. [rms] is the linear RMS of the window in 0..1 (NaN/Infinity count as
     * silence); [timestampMillis] is the monotonic capture time (SystemClock.elapsedRealtime()).
     * A push past the open slot's window freezes it and opens exactly one new slot at
     * [timestampMillis] — a long gap therefore produces no fabricated slots in between.
     */
    fun push(rms: Float, timestampMillis: Long) {
        if (count == 0) {
            openSlot(timestampMillis)
        } else if (timestampMillis - openStart >= slotMillis) {
            freezeOpenSlot()
            openSlot(timestampMillis)
        }
        openPeakRms = maxOf(openPeakRms, if (rms.isFinite()) rms else 0f)
    }

    /** [index] 0 = oldest … count-1 = newest (the open slot); normalised level in 0..1. */
    fun levelAt(index: Int): Float {
        requireIndex(index)
        // The open slot has no frozen level yet: normalise its current peak on the fly (without
        // advancing the adaptive peak, which only moves once per closed slot, in time order).
        if (index == count - 1) {
            val gated = maxOf(0f, openPeakRms - noiseFloor)
            return gated / (gated + 0.35f * recentPeak)
        }
        return levels[(oldest + index) % capacity]
    }

    /** Slot start time for the same index order as [levelAt]. */
    fun timeAt(index: Int): Long {
        requireIndex(index)
        return times[(oldest + index) % capacity]
    }

    /** Display (animated) level for the same index order as [levelAt]; the Canvas smooths toward [levelAt]. */
    fun displayLevelAt(index: Int): Float {
        requireIndex(index)
        return display[(oldest + index) % capacity]
    }

    /** Updates the display level written back by the Canvas draw phase. */
    fun setDisplayLevelAt(index: Int, value: Float) {
        requireIndex(index)
        display[(oldest + index) % capacity] = value
    }

    /**
     * Live level of [index] measured against the quietest slot of the last [floorWindowMillis]
     * (an adaptive floor for the wave's noise gate): constant background hum gates to exactly 0,
     * while audio louder than that hum stands out above it. Returns a value in 0..1.
     */
    fun audioLevelAboveFloor(index: Int, nowMillis: Long, floorWindowMillis: Long = 5_000L): Float {
        requireIndex(index)
        val raw = rawPeakAt(index)
        val floor = floorAmongRecentSlots(nowMillis, floorWindowMillis)
        val gated = maxOf(0f, raw - floor - noiseFloor)
        return gated / (gated + 0.35f * minimumPeak)
    }

    private fun rawPeakAt(index: Int): Float =
        if (index == count - 1) openPeakRms else rawPeaks[(oldest + index) % capacity]

    /** Minimum raw peak among slots stored within [floorWindowMillis] of [nowMillis]. */
    private fun floorAmongRecentSlots(nowMillis: Long, floorWindowMillis: Long): Float {
        var floor = Float.MAX_VALUE
        for (k in 0 until count) {
            val cell = (oldest + k) % capacity
            if (nowMillis - times[cell] <= floorWindowMillis) {
                // The open slot stores its raw peak in a field, not in the ring (zero until frozen).
                val peak = if (k == count - 1) openPeakRms else rawPeaks[cell]
                floor = minOf(floor, peak)
            }
        }
        return if (floor == Float.MAX_VALUE) 0f else floor
    }

    /** Freezes the open slot's level and advances the adaptive peak once, in time order. */
    private fun freezeOpenSlot() {
        val index = (oldest + count - 1) % capacity
        val gated = maxOf(0f, openPeakRms - noiseFloor)
        recentPeak = maxOf(gated, recentPeak * peakDecay, minimumPeak)
        rawPeaks[index] = openPeakRms
        levels[index] = gated / (gated + 0.35f * recentPeak)
    }

    private fun openSlot(startMillis: Long) {
        val slot: Int
        if (count < capacity) {
            slot = (oldest + count) % capacity
            count += 1
        } else {
            slot = oldest // ring full: the oldest slot's cell is reused and oldest moves on
            oldest = (oldest + 1) % capacity
        }
        // Seed the display from the just-closed neighbour (0 for the very first slot); the cell is
        // read before the rotation above touched it, so the two arrays always stay aligned.
        val seed = if (count > 1) display[(oldest + count - 2) % capacity] else 0f
        times[slot] = startMillis
        levels[slot] = 0f
        rawPeaks[slot] = 0f
        display[slot] = seed
        openStart = startMillis
        openPeakRms = 0f
    }

    private fun requireIndex(index: Int) {
        if (index < 0 || index >= count) {
            throw IndexOutOfBoundsException("Waveform index $index out of bounds for count $count")
        }
    }
}

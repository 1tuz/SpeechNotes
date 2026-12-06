package com.example.speechnotes.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.speechnotes.speech.WaveformHistory
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

// Geometry of one spike: a 4 dp pill with a 3 dp gap (7 dp pitch) and 2 dp rounded ends, like
// the Compose AudioWaveform reference. A spike's width grows with its height (2..6 dp) but never
// exceeds the pitch, so neighbouring spikes can never fuse into a solid block.
private val SpikeWidth = 4.dp
private val SpikePadding = 3.dp
private val SpikeRadius = 2.dp
private val MinSpikeHeight = 3.dp
private val MinSpikeWidth = 2.dp
private val MaxSpikeWidth = 6.dp
private val WaveformHeight = 52.dp

// Smoothing time constants: a quick attack so spikes react fast and a calmer decay on the way down.
private const val AttackTauSeconds = 0.06f
private const val DecayTauSeconds = 0.12f

// Upper bound of bars the shared buffer covers; the real count follows the canvas width.
private const val MaxBars = 256

/**
 * Microphone wave on a PINNED grid: the bars never move, slide or get overwritten — the whole
 * row breathes in place. The amplitude is one real signal: the newest RMS slot of
 * [WaveformHistory] normalised against the adaptive recent peak (the scheme that provably reacts
 * to any input, including the emulator's constant-level microphone), smoothed with a
 * quick-attack/slow-decay envelope. That single level scales every bar together with its fixed
 * per-bar height profile, so the row swells and falls top-to-bottom in sync: loud speech makes
 * the whole wave inflate, quiet input lets it settle low. A bar's width grows with its height.
 * While [active] a frame loop captures one timestamp that is read only inside the draw lambda,
 * so every frame redraws the Canvas without recomposing anything; audio pushes touch no Compose
 * state at all. When inactive the bars freeze.
 */
@Composable
internal fun AudioWaveform(
    history: WaveformHistory,
    modifier: Modifier = Modifier,
    color: Color,
    active: Boolean,                 // true while recording: runs the frame clock
    height: Dp = WaveformHeight,
) {
    // Frame clock output; read in the draw phase only, so frames never recompose the composable.
    val frameMillis = remember { mutableLongStateOf(0L) }
    // Plain holder (not state) for the previous frame time, so the draw phase can smooth with a dt.
    val lastFrameMillis = remember { LongArray(1) }
    // Display level shared by the whole row (0..1), a plain holder like the frame clock.
    val display = remember { FloatArray(1) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        lastFrameMillis[0] = 0L // fresh dt after every pause, so spikes resume without a jump
        while (true) {
            withFrameNanos {
                // elapsedRealtime on the same monotonic clock the history's push timestamps use.
                frameMillis.longValue = SystemClock.elapsedRealtime()
            }
        }
    }
    Canvas(
        modifier.height(height).semantics { contentDescription = "Уровень входящего звука" },
    ) {
        val pitchPx = (SpikeWidth + SpikePadding).toPx()
        val radiusPx = SpikeRadius.toPx()
        val minHalfPx = MinSpikeHeight.toPx() / 2f
        val cy = size.height / 2f
        val barCount = floor(size.width / pitchPx).toInt().coerceAtMost(MaxBars).coerceAtLeast(8)
        val startX = (size.width - (barCount - 1) * pitchPx) / 2f
        val now = frameMillis.longValue
        val dt = if (lastFrameMillis[0] == 0L) 0f else ((now - lastFrameMillis[0]) / 1000f).coerceIn(0f, 0.1f)
        lastFrameMillis[0] = now
        // exp-based smoothing keeps the step size frame-rate independent.
        val rise = 1f - exp(-dt / AttackTauSeconds)
        val fall = 1f - exp(-dt / DecayTauSeconds)
        // Master level: the newest real RMS slot of the pipeline, normalised against the recent
        // adaptive peak (the proven scheme that reacts to any input, including the emulator's
        // constant-level microphone), smoothed here for the display.
        val target = if (history.count == 0) 0f else history.levelAt(history.count - 1)
        display[0] += (target - display[0]) * (if (target > display[0]) rise else fall)
        val level = display[0].coerceIn(0f, 1f)
        for (i in 0 until barCount) {
            // Fixed per-bar height profile (deterministic from the index): it only shapes the
            // row visually — every bar carries the same real level, never a fabricated one.
            val profile = barProfile(i)
            val half = max(minHalfPx, level * profile * (cy - minHalfPx))
            // Width grows with height: slim dots in silence, chunky pills at loud moments, but
            // never wider than the pitch gap, so bars stay separated.
            val widthPx = MinSpikeWidth.toPx() + (MaxSpikeWidth - MinSpikeWidth).toPx() * (level * profile).coerceIn(0f, 1f)
            drawRoundRect(
                color = color,
                topLeft = Offset(startX + i * pitchPx - widthPx / 2f, cy - half),
                size = Size(widthPx, half * 2f),
                cornerRadius = CornerRadius(radiusPx),
            )
        }
    }
}

/** Deterministic per-bar height share in 0.45..1.0, stable across frames, launches and devices. */
private fun barProfile(index: Int): Float {
    val v = sin(index * 12.9898f) * 43758.5453f
    return 0.45f + 0.55f * (v - floor(v))
}

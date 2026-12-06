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
import kotlin.math.max

/*
 * Live waveform rendering adapted from Compose AudioWaveform
 * (https://github.com/lincollincol/compose-audiowaveform, Apache 2.0): symmetric rounded spikes
 * of 4 dp width with 3 dp padding and 2 dp radius, streaming smoothly right-to-left over a ring
 * buffer. The amplitude source is our TinyASR pipeline — every bar is one real RMS slot from
 * WaveformHistory, noise-floor gated and normalised against an adaptive recent peak, so no
 * amplitudes are fabricated and silence decays to minimum dots.
 */

// Geometry of one spike: a 4 dp wide pill with a 3 dp gap (7 dp pitch) and 2 dp rounded ends.
private val SpikeWidth = 4.dp
private val SpikePadding = 3.dp
private val SpikeRadius = 2.dp
private val MinSpikeHeight = 3.dp
private val WaveformHeight = 52.dp

// Smoothing time constants: a quick attack so spikes react fast and a calmer decay on the way down.
private const val AttackTauSeconds = 0.06f
private const val DecayTauSeconds = 0.12f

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
        val spikeWidthPx = SpikeWidth.toPx()
        val radiusPx = SpikeRadius.toPx()
        val minHalfPx = MinSpikeHeight.toPx() / 2f
        val cy = size.height / 2f
        val now = frameMillis.longValue
        val dt = if (lastFrameMillis[0] == 0L) 0f else ((now - lastFrameMillis[0]) / 1000f).coerceIn(0f, 0.1f)
        lastFrameMillis[0] = now
        // exp-based smoothing keeps the step size frame-rate independent.
        val rise = 1f - exp(-dt / AttackTauSeconds)
        val fall = 1f - exp(-dt / DecayTauSeconds)
        if (history.count == 0) {
            // Idle strip before the first sample: a static, muted row of minimum spikes, no motion.
            val idleColor = color.copy(alpha = 0.45f)
            var right = size.width
            while (right - spikeWidthPx >= 0f) {
                drawRoundRect(
                    color = idleColor,
                    topLeft = Offset(right - spikeWidthPx, cy - minHalfPx),
                    size = Size(spikeWidthPx, minHalfPx * 2f),
                    cornerRadius = CornerRadius(radiusPx),
                )
                right -= pitchPx
            }
            return@Canvas
        }
        // The open slot's right edge glides left with real time, clamped to one pitch so a clock
        // hiccup can never push it off screen; every older spike sits one pitch further left.
        val shift = ((max(0L, now - history.openStartMillis) / history.slotMillis.toFloat()) * pitchPx)
            .coerceIn(0f, pitchPx)
        val newest = history.count - 1
        for (index in 0 until history.count) {
            // Smooth the display value toward the slot's real level, even for off-screen spikes,
            // and write it back into the history (plain array — only the frame loop writes state).
            val levelTarget = history.levelAt(index)
            val display = history.displayLevelAt(index)
            val smoothed = display + (levelTarget - display) * (if (levelTarget > display) rise else fall)
            history.setDisplayLevelAt(index, smoothed)
            val leftEdge = size.width - shift - (newest - index) * pitchPx - spikeWidthPx
            if (leftEdge > size.width || leftEdge + spikeWidthPx < 0f) continue
            // Symmetric about the centre, never thinner than the minimum spike; the height comes
            // from the real normalised amplitude only.
            val half = max(minHalfPx, smoothed * (cy - minHalfPx))
            drawRoundRect(
                color = color,
                topLeft = Offset(leftEdge, cy - half),
                size = Size(spikeWidthPx, half * 2f),
                cornerRadius = CornerRadius(radiusPx),
            )
        }
    }
}

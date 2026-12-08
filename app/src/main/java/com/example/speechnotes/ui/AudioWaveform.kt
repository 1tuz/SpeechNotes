package com.example.speechnotes.ui

import com.example.speechnotes.R
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.ui.res.stringResource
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
import com.example.speechnotes.speech.WaveformMeter
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

// Geometry of one bar: a thick pill on a wide pitch, so the row holds a few clearly separated
// bars. A bar's width grows with its height (BarMinWidth..BarMaxWidth) and never reaches the
// pitch, so neighbours can never fuse.
private val BarMaxWidth = 7.dp
private val BarMinWidth = 3.dp
private val BarPitch = 14.dp
private val MinBarHeight = 5.dp

// Per-bar smoothing, from the centre of the row to its edges: a quick attack so bars react to a
// syllable at once and a calmer release on the way down. The further a bar sits from the centre,
// the more calmly it follows, so the row does not move as one rigid block.
private const val CentreAttackTauSeconds = 0.02f
private const val CentreReleaseTauSeconds = 0.06f
private const val EdgeAttackTauSeconds = 0.05f
private const val EdgeReleaseTauSeconds = 0.18f

// Upper bound of bars the followers cover; the real count follows the canvas width.
private const val MaxBars = 128

/**
 * Microphone wave on a PINNED grid: the bars never move, slide or get overwritten — only their
 * height (and with it their width) changes. The amplitude is one real signal, [WaveformMeter.level]
 * of the newest microphone windows; each bar follows it with its own attack/release and keeps its
 * fixed share of the height, so loud speech makes the row jump, a pause lets it settle and silence
 * lays it down to dots. While [active] a frame loop captures one timestamp that is read only inside
 * the draw lambda, so every frame redraws the Canvas without recomposing anything; audio pushes
 * touch no Compose state at all. When inactive the bars freeze.
 */
@Composable
internal fun AudioWaveform(
    meter: WaveformMeter,
    modifier: Modifier = Modifier,
    color: Color,
    active: Boolean,                 // true while recording: runs the frame clock
    height: Dp = 64.dp,
) {
    // Frame clock output; read in the draw phase only, so frames never recompose the composable.
    val frameMillis = remember { mutableLongStateOf(0L) }
    // Plain holders (not state) for the previous frame time and the smoothed level of every bar.
    val lastFrameMillis = remember { LongArray(1) }
    val followers = remember { FloatArray(MaxBars) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        lastFrameMillis[0] = 0L // fresh dt after every pause, so bars resume without a jump
        while (true) {
            withFrameNanos {
                // elapsedRealtime on the same monotonic clock the meter's push timestamps use.
                frameMillis.longValue = SystemClock.elapsedRealtime()
            }
        }
    }
    val levelDescription = stringResource(R.string.waveform_level_cd)
    Canvas(
        modifier.height(height).semantics { contentDescription = levelDescription },
    ) {
        val pitchPx = BarPitch.toPx()
        val minWidthPx = BarMinWidth.toPx()
        val maxWidthPx = BarMaxWidth.toPx()
        val minHalfPx = MinBarHeight.toPx() / 2f
        val cy = size.height / 2f
        val barCount = floor(size.width / pitchPx).toInt().coerceIn(8, MaxBars)
        // Centre the fixed grid so both edges stay symmetric about the canvas midpoint.
        val startX = (size.width - (barCount - 1) * pitchPx) / 2f
        val now = frameMillis.longValue
        val dt = if (lastFrameMillis[0] == 0L) 0f else ((now - lastFrameMillis[0]) / 1000f).coerceIn(0f, 0.1f)
        lastFrameMillis[0] = now
        val target = meter.level
        for (index in 0 until barCount) {
            val t = if (barCount > 1) index.toFloat() / (barCount - 1) else 0.5f
            val edge = kotlin.math.abs(t - 0.5f) * 2f // 0 at the centre of the row, 1 at its ends
            // exp-based smoothing keeps the step size frame-rate independent.
            val tau = if (target > followers[index]) {
                CentreAttackTauSeconds + (EdgeAttackTauSeconds - CentreAttackTauSeconds) * edge
            } else {
                CentreReleaseTauSeconds + (EdgeReleaseTauSeconds - CentreReleaseTauSeconds) * edge
            }
            val step = if (dt == 0f) 0f else 1f - exp(-dt / tau)
            followers[index] += (target - followers[index]) * step
            // Fixed share of the height per bar: it only shapes the row visually — every bar
            // carries the same real level, never a fabricated one.
            val share = (followers[index] * barShape(t, index)).coerceIn(0f, 1f)
            val half = minHalfPx + share * (cy - minHalfPx)
            val widthPx = minWidthPx + (maxWidthPx - minWidthPx) * share
            drawRoundRect(
                color = color,
                topLeft = Offset(startX + index * pitchPx - widthPx / 2f, cy - half),
                size = Size(widthPx, half * 2f),
                cornerRadius = CornerRadius(widthPx / 2f),
            )
        }
    }
}

/**
 * Fixed height share of a bar in 0.39..1.0, symmetric about the centre and stable across frames,
 * launches and devices: the middle of the row reaches full height, the ends stay short, and
 * neighbours differ a little so the row reads as a wave.
 */
private fun barShape(t: Float, index: Int): Float {
    val middle = sin(Math.PI.toFloat() * t)
    val character = 0.78f + 0.22f * fraction(index * 12.9898f)
    return (0.5f + 0.5f * middle) * character
}

private fun fraction(value: Float): Float {
    val v = sin(value) * 43758.5453f
    return v - floor(v)
}

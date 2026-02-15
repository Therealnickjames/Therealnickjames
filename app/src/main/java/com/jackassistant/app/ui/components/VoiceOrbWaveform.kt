package com.jackassistant.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.jackassistant.app.audio.AudioLevelEvent
import com.jackassistant.app.ui.screens.AssistantStatus
import com.jackassistant.app.ui.theme.StatusIdle
import com.jackassistant.app.ui.theme.StatusListening
import com.jackassistant.app.ui.theme.StatusSpeaking
import com.jackassistant.app.ui.theme.StatusThinking
import kotlinx.coroutines.flow.Flow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Week-1: always-alive orb + waveform.
 *
 * - Driven by [AudioLevelEvent] while recording.
 * - Uses minimal smoothing for responsiveness.
 * - No loading spinners; state is conveyed via color + motion.
 */
@Composable
fun VoiceOrbWaveform(
    audioLevelEvents: Flow<AudioLevelEvent>,
    status: AssistantStatus,
    modifier: Modifier = Modifier,
) {
    var amp by remember { mutableFloatStateOf(0f) }
    var vadActive by remember { mutableStateOf(false) }
    var lastAudioEventNanos by remember { mutableLongStateOf(0L) }

    LaunchedEffect(audioLevelEvents) {
        audioLevelEvents.collect { e ->
            lastAudioEventNanos = System.nanoTime()

            // Map dBFS (-80..0-ish) into 0..1.
            val target = ((e.levelDbfs + 70f) / 70f).coerceIn(0f, 1f)

            // Minimal smoothing; fast attack / slower release.
            val attack = 0.35f
            val release = 0.20f
            amp = if (target > amp) {
                (amp + (target - amp) * attack)
            } else {
                (amp + (target - amp) * release)
            }
            vadActive = e.vadActive
        }
    }

    val currentStatus by rememberUpdatedState(status)

    // If audio stops (e.g., recording ended) and the state moves on from LISTENING,
    // decay the last amplitude back to idle quickly so the orb doesn't "freeze".
    LaunchedEffect(Unit) {
        var lastFrameNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastFrameNanos != 0L) {
                    val dtMs = (now - lastFrameNanos) / 1_000_000f
                    val sinceEventMs = if (lastAudioEventNanos == 0L) Float.POSITIVE_INFINITY
                    else (System.nanoTime() - lastAudioEventNanos) / 1_000_000f

                    val k = (dtMs / 400f).coerceIn(0f, 1f)

                    if (currentStatus != AssistantStatus.LISTENING) {
                        // Drive toward 0 over ~400ms.
                        amp += (0f - amp) * k
                        if (sinceEventMs > 80f) vadActive = false
                    } else if (sinceEventMs > 60f) {
                        // While listening, also decay if events stall briefly.
                        amp *= (1f - k)
                        if (sinceEventMs > 150f) vadActive = false
                    }
                }
                lastFrameNanos = now
            }
        }
    }

    val transition = rememberInfiniteTransition(label = "orb")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    val baseColor = when (status) {
        AssistantStatus.IDLE -> StatusIdle
        AssistantStatus.LISTENING -> StatusListening
        AssistantStatus.THINKING -> StatusThinking
        AssistantStatus.SPEAKING -> StatusSpeaking
    }
    val ringColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)

    // Subtle "alive" motion even when no audio.
    val idlePulse = 0.05f + 0.05f * sin(2f * PI.toFloat() * phase)
    val a = (amp * 0.9f) + idlePulse

    val statusDesc = when (status) {
        AssistantStatus.IDLE -> "Idle"
        AssistantStatus.LISTENING -> "Listening"
        AssistantStatus.THINKING -> "Thinking"
        AssistantStatus.SPEAKING -> "Speaking"
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .semantics {
                contentDescription = "Assistant visualizer"
                stateDescription = statusDesc
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minDim = min(size.width, size.height)
            val center = Offset(size.width / 2f, size.height / 2f)
            val orbRadius = minDim * 0.22f
            val barCount = 32
            val maxBarLen = minDim * 0.14f

            // Outer bars (waveform)
            val stroke = Stroke(width = 3.dp.toPx())
            for (i in 0 until barCount) {
                val t = i / barCount.toFloat()
                val angle = (2.0 * PI * t) + (2.0 * PI * phase)

                // Deterministic per-bar "noise".
                val wobble = 0.65f + 0.35f * sin((i * 0.9f) + (phase * 6f))
                val len = maxBarLen * (0.15f + (a * wobble))

                val ux = cos(angle).toFloat()
                val uy = sin(angle).toFloat()

                val start = center + Offset(ux, uy) * (orbRadius + 10.dp.toPx())
                val end = start + Offset(ux, uy) * len

                val alpha = (0.35f + 0.55f * (a.coerceIn(0f, 1f)))
                drawLine(
                    color = baseColor.copy(alpha = alpha),
                    start = start,
                    end = end,
                    strokeWidth = stroke.width,
                )
            }

            // Orb fill
            val orbBrush = Brush.radialGradient(
                colors = listOf(
                    baseColor.copy(alpha = if (vadActive) 0.95f else 0.75f),
                    baseColor.copy(alpha = 0.15f),
                ),
                center = center,
                radius = orbRadius * 2.2f,
            )
            drawCircle(brush = orbBrush, radius = orbRadius * 2.0f, center = center)
            drawCircle(color = baseColor.copy(alpha = 0.85f), radius = orbRadius, center = center)

            // Subtle ring
            drawCircle(
                color = ringColor,
                radius = orbRadius * 2.3f,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

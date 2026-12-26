package com.autodrive.headunit.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autodrive.headunit.voice.VoiceAssistantState
import com.autodrive.headunit.voice.VoiceStatus
import kotlin.math.PI
import kotlin.math.sin

/**
 * Bottom-anchored luminous Jarvis voice bar ("zero distractions").
 * Slides cleanly from the bottom edge without ever covering the map or turn-by-turn maneuvers.
 */
@Composable
fun CoolwalkVoiceOverlay(
    voiceState: VoiceAssistantState,
    onStopListening: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glowTransition = rememberInfiniteTransition(label = "jarvisGlow")
    val glowPulse by glowTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "jarvisGlowPulse",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 86.dp, end = 12.dp, bottom = 0.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = voiceState.isOverlayVisible,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(tween(220)),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(tween(180)),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 0.dp, bottomEnd = 0.dp),
                color = Color(0xF50C1220),
                shadowElevation = 18.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Animated luminous Jarvis edge strip
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        Color(0xFF38BDF8).copy(alpha = glowPulse),
                                        Color(0xFF3B82F6).copy(alpha = glowPulse),
                                        Color(0xFF10B981).copy(alpha = glowPulse),
                                        Color(0xFF818CF8).copy(alpha = glowPulse),
                                    ),
                                ),
                            ),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = when (voiceState.status) {
                                VoiceStatus.LISTENING -> Color(0xFF2563EB)
                                VoiceStatus.SPEAKING_CONFIRMATION -> Color(0xFF10B981)
                                VoiceStatus.ERROR -> Color(0xFFEF4444)
                                else -> Color(0xFF38BDF8)
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = CoolwalkIcons.Mic,
                                    contentDescription = "Jarvis",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            val statusLabel = when (voiceState.status) {
                                VoiceStatus.LISTENING -> "Jarvis • In ascolto..."
                                VoiceStatus.PROCESSING -> "Jarvis • Elaboro..."
                                VoiceStatus.SPEAKING_CONFIRMATION -> "Jarvis"
                                VoiceStatus.ERROR -> "Jarvis • Avviso"
                                else -> "Jarvis"
                            }
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF38BDF8),
                            )
                            val headline = when (voiceState.status) {
                                VoiceStatus.LISTENING -> voiceState.liveTranscript.ifBlank { "Parla ora..." }
                                VoiceStatus.PROCESSING -> voiceState.liveTranscript.ifBlank { "Elaboro il comando..." }
                                VoiceStatus.SPEAKING_CONFIRMATION -> voiceState.lastConfirmation
                                VoiceStatus.ERROR -> voiceState.errorMessage ?: "Errore assistente vocale"
                                else -> ""
                            }
                            Text(
                                text = headline,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (voiceState.status == VoiceStatus.LISTENING) {
                            VoiceWaveformBars(
                                amplitude = voiceState.amplitude,
                                modifier = Modifier
                                    .size(width = 120.dp, height = 28.dp),
                            )
                            OutlinedButton(
                                onClick = onStopListening,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.sizeIn(minWidth = 56.dp, minHeight = 56.dp),
                            ) {
                                Text("Stop", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun VoiceWaveformBars(
    amplitude: Float,
    modifier: Modifier = Modifier,
) {
    val smoothedAmp by animateFloatAsState(
        targetValue = amplitude.coerceIn(0.12f, 1f),
        animationSpec = tween(durationMillis = 90),
        label = "voiceAmp",
    )
    val infiniteTransition = rememberInfiniteTransition(label = "wavePhase")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    val barColors = listOf(
        Color(0xFF38BDF8),
        Color(0xFF3B82F6),
        Color(0xFF10B981),
        Color(0xFF818CF8),
    )

    Canvas(modifier = modifier) {
        val barCount = 14
        val spacing = size.width / barCount
        val barWidth = (spacing * 0.48f).coerceAtLeast(3f)
        val centerY = size.height / 2f

        for (i in 0 until barCount) {
            val wave = ((sin(phase + i * 0.65f) + 1f) * 0.5f)
            val envelope = 1f - kotlin.math.abs((i - barCount / 2f) / (barCount / 2f)) * 0.45f
            val barHeight = (size.height * (0.20f + 0.80f * smoothedAmp * wave) * envelope)
                .coerceIn(4f, size.height)
            val x = i * spacing + (spacing - barWidth) / 2f
            val y = centerY - barHeight / 2f
            drawRoundRect(
                color = barColors[i % barColors.size],
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

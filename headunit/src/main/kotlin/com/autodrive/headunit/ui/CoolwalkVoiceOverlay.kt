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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autodrive.headunit.voice.VoiceAssistantState
import com.autodrive.headunit.voice.VoiceStatus
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun CoolwalkVoiceOverlay(
    voiceState: VoiceAssistantState,
    onStopListening: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp, start = 96.dp, end = 16.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = voiceState.isOverlayVisible,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(tween(200)),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(tween(180)),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp),
                shape = RoundedCornerShape(26.dp),
                color = Color(0xF0121B2E),
                shadowElevation = 14.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = when (voiceState.status) {
                            VoiceStatus.LISTENING -> Color(0xFF2C5EFF)
                            VoiceStatus.SPEAKING_CONFIRMATION -> Color(0xFF10B981)
                            VoiceStatus.ERROR -> Color(0xFFEF4444)
                            else -> Color(0xFF3B82F6)
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = CoolwalkIcons.Mic,
                                contentDescription = "Assistente Vocale",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val headline = when (voiceState.status) {
                            VoiceStatus.LISTENING -> voiceState.liveTranscript.ifBlank { "Ti ascolto..." }
                            VoiceStatus.PROCESSING -> voiceState.liveTranscript.ifBlank { "Elaborazione comando..." }
                            VoiceStatus.SPEAKING_CONFIRMATION -> voiceState.lastConfirmation
                            VoiceStatus.ERROR -> voiceState.errorMessage ?: "Errore assistente vocale"
                            else -> ""
                        }
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (voiceState.status == VoiceStatus.SPEAKING_CONFIRMATION &&
                            voiceState.liveTranscript.isNotBlank()
                        ) {
                            Text(
                                text = "\"${voiceState.liveTranscript}\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (voiceState.status == VoiceStatus.LISTENING) {
                            VoiceWaveformBars(
                                amplitude = voiceState.amplitude,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(26.dp),
                            )
                        }
                    }

                    if (voiceState.status == VoiceStatus.LISTENING) {
                        OutlinedButton(onClick = onStopListening) {
                            Text("Stop")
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
        targetValue = amplitude.coerceIn(0.08f, 1f),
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
        Color(0xFF4285F4),
        Color(0xFF34A853),
        Color(0xFFFBBC05),
        Color(0xFFEA4335),
    )

    Canvas(modifier = modifier) {
        val barCount = 20
        val spacing = size.width / barCount
        val barWidth = (spacing * 0.48f).coerceAtLeast(3f)
        val centerY = size.height / 2f

        for (i in 0 until barCount) {
            val wave = ((sin(phase + i * 0.65f) + 1f) * 0.5f)
            val envelope = 1f - kotlin.math.abs((i - barCount / 2f) / (barCount / 2f)) * 0.45f
            val barHeight = (size.height * (0.18f + 0.82f * smoothedAmp * wave) * envelope)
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

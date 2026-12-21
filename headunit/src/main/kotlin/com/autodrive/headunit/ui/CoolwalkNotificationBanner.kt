package com.autodrive.headunit.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autodrive.headunit.notifications.ActiveNotificationBanner
import com.autodrive.headunit.notifications.HeadunitNotificationRepository

@Composable
fun CoolwalkNotificationBannerOverlay(
    banner: ActiveNotificationBanner?,
    onDismiss: (String) -> Unit,
    onReadAloud: (appName: String, sender: String, text: String) -> Unit,
    onQuickReply: (id: String, replyText: String) -> Unit,
    onVoiceReply: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp, start = 96.dp, end = 16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = banner != null,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(tween(220)),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(tween(180)),
        ) {
            if (banner != null) {
                val event = banner.event
                val progress = remember(event.id, banner.shownAtMs) { Animatable(1f) }
                LaunchedEffect(event.id, banner.shownAtMs) {
                    progress.snapTo(1f)
                    progress.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = banner.autoDismissMs.toInt(),
                            easing = LinearEasing,
                        ),
                    )
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 840.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = Color(0xF51A2233),
                    border = BorderStroke(2.dp, appAccentColor(event.appPackage).copy(alpha = 0.85f)),
                    shadowElevation = 14.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(appAccentColor(event.appPackage)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = event.appName.take(1).uppercase().ifBlank { "N" },
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                )
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = event.appName,
                                        fontSize = 14.sp,
                                        color = Color(0xFF8AB4F8),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "• ${event.title}",
                                        fontSize = 19.sp,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (event.text.isNotBlank()) {
                                    Text(
                                        text = event.text,
                                        fontSize = 17.sp,
                                        color = Color.White.copy(alpha = 0.92f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            OutlinedButton(
                                onClick = { onDismiss(event.id) },
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Chiudi")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(
                                onClick = { onReadAloud(event.appName, event.title, event.text) },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFF1E3A5F),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Leggi", maxLines = 1)
                            }
                            FilledTonalButton(
                                onClick = {
                                    onQuickReply(
                                        event.id,
                                        HeadunitNotificationRepository.DEFAULT_QUICK_REPLY,
                                    )
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFF28354B),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Risposta rapida", maxLines = 1)
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            FilledTonalButton(
                                onClick = { onVoiceReply(event.id) },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFF2C5EFF),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Icon(
                                    imageVector = CoolwalkIcons.Mic,
                                    contentDescription = "Risposta vocale",
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(" Voce", maxLines = 1)
                            }
                        }

                        LinearProgressIndicator(
                            progress = { progress.value },
                            color = Color(0xFF5B9CFF),
                            trackColor = Color.White.copy(alpha = 0.14f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                    }
                }
            }
        }
    }
}

private fun appAccentColor(packageName: String): Color {
    return when {
        packageName.contains("whatsapp", ignoreCase = true) -> Color(0xFF25D366)
        packageName.contains("telegram", ignoreCase = true) -> Color(0xFF229ED9)
        packageName.contains("dialer", ignoreCase = true) ||
            packageName.contains("incallui", ignoreCase = true) -> Color(0xFF10B981)
        packageName.contains("messaging", ignoreCase = true) -> Color(0xFF3B82F6)
        else -> Color(0xFF6366F1)
    }
}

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
import androidx.compose.foundation.layout.sizeIn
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
import com.autodrive.headunit.notifications.ActiveChatBanner
import com.autodrive.headunit.notifications.ActiveNotificationBanner
import com.autodrive.headunit.notifications.HeadunitNotificationRepository
import com.autodrive.protocol.AutoMessage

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
                                modifier = Modifier.sizeIn(minWidth = 56.dp, minHeight = 56.dp),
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

@Composable
fun CoolwalkChatBannerOverlay(
    banner: ActiveChatBanner?,
    onRead: (String) -> Unit,
    onReplyVoice: (String) -> Unit,
    onDismiss: (String) -> Unit,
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
                val msg = banner.message
                val accent = if (msg.appName.contains("WhatsApp", ignoreCase = true)) {
                    Color(0xFF25D366)
                } else {
                    Color(0xFF229ED9)
                }
                val progress = remember(msg.notificationKey, banner.shownAtMs) { Animatable(1f) }
                LaunchedEffect(msg.notificationKey, banner.shownAtMs) {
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
                        .widthIn(max = 860.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = Color(0xF7141C2B),
                    border = BorderStroke(2.dp, accent.copy(alpha = 0.9f)),
                    shadowElevation = 16.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(CircleShape)
                                    .background(accent),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = msg.appName.take(1).uppercase().ifBlank { "M" },
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White,
                                )
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = msg.appName,
                                        fontSize = 14.sp,
                                        color = accent,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = "• ${msg.sender}",
                                        fontSize = 20.sp,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (msg.text.isNotBlank()) {
                                    Text(
                                        text = msg.text,
                                        fontSize = 17.sp,
                                        color = Color.White.copy(alpha = 0.92f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(
                                onClick = { onRead(msg.notificationKey) },
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFF1E3A5F),
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .sizeIn(minWidth = 56.dp, minHeight = 56.dp),
                            ) {
                                Icon(
                                    imageVector = CoolwalkIcons.VolumeUp,
                                    contentDescription = "Leggi",
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(" Leggi", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }

                            if (msg.canReply) {
                                FilledTonalButton(
                                    onClick = { onReplyVoice(msg.notificationKey) },
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = accent,
                                        contentColor = Color.White,
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .sizeIn(minWidth = 56.dp, minHeight = 56.dp),
                                ) {
                                    Icon(
                                        imageVector = CoolwalkIcons.Mic,
                                        contentDescription = "Rispondi",
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(" Rispondi", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            OutlinedButton(
                                onClick = { onDismiss(msg.notificationKey) },
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                                modifier = Modifier
                                    .weight(0.8f)
                                    .sizeIn(minWidth = 56.dp, minHeight = 56.dp),
                            ) {
                                Text("Chiudi", fontSize = 16.sp, color = Color.White)
                            }
                        }

                        LinearProgressIndicator(
                            progress = { progress.value },
                            color = accent,
                            trackColor = Color.White.copy(alpha = 0.14f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CoolwalkIncomingCallOverlay(
    callState: AutoMessage.IncomingCallState?,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isRinging = callState != null && callState.state.equals("RINGING", ignoreCase = true)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 14.dp, start = 96.dp, end = 16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = isRinging,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(tween(220)),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(tween(180)),
        ) {
            if (callState != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 760.dp),
                    shape = RoundedCornerShape(26.dp),
                    color = Color(0xFA101827),
                    border = BorderStroke(2.5.dp, Color(0xFF10B981)),
                    shadowElevation = 20.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 22.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "CHIAMATA IN ARRIVO",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFF10B981),
                            )
                            Text(
                                text = callState.callerName.ifBlank { "Numero sconosciuto" },
                                fontSize = 24.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val num = callState.callerNumber
                            if (!num.isNullOrBlank() && num != callState.callerName) {
                                Text(
                                    text = num,
                                    fontSize = 16.sp,
                                    color = Color.White.copy(alpha = 0.78f),
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            FilledTonalButton(
                                onClick = onReject,
                                shape = RoundedCornerShape(18.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFFEF4444),
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .sizeIn(minWidth = 56.dp, minHeight = 56.dp),
                            ) {
                                Text("Rifiuta", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            }
                            FilledTonalButton(
                                onClick = onAnswer,
                                shape = RoundedCornerShape(18.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFF10B981),
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .sizeIn(minWidth = 56.dp, minHeight = 56.dp),
                            ) {
                                Text("Rispondi", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

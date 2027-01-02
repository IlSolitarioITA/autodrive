package com.autodrive.headunit.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.autodrive.headunit.ota.HeadunitOtaState
import com.autodrive.headunit.ota.HeadunitOtaStatus

@Composable
fun CoolwalkOtaBannerOverlay(
    otaState: HeadunitOtaState,
    onAcceptInstall: () -> Unit,
    onDecline: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visible = otaState.status != HeadunitOtaStatus.IDLE && !otaState.bannerDismissed

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp, start = 96.dp, end = 16.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 700.dp),
                shape = RoundedCornerShape(22.dp),
                color = Color(0xFF182438),
                shadowElevation = 10.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val title = when (otaState.status) {
                                HeadunitOtaStatus.READY_TO_INSTALL -> {
                                    val ver = otaState.readyUpdate?.versionName ?: otaState.offer?.versionName ?: ""
                                    "Nuovo aggiornamento v$ver pronto — Installa ora"
                                }

                                HeadunitOtaStatus.OFFER_AVAILABLE -> {
                                    val ver = otaState.availableVersionName
                                    if (!otaState.isPhoneUpToDate) {
                                        "Aggiornamento v$ver bloccato (aggiorna prima il telefono)"
                                    } else {
                                        "Aggiornamento AutoDrive disponibile (v$ver)"
                                    }
                                }

                                HeadunitOtaStatus.RECEIVING -> "Download aggiornamento dal telefono..."
                                HeadunitOtaStatus.VERIFYING -> "Verifica integrità APK..."
                                HeadunitOtaStatus.INSTALLING -> "Installazione aggiornamento..."
                                HeadunitOtaStatus.INSTALLED -> "Aggiornamento completato"
                                HeadunitOtaStatus.ERROR -> "Errore aggiornamento OTA"
                                HeadunitOtaStatus.IDLE -> ""
                            }
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            if (otaState.statusMessage.isNotBlank()) {
                                Text(
                                    text = otaState.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (!otaState.isPhoneUpToDate) Color(0xFFFBBF24) else Color.White.copy(alpha = 0.78f),
                                )
                            }
                        }

                        when (otaState.status) {
                            HeadunitOtaStatus.OFFER_AVAILABLE,
                            HeadunitOtaStatus.READY_TO_INSTALL,
                            -> {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = onDecline) {
                                        Text("Dopo")
                                    }
                                    Button(
                                        onClick = onAcceptInstall,
                                        enabled = otaState.isPhoneUpToDate,
                                    ) {
                                        Text(
                                            if (otaState.status == HeadunitOtaStatus.READY_TO_INSTALL) {
                                                "Installa ora"
                                            } else {
                                                "Scarica e installa"
                                            },
                                        )
                                    }
                                }
                            }

                            HeadunitOtaStatus.ERROR,
                            HeadunitOtaStatus.INSTALLED,
                            -> {
                                OutlinedButton(onClick = onDismiss) {
                                    Text("Chiudi")
                                }
                            }

                            else -> Unit
                        }
                    }

                    if (otaState.status == HeadunitOtaStatus.RECEIVING ||
                        otaState.status == HeadunitOtaStatus.VERIFYING
                    ) {
                        LinearProgressIndicator(
                            progress = { otaState.progress },
                            color = Color(0xFF4ADE80),
                            trackColor = Color.White.copy(alpha = 0.16f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    }
                }
            }
        }
    }
}

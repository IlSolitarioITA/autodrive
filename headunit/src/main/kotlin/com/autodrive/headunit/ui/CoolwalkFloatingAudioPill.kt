package com.autodrive.headunit.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autodrive.headunit.media.HeadunitMediaUiState
import kotlinx.coroutines.delay

@Composable
fun CoolwalkFloatingAudioPill(
    mediaState: HeadunitMediaUiState,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Auto-collapse after 6 seconds of inactivity when expanded.
    LaunchedEffect(expanded, lastInteractionMs) {
        if (expanded) {
            delay(6_000L)
            onExpandedChange(false)
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "pillGlow")
    val glowAlpha by pulseTransition.animateFloat(
        initialValue = if (mediaState.isPlaying) 0.35f else 0.14f,
        targetValue = if (mediaState.isPlaying) 0.85f else 0.24f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "glowAlpha",
    )

    val borderColor = if (mediaState.isPlaying) {
        mediaState.palette.accent.copy(alpha = glowAlpha)
    } else {
        CoolwalkPalette.GlassBorderColor
    }

    Surface(
        modifier = modifier.animateContentSize(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        ),
        shape = CoolwalkPalette.PillShape,
        color = Color(0xEB151922),
        border = BorderStroke(width = if (mediaState.isPlaying) 1.5.dp else 1.dp, color = borderColor),
        shadowElevation = 14.dp,
    ) {
        AnimatedContent(
            targetState = expanded,
            transitionSpec = {
                (fadeIn(tween(200)) + scaleIn(initialScale = 0.92f, animationSpec = tween(220)))
                    .togetherWith(fadeOut(tween(140)))
            },
            label = "floatingAudioPill",
        ) { isOpen ->
            if (!isOpen) {
                // Compact state: circular artwork / music emblem with gentle glow
                Box(
                    modifier = Modifier
                        .clickable {
                            lastInteractionMs = System.currentTimeMillis()
                            onExpandedChange(true)
                        }
                        .padding(6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PillArtworkThumb(
                        mediaState = mediaState,
                        sizeDp = 46,
                    )
                }
            } else {
                // Expanded state: artwork + title/artist + Prev / PlayPause / Next
                Row(
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier.clickable {
                            onExpandedChange(false)
                        },
                    ) {
                        PillArtworkThumb(
                            mediaState = mediaState,
                            sizeDp = 44,
                        )
                    }

                    Column(
                        modifier = Modifier.widthIn(min = 110.dp, max = 190.dp),
                    ) {
                        Text(
                            text = mediaState.title.ifBlank { "Nessun brano" },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = CoolwalkPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = mediaState.artist.ifBlank { "Audio pronto" },
                            style = MaterialTheme.typography.labelSmall,
                            color = CoolwalkPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    IconButton(
                        onClick = {
                            lastInteractionMs = System.currentTimeMillis()
                            onPrev()
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = CoolwalkIcons.SkipPrevious,
                            contentDescription = "Precedente",
                            tint = CoolwalkPalette.TextPrimary,
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    Surface(
                        onClick = {
                            lastInteractionMs = System.currentTimeMillis()
                            onPlayPause()
                        },
                        shape = CircleShape,
                        color = CoolwalkPalette.AccentCyan,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (mediaState.isPlaying) CoolwalkIcons.Pause else CoolwalkIcons.Play,
                                contentDescription = if (mediaState.isPlaying) "Pausa" else "Play",
                                tint = CoolwalkPalette.CarbonBackground,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            lastInteractionMs = System.currentTimeMillis()
                            onNext()
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = CoolwalkIcons.SkipNext,
                            contentDescription = "Successivo",
                            tint = CoolwalkPalette.TextPrimary,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PillArtworkThumb(
    mediaState: HeadunitMediaUiState,
    sizeDp: Int,
) {
    val bmp = mediaState.artworkBitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = mediaState.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape),
        )
    } else {
        Box(
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(CoolwalkPalette.AccentBlue.copy(alpha = 0.25f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = CoolwalkIcons.MusicNote,
                contentDescription = "Musica",
                tint = CoolwalkPalette.AccentCyan,
                modifier = Modifier.size((sizeDp * 0.52f).dp),
            )
        }
    }
}

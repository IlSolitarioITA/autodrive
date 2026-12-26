package com.autodrive.headunit.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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

/**
 * Compact floating mini-music pill shown at the bottom in Map Full-Screen mode.
 * Displays artwork thumbnail, marquee scrolling title, 56dp Play/Pause & Next controls;
 * tapping the artwork/title area immediately reopens the split side panel.
 */
@Composable
fun CoolwalkFloatingAudioPill(
    mediaState: HeadunitMediaUiState,
    @Suppress("UNUSED_PARAMETER") expanded: Boolean = true,
    @Suppress("UNUSED_PARAMETER") onExpandedChange: (Boolean) -> Unit = {},
    onOpenSidePanel: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onPrev: () -> Unit = {},
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
        modifier = modifier,
        shape = CoolwalkPalette.PillShape,
        color = Color(0xF0111622),
        border = BorderStroke(width = if (mediaState.isPlaying) 1.5.dp else 1.dp, color = borderColor),
        shadowElevation = 14.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Tappable artwork + marquee title to reopen the split music panel
            Row(
                modifier = Modifier
                    .clip(CoolwalkPalette.PillShape)
                    .clickable(onClick = onOpenSidePanel)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PillArtworkThumb(
                    mediaState = mediaState,
                    sizeDp = 44,
                )
                Column(
                    modifier = Modifier.widthIn(min = 100.dp, max = 180.dp),
                ) {
                    Text(
                        text = mediaState.title.ifBlank { "Nessun brano" },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = CoolwalkPalette.TextPrimary,
                        maxLines = 1,
                        modifier = Modifier.basicMarquee(),
                    )
                    Text(
                        text = mediaState.artist.ifBlank { "Tocca per aprire" },
                        style = MaterialTheme.typography.labelSmall,
                        color = CoolwalkPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // 56dp minimum driving-safe touch targets for Play/Pause and Next
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 56.dp, minHeight = 56.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onPlayPause),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = CoolwalkPalette.AccentCyan,
                    modifier = Modifier.size(46.dp),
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
            }

            IconButton(
                onClick = onNext,
                modifier = Modifier.sizeIn(minWidth = 56.dp, minHeight = 56.dp),
            ) {
                Icon(
                    imageVector = CoolwalkIcons.SkipNext,
                    contentDescription = "Successivo",
                    tint = CoolwalkPalette.TextPrimary,
                    modifier = Modifier.size(26.dp),
                )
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

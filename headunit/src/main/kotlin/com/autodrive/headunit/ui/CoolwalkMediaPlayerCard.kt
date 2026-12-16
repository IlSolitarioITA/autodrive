package com.autodrive.headunit.ui

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autodrive.headunit.media.HeadunitMediaUiState
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun CoolwalkMediaPlayerCard(
    mediaState: HeadunitMediaUiState,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onSetVolume: (Int) -> Unit,
    onToggleFavorite: () -> Unit,
    onUnlockMcuAudio: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgStart by animateColorAsState(
        targetValue = mediaState.palette.backgroundStart,
        animationSpec = tween(durationMillis = 650),
        label = "bgStart",
    )
    val bgEnd by animateColorAsState(
        targetValue = mediaState.palette.backgroundEnd,
        animationSpec = tween(durationMillis = 650),
        label = "bgEnd",
    )
    val accent by animateColorAsState(
        targetValue = mediaState.palette.accent,
        animationSpec = tween(durationMillis = 650),
        label = "accent",
    )
    val artworkScale by animateFloatAsState(
        targetValue = if (mediaState.isPlaying) 1f else 0.93f,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "artworkScale",
    )

    // Smooth local progress ticker between WebSocket MediaState updates while playing.
    var livePositionMs by remember(mediaState.positionMs, mediaState.lastSyncedAtMs) {
        mutableLongStateOf(mediaState.positionMs)
    }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(mediaState.isPlaying, mediaState.positionMs, mediaState.lastSyncedAtMs, mediaState.durationMs) {
        livePositionMs = mediaState.positionMs
        while (mediaState.isPlaying) {
            delay(500L)
            if (!isScrubbing) {
                val elapsed = (System.currentTimeMillis() - mediaState.lastSyncedAtMs).coerceAtLeast(0L)
                val projected = mediaState.positionMs + elapsed
                livePositionMs = if (mediaState.durationMs > 0L) {
                    projected.coerceIn(0L, mediaState.durationMs)
                } else {
                    projected
                }
            }
        }
    }

    val durationMs = mediaState.durationMs.coerceAtLeast(0L)
    val sliderValue = if (isScrubbing) {
        scrubFraction
    } else if (durationMs > 0L) {
        (livePositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val displayedPositionMs = if (isScrubbing) {
        (scrubFraction * durationMs).toLong()
    } else {
        livePositionMs
    }

    Surface(
        modifier = modifier.clip(CoolwalkPalette.CardShape),
        shape = CoolwalkPalette.CardShape,
        color = CoolwalkPalette.ElevatedSurface,
        border = CoolwalkPalette.GlassBorder,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Adaptive blurred album artwork atmospheric backdrop.
            val bitmap = mediaState.artworkBitmap
            if (bitmap != null) {
                val blurModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Modifier.blur(32.dp)
                } else {
                    Modifier
                }
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(blurModifier)
                        .alpha(0.32f),
                )
            }

            // Smooth adaptive gradient scrim extracted from album artwork.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                bgStart.copy(alpha = 0.88f),
                                bgEnd.copy(alpha = 0.96f),
                            ),
                        ),
                    ),
            )

            if (isExpanded) {
                ExpandedMediaContent(
                    mediaState = mediaState,
                    accent = accent,
                    artworkScale = artworkScale,
                    sliderValue = sliderValue,
                    displayedPositionMs = displayedPositionMs,
                    durationMs = durationMs,
                    onScrubChange = { frac ->
                        isScrubbing = true
                        scrubFraction = frac
                    },
                    onScrubFinished = {
                        isScrubbing = false
                        if (durationMs > 0L) {
                            onSeek((scrubFraction * durationMs).toLong())
                        }
                    },
                    onToggleExpand = onToggleExpand,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                    onPrev = onPrev,
                    onVolumeUp = onVolumeUp,
                    onVolumeDown = onVolumeDown,
                    onSetVolume = onSetVolume,
                    onToggleFavorite = onToggleFavorite,
                    onUnlockMcuAudio = onUnlockMcuAudio,
                )
            } else {
                CompactMediaContent(
                    mediaState = mediaState,
                    accent = accent,
                    artworkScale = artworkScale,
                    sliderValue = sliderValue,
                    displayedPositionMs = displayedPositionMs,
                    durationMs = durationMs,
                    onScrubChange = { frac ->
                        isScrubbing = true
                        scrubFraction = frac
                    },
                    onScrubFinished = {
                        isScrubbing = false
                        if (durationMs > 0L) {
                            onSeek((scrubFraction * durationMs).toLong())
                        }
                    },
                    onToggleExpand = onToggleExpand,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                    onPrev = onPrev,
                    onVolumeUp = onVolumeUp,
                    onVolumeDown = onVolumeDown,
                    onSetVolume = onSetVolume,
                    onToggleFavorite = onToggleFavorite,
                    onUnlockMcuAudio = onUnlockMcuAudio,
                )
            }
        }
    }
}

@Composable
private fun CompactMediaContent(
    mediaState: HeadunitMediaUiState,
    accent: Color,
    artworkScale: Float,
    sliderValue: Float,
    displayedPositionMs: Long,
    durationMs: Long,
    onScrubChange: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    onToggleExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onSetVolume: (Int) -> Unit,
    onToggleFavorite: () -> Unit,
    onUnlockMcuAudio: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ArtworkBox(
                mediaState = mediaState,
                accent = accent,
                modifier = Modifier
                    .size(88.dp)
                    .scale(artworkScale),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = mediaState.title.ifBlank { "Nessun brano in riproduzione" },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = mediaState.artist.ifBlank { "Collega il telefono e avvia la musica" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (mediaState.album.isNotBlank()) {
                    Text(
                        text = mediaState.album,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.56f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onToggleExpand) {
                Icon(
                    imageVector = CoolwalkIcons.Fullscreen,
                    contentDescription = "Expand Player",
                    tint = Color.White.copy(alpha = 0.85f),
                )
            }
        }

        ProgressSection(
            sliderValue = sliderValue,
            displayedPositionMs = displayedPositionMs,
            durationMs = durationMs,
            accent = accent,
            onScrubChange = onScrubChange,
            onScrubFinished = onScrubFinished,
        )

        TransportRow(
            isPlaying = mediaState.isPlaying,
            isFavorite = mediaState.isFavorite,
            accent = accent,
            onToggleFavorite = onToggleFavorite,
            onPrev = onPrev,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onUnlockMcuAudio = onUnlockMcuAudio,
        )

        VolumeControlBar(
            volume = mediaState.volume,
            maxVolume = mediaState.maxVolume,
            accent = accent,
            onVolumeDown = onVolumeDown,
            onVolumeUp = onVolumeUp,
            onSetVolume = onSetVolume,
        )
    }
}

@Composable
private fun ExpandedMediaContent(
    mediaState: HeadunitMediaUiState,
    accent: Color,
    artworkScale: Float,
    sliderValue: Float,
    displayedPositionMs: Long,
    durationMs: Long,
    onScrubChange: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    onToggleExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onSetVolume: (Int) -> Unit,
    onToggleFavorite: () -> Unit,
    onUnlockMcuAudio: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkBox(
            mediaState = mediaState,
            accent = accent,
            modifier = Modifier
                .fillMaxHeight(0.84f)
                .aspectRatio(1f)
                .scale(artworkScale),
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mediaState.title.ifBlank { "Nessun brano in riproduzione" },
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = mediaState.artist.ifBlank { "Collega il telefono e avvia la musica" },
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White.copy(alpha = 0.80f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (mediaState.album.isNotBlank()) {
                        Text(
                            text = mediaState.album,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.58f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onToggleExpand) {
                    Icon(
                        imageVector = CoolwalkIcons.SplitScreen,
                        contentDescription = "Split Screen",
                        tint = Color.White.copy(alpha = 0.85f),
                    )
                }
            }

            ProgressSection(
                sliderValue = sliderValue,
                displayedPositionMs = displayedPositionMs,
                durationMs = durationMs,
                accent = accent,
                onScrubChange = onScrubChange,
                onScrubFinished = onScrubFinished,
            )

            TransportRow(
                isPlaying = mediaState.isPlaying,
                isFavorite = mediaState.isFavorite,
                accent = accent,
                onToggleFavorite = onToggleFavorite,
                onPrev = onPrev,
                onPlayPause = onPlayPause,
                onNext = onNext,
                onUnlockMcuAudio = onUnlockMcuAudio,
                large = true,
            )

            VolumeControlBar(
                volume = mediaState.volume,
                maxVolume = mediaState.maxVolume,
                accent = accent,
                onVolumeDown = onVolumeDown,
                onVolumeUp = onVolumeUp,
                onSetVolume = onSetVolume,
            )
        }
    }
}

@Composable
private fun ArtworkBox(
    mediaState: HeadunitMediaUiState,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = mediaState.artworkBitmap,
        transitionSpec = {
            (fadeIn(tween(350)) + scaleIn(initialScale = 0.94f, animationSpec = tween(350)))
                .togetherWith(fadeOut(tween(250)))
        },
        label = "artworkCrossfade",
        modifier = modifier.clip(RoundedCornerShape(22.dp)),
    ) { bitmap ->
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = mediaState.album.ifBlank { "Album Artwork" },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(accent.copy(alpha = 0.20f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = CoolwalkIcons.MusicNote,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(44.dp),
                )
            }
        }
    }
}

@Composable
private fun ProgressSection(
    sliderValue: Float,
    displayedPositionMs: Long,
    durationMs: Long,
    accent: Color,
    onScrubChange: (Float) -> Unit,
    onScrubFinished: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = sliderValue,
            onValueChange = onScrubChange,
            onValueChangeFinished = onScrubFinished,
            enabled = durationMs > 0L,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.20f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatDuration(displayedPositionMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.72f),
            )
            Text(
                text = formatDuration(durationMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.72f),
            )
        }
    }
}

@Composable
private fun TransportRow(
    isPlaying: Boolean,
    isFavorite: Boolean,
    accent: Color,
    onToggleFavorite: () -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onUnlockMcuAudio: () -> Unit,
    large: Boolean = false,
) {
    val playSize = if (large) 72.dp else 62.dp
    val sideSize = if (large) 54.dp else 46.dp

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onToggleFavorite,
            modifier = Modifier.size(sideSize),
        ) {
            Icon(
                imageVector = if (isFavorite) CoolwalkIcons.HeartFilled else CoolwalkIcons.HeartOutline,
                contentDescription = "Preferito",
                tint = if (isFavorite) Color(0xFFFF5C7A) else Color.White.copy(alpha = 0.75f),
                modifier = Modifier.size(26.dp),
            )
        }

        IconButton(
            onClick = onPrev,
            modifier = Modifier.size(sideSize),
        ) {
            Icon(
                imageVector = CoolwalkIcons.SkipPrevious,
                contentDescription = "Precedente",
                tint = Color.White,
                modifier = Modifier.size(32.dp),
            )
        }

        Surface(
            onClick = onPlayPause,
            shape = CircleShape,
            color = accent,
            modifier = Modifier.size(playSize),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isPlaying) CoolwalkIcons.Pause else CoolwalkIcons.Play,
                    contentDescription = if (isPlaying) "Pausa" else "Play",
                    tint = Color(0xFF0A0D12),
                    modifier = Modifier.size(34.dp),
                )
            }
        }

        IconButton(
            onClick = onNext,
            modifier = Modifier.size(sideSize),
        ) {
            Icon(
                imageVector = CoolwalkIcons.SkipNext,
                contentDescription = "Successivo",
                tint = Color.White,
                modifier = Modifier.size(32.dp),
            )
        }

        IconButton(
            onClick = onUnlockMcuAudio,
            modifier = Modifier.size(sideSize),
        ) {
            Icon(
                imageVector = CoolwalkIcons.BluetoothAudio,
                contentDescription = "Sblocca Audio Bluetooth MCU",
                tint = CoolwalkPalette.AccentCyan,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun VolumeControlBar(
    volume: Int,
    maxVolume: Int,
    accent: Color,
    onVolumeDown: () -> Unit,
    onVolumeUp: () -> Unit,
    onSetVolume: (Int) -> Unit,
) {
    val safeMax = maxVolume.coerceAtLeast(1)
    var isDragging by remember { mutableStateOf(false) }
    var sliderPos by remember(safeMax) { mutableFloatStateOf(volume.coerceIn(0, safeMax).toFloat()) }
    var lastAppliedStep by remember(safeMax) { mutableStateOf(volume.coerceIn(0, safeMax)) }

    LaunchedEffect(volume, isDragging) {
        if (!isDragging) {
            val clamped = volume.coerceIn(0, safeMax)
            sliderPos = clamped.toFloat()
            lastAppliedStep = clamped
        }
    }

    val displayedVolume = if (isDragging) {
        kotlin.math.round(sliderPos).toInt().coerceIn(0, safeMax)
    } else {
        volume.coerceIn(0, safeMax)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconButton(onClick = onVolumeDown, modifier = Modifier.size(38.dp)) {
            Icon(
                imageVector = CoolwalkIcons.VolumeDown,
                contentDescription = "Abbassa Volume",
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
        Slider(
            value = sliderPos,
            onValueChange = { raw ->
                isDragging = true
                sliderPos = raw
                val step = kotlin.math.round(raw).toInt().coerceIn(0, safeMax)
                if (step != lastAppliedStep) {
                    lastAppliedStep = step
                    onSetVolume(step)
                }
            },
            onValueChangeFinished = {
                val finalStep = kotlin.math.round(sliderPos).toInt().coerceIn(0, safeMax)
                if (finalStep != lastAppliedStep) {
                    lastAppliedStep = finalStep
                    onSetVolume(finalStep)
                }
                isDragging = false
            },
            valueRange = 0f..safeMax.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.18f),
            ),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "$displayedVolume/$safeMax",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.78f),
        )
        IconButton(onClick = onVolumeUp, modifier = Modifier.size(38.dp)) {
            Icon(
                imageVector = CoolwalkIcons.VolumeUp,
                contentDescription = "Alza Volume",
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

private fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}

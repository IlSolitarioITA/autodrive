package com.autodrive.headunit.ui

import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import com.autodrive.headunit.media.HeadunitMediaUiState
import com.autodrive.headunit.media.MediaLibraryUiState
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@Composable
fun CoolwalkMediaPlayerCard(
    mediaState: HeadunitMediaUiState,
    libraryState: MediaLibraryUiState = MediaLibraryUiState(),
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onOpenMediaLibrary: () -> Unit = {},
    onBrowseLibraryFolder: (mediaId: String, title: String) -> Unit = { _, _ -> },
    onNavigateLibraryBack: () -> Unit = {},
    onPlayLibraryItem: (mediaId: String) -> Unit = {},
    onPlayQueueItem: (queueId: Long, mediaId: String) -> Unit = { _, _ -> },
    onSearchAndPlayMusic: (query: String) -> Unit = {},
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
    // Asynchronous AndroidX Palette extraction from album artwork (darkMuted / dominant, fallback #141923)
    var extractedTint by remember { mutableStateOf(Color(0xFF141923)) }
    LaunchedEffect(mediaState.artworkBitmap) {
        val bmp = mediaState.artworkBitmap
        extractedTint = if (bmp != null && !bmp.isRecycled) {
            withContext(Dispatchers.Default) {
                runCatching {
                    val palette = Palette.from(bmp).generate()
                    val rgb = palette.darkMutedSwatch?.rgb
                        ?: palette.dominantSwatch?.rgb
                        ?: 0xFF141923.toInt()
                    Color(rgb)
                }.getOrDefault(Color(0xFF141923))
            }
        } else {
            Color(0xFF141923)
        }
    }

    val dynamicPaletteColor by animateColorAsState(
        targetValue = extractedTint,
        animationSpec = tween(durationMillis = 650),
        label = "dynamicPaletteColor",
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
    // Runs at 80ms when Lyrics view is open for silky progressive word highlighting.
    var showLyrics by remember { mutableStateOf(false) }
    val swipeThresholdPx = with(LocalDensity.current) { 48.dp.toPx() }

    var livePositionMs by remember(mediaState.positionMs, mediaState.lastSyncedElapsedMs, mediaState.lastSyncedAtMs) {
        mutableLongStateOf(mediaState.positionMs)
    }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(
        mediaState.isPlaying,
        mediaState.positionMs,
        mediaState.lastSyncedElapsedMs,
        mediaState.lastSyncedAtMs,
        mediaState.durationMs,
        showLyrics,
    ) {
        livePositionMs = mediaState.positionMs
        val tickMs = if (showLyrics) 80L else 500L
        while (mediaState.isPlaying) {
            delay(tickMs)
            if (!isScrubbing) {
                val elapsed = if (mediaState.lastSyncedElapsedMs > 0L) {
                    (SystemClock.elapsedRealtime() - mediaState.lastSyncedElapsedMs).coerceAtLeast(0L)
                } else {
                    (System.currentTimeMillis() - mediaState.lastSyncedAtMs).coerceAtLeast(0L)
                }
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

            // Smooth adaptive dark gradient extracted from album artwork via Palette (max 0.35 alpha over #0B0E14).
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0B0E14))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                dynamicPaletteColor.copy(alpha = 0.35f),
                                dynamicPaletteColor.copy(alpha = 0.18f),
                                Color(0xFF0B0E14),
                            ),
                        ),
                    ),
            )

            AnimatedContent(
                targetState = showLyrics,
                transitionSpec = {
                    if (targetState) {
                        (slideInVertically(tween(260)) { it / 3 } + fadeIn(tween(220)))
                            .togetherWith(slideOutVertically(tween(220)) { -it / 5 } + fadeOut(tween(180)))
                    } else {
                        (slideInVertically(tween(260)) { -it / 3 } + fadeIn(tween(220)))
                            .togetherWith(slideOutVertically(tween(220)) { it / 3 } + fadeOut(tween(180)))
                    }
                },
                label = "mediaLyricsTransition",
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (!showLyrics) {
                            Modifier.pointerInput(swipeThresholdPx) {
                                var totalDragY = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { totalDragY = 0f },
                                    onVerticalDrag = { _, dragAmount -> totalDragY += dragAmount },
                                    onDragEnd = {
                                        if (totalDragY < -swipeThresholdPx) {
                                            showLyrics = true
                                        }
                                        totalDragY = 0f
                                    },
                                    onDragCancel = { totalDragY = 0f },
                                )
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) { lyricsOpen ->
                if (lyricsOpen) {
                    SyncedLyricsContent(
                        mediaState = mediaState,
                        livePositionMs = livePositionMs,
                        accent = accent,
                        swipeThresholdPx = swipeThresholdPx,
                        onClose = { showLyrics = false },
                        onPrev = onPrev,
                        onPlayPause = onPlayPause,
                        onNext = onNext,
                        onSeek = onSeek,
                    )
                } else if (isExpanded) {
                    ExpandedMediaContent(
                        mediaState = mediaState,
                        libraryState = libraryState,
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
                        onOpenLyrics = { showLyrics = true },
                        onToggleExpand = onToggleExpand,
                        onOpenMediaLibrary = onOpenMediaLibrary,
                        onBrowseLibraryFolder = onBrowseLibraryFolder,
                        onNavigateLibraryBack = onNavigateLibraryBack,
                        onPlayLibraryItem = onPlayLibraryItem,
                        onPlayQueueItem = onPlayQueueItem,
                        onSearchAndPlayMusic = onSearchAndPlayMusic,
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
                        onOpenLyrics = { showLyrics = true },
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
    onOpenLyrics: () -> Unit,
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
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        // Discreet one-tap "Audio BT" MCU unlock pill on the split card
        Surface(
            onClick = onUnlockMcuAudio,
            shape = CoolwalkPalette.PillShape,
            color = Color.White.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, CoolwalkPalette.GlassBorderColor),
            modifier = Modifier.align(Alignment.TopStart),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = CoolwalkIcons.BluetoothAudio,
                    contentDescription = "Sblocca Audio BT",
                    tint = accent,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "Audio BT",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.9f),
                    maxLines = 1,
                )
            }
        }

        Row(
            modifier = Modifier.align(Alignment.TopEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            IconButton(
                onClick = onOpenLyrics,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = CoolwalkIcons.Lyrics,
                    contentDescription = "Testo brano",
                    tint = if (mediaState.lyrics?.isSynced == true || !mediaState.lyrics?.plainText.isNullOrBlank()) {
                        accent
                    } else {
                        Color.White.copy(alpha = 0.72f)
                    },
                    modifier = Modifier.size(19.dp),
                )
            }
            IconButton(
                onClick = onToggleExpand,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = CoolwalkIcons.Fullscreen,
                    contentDescription = "Espandi Player",
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Centered large album artwork with soft luminous color aura extracted from cover.
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .sizeIn(minWidth = 112.dp, minHeight = 112.dp, maxWidth = 220.dp, maxHeight = 220.dp)
                        .aspectRatio(1f)
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        accent.copy(alpha = 0.42f),
                                        accent.copy(alpha = 0.14f),
                                        Color.Transparent,
                                    ),
                                    center = center,
                                    radius = size.maxDimension * 0.72f,
                                ),
                                radius = size.maxDimension * 0.72f,
                            )
                        }
                        .padding(8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    ArtworkBox(
                        mediaState = mediaState,
                        accent = accent,
                        modifier = Modifier
                            .fillMaxSize()
                            .scale(artworkScale),
                    )
                }
            }

            // Centered track title, artist and album metadata.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = mediaState.title.ifBlank { "Nessun brano in riproduzione" },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = mediaState.artist.ifBlank { "Collega il telefono e avvia la musica" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.82f),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (mediaState.album.isNotBlank()) {
                    Text(
                        text = mediaState.album,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.58f),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            ProgressSection(
                sliderValue = sliderValue,
                isPlaying = mediaState.isPlaying,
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
}

@Composable
private fun ExpandedMediaContent(
    mediaState: HeadunitMediaUiState,
    libraryState: MediaLibraryUiState,
    accent: Color,
    artworkScale: Float,
    sliderValue: Float,
    displayedPositionMs: Long,
    durationMs: Long,
    onScrubChange: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    onOpenLyrics: () -> Unit,
    onToggleExpand: () -> Unit,
    onOpenMediaLibrary: () -> Unit,
    onBrowseLibraryFolder: (mediaId: String, title: String) -> Unit,
    onNavigateLibraryBack: () -> Unit,
    onPlayLibraryItem: (mediaId: String) -> Unit,
    onPlayQueueItem: (queueId: Long, mediaId: String) -> Unit,
    onSearchAndPlayMusic: (query: String) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onSetVolume: (Int) -> Unit,
    onToggleFavorite: () -> Unit,
    onUnlockMcuAudio: () -> Unit,
) {
    var showLibraryPanel by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            onClick = onUnlockMcuAudio,
                            shape = CoolwalkPalette.PillShape,
                            color = Color.White.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, CoolwalkPalette.GlassBorderColor),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = CoolwalkIcons.BluetoothAudio,
                                    contentDescription = "Sblocca Audio BT",
                                    tint = accent,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "Audio BT",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    maxLines = 1,
                                )
                            }
                        }
                        Surface(
                            onClick = {
                                showLibraryPanel = !showLibraryPanel
                                if (showLibraryPanel) {
                                    onOpenMediaLibrary()
                                }
                            },
                            shape = CoolwalkPalette.PillShape,
                            color = if (showLibraryPanel) accent else Color.White.copy(alpha = 0.10f),
                            border = BorderStroke(
                                1.dp,
                                if (showLibraryPanel) accent else CoolwalkPalette.GlassBorderColor,
                            ),
                        ) {
                            Text(
                                text = "Cerca / Coda",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (showLibraryPanel) Color(0xFF0A0D12) else Color.White,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            )
                        }
                        IconButton(onClick = onOpenLyrics) {
                            Icon(
                                imageVector = CoolwalkIcons.Lyrics,
                                contentDescription = "Testo brano",
                                tint = if (mediaState.lyrics?.isSynced == true || !mediaState.lyrics?.plainText.isNullOrBlank()) {
                                    accent
                                } else {
                                    Color.White.copy(alpha = 0.80f)
                                },
                            )
                        }
                        IconButton(onClick = onToggleExpand) {
                            Icon(
                                imageVector = CoolwalkIcons.SplitScreen,
                                contentDescription = "Split Screen",
                                tint = Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }
                }

                ProgressSection(
                    sliderValue = sliderValue,
                    isPlaying = mediaState.isPlaying,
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

        if (showLibraryPanel) {
            MediaLibrarySideOverlay(
                libraryState = libraryState,
                currentTrackTitle = mediaState.title,
                isPlaying = mediaState.isPlaying,
                accent = accent,
                onRefresh = onOpenMediaLibrary,
                onBrowseFolder = onBrowseLibraryFolder,
                onNavigateBack = onNavigateLibraryBack,
                onPlayLibraryItem = { id ->
                    onPlayLibraryItem(id)
                    showLibraryPanel = false
                },
                onPlayQueueItem = { qId, mId ->
                    onPlayQueueItem(qId, mId)
                    showLibraryPanel = false
                },
                onSearchAndPlay = { query ->
                    onSearchAndPlayMusic(query)
                    showLibraryPanel = false
                },
                onClose = { showLibraryPanel = false },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.58f)
                    .padding(16.dp),
            )
        }
    }
}

@Composable
private fun SyncedLyricsContent(
    mediaState: HeadunitMediaUiState,
    livePositionMs: Long,
    accent: Color,
    swipeThresholdPx: Float,
    onClose: () -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
) {
    val lyrics: AutoMessage.MediaLyricsState? = mediaState.lyrics
    val listState = rememberLazyListState()
    var lastManualScrollElapsedMs by remember { mutableLongStateOf(0L) }

    // Detect free manual scrolling by the user and pause auto-scroll for 4 seconds.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start || interaction is DragInteraction.Stop) {
                lastManualScrollElapsedMs = SystemClock.elapsedRealtime()
            }
        }
    }

    val activeIndex = remember(lyrics, livePositionMs) {
        val lines = lyrics?.lines.orEmpty()
        if (lines.isEmpty()) {
            -1
        } else {
            var idx = 0
            for (i in lines.indices) {
                if (lines[i].timeMs <= livePositionMs) {
                    idx = i
                } else {
                    break
                }
            }
            idx
        }
    }

    LaunchedEffect(activeIndex, lyrics?.trackKey) {
        if (activeIndex >= 0 && lyrics?.isSynced == true) {
            val sinceManual = SystemClock.elapsedRealtime() - lastManualScrollElapsedMs
            if (lastManualScrollElapsedMs == 0L || sinceManual >= 4_000L) {
                runCatching {
                    listState.animateScrollToItem(
                        index = (activeIndex - 1).coerceAtLeast(0),
                        scrollOffset = 0,
                    )
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Top swipe-down header + handle
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(swipeThresholdPx) {
                    var totalDragY = 0f
                    detectVerticalDragGestures(
                        onDragStart = { totalDragY = 0f },
                        onVerticalDrag = { _, dragAmount -> totalDragY += dragAmount },
                        onDragEnd = {
                            if (totalDragY > swipeThresholdPx) {
                                onClose()
                            }
                            totalDragY = 0f
                        },
                        onDragCancel = { totalDragY = 0f },
                    )
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .width(42.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.28f)),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mediaState.title.ifBlank { "Testo brano" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (mediaState.artist.isNotBlank()) {
                        Text(
                            text = mediaState.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.68f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Surface(
                    onClick = onClose,
                    shape = CoolwalkPalette.PillShape,
                    color = Color.White.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, CoolwalkPalette.GlassBorderColor),
                ) {
                    Text(
                        text = "Chiudi",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // Main lyrics viewport
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                !mediaState.hasActiveTrack -> {
                    Text(
                        text = "Nessun brano in riproduzione",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White.copy(alpha = 0.55f),
                        textAlign = TextAlign.Center,
                    )
                }

                lyrics == null -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = accent,
                        )
                        Text(
                            text = "Ricerca testo sincronizzato...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.72f),
                        )
                    }
                }

                lyrics.isSynced && lyrics.lines.isNotEmpty() -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 72.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        itemsIndexed(
                            items = lyrics.lines,
                            key = { index, line -> "${line.timeMs}_$index" },
                        ) { index, line ->
                            val isActive = index == activeIndex
                            val dist = abs(index - activeIndex)
                            if (isActive) {
                                val nextLineTimeMs = lyrics.lines.getOrNull(index + 1)?.timeMs
                                    ?: mediaState.durationMs.takeIf { it > line.timeMs }
                                    ?: (line.timeMs + 4_000L)
                                val lineDurationMs = (nextLineTimeMs - line.timeMs).coerceAtLeast(800L)
                                val lineProgress = ((livePositionMs - line.timeMs).toFloat() / lineDurationMs.toFloat())
                                    .coerceIn(0f, 1f)

                                val words = remember(line.text) {
                                    line.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                                }
                                val highlightedCount = if (words.isEmpty()) {
                                    0
                                } else {
                                    ((lineProgress * words.size) + 0.35f).toInt().coerceIn(0, words.size)
                                }

                                val annotated = buildAnnotatedString {
                                    words.forEachIndexed { wIdx, word ->
                                        val wordColor = if (wIdx < highlightedCount) {
                                            Color.White
                                        } else {
                                            Color.White.copy(alpha = 0.42f)
                                        }
                                        withStyle(
                                            SpanStyle(
                                                color = wordColor,
                                                fontWeight = FontWeight.Bold,
                                            ),
                                        ) {
                                            append(word)
                                        }
                                        if (wIdx < words.lastIndex) append(" ")
                                    }
                                }

                                Text(
                                    text = annotated,
                                    fontSize = 21.sp,
                                    lineHeight = 28.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onSeek(line.timeMs) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            } else {
                                val alpha = when (dist) {
                                    1 -> 0.35f
                                    else -> 0.22f
                                }
                                Text(
                                    text = line.text,
                                    fontSize = if (dist == 1) 16.sp else 15.sp,
                                    lineHeight = 22.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White.copy(alpha = alpha),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onSeek(line.timeMs) }
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }

                !lyrics.plainText.isNullOrBlank() -> {
                    val plainLines = remember(lyrics.plainText) {
                        lyrics.plainText.orEmpty().lines().map { it.trim() }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        items(plainLines) { plainLine ->
                            if (plainLine.isEmpty()) {
                                Spacer(modifier = Modifier.height(6.dp))
                            } else {
                                Text(
                                    text = plainLine,
                                    fontSize = 16.sp,
                                    lineHeight = 23.sp,
                                    color = Color.White.copy(alpha = 0.86f),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                else -> {
                    Text(
                        text = "Testo non disponibile per questo brano",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White.copy(alpha = 0.58f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // Compact bottom mini playback bar
        Surface(
            shape = CoolwalkPalette.PillShape,
            color = Color.White.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, CoolwalkPalette.GlassBorderColor),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onPrev, modifier = Modifier.size(42.dp)) {
                    Icon(
                        imageVector = CoolwalkIcons.SkipPrevious,
                        contentDescription = "Precedente",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Surface(
                    onClick = onPlayPause,
                    shape = CircleShape,
                    color = accent,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (mediaState.isPlaying) CoolwalkIcons.Pause else CoolwalkIcons.Play,
                            contentDescription = if (mediaState.isPlaying) "Pausa" else "Riproduci",
                            tint = Color(0xFF0A0D12),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                IconButton(onClick = onNext, modifier = Modifier.size(42.dp)) {
                    Icon(
                        imageVector = CoolwalkIcons.SkipNext,
                        contentDescription = "Successivo",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaLibrarySideOverlay(
    libraryState: MediaLibraryUiState,
    currentTrackTitle: String,
    isPlaying: Boolean,
    accent: Color,
    onRefresh: () -> Unit,
    onBrowseFolder: (mediaId: String, title: String) -> Unit,
    onNavigateBack: () -> Unit,
    onPlayLibraryItem: (mediaId: String) -> Unit,
    onPlayQueueItem: (queueId: Long, mediaId: String) -> Unit,
    onSearchAndPlay: (query: String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeTab by remember { mutableStateOf(0) } // 0 = In Coda, 1 = Cerca & Libreria
    var searchQuery by remember { mutableStateOf("") }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = Color(0xF60E1420),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
        shadowElevation = 18.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Top header: Active App Name + Refresh + Close
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = libraryState.appName.ifBlank { "Musica" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (activeTab == 0) {
                            "Brani in coda"
                        } else {
                            libraryState.currentFolderTitle.ifBlank { "Libreria" }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = onRefresh) {
                        Text("Aggiorna", color = CoolwalkPalette.TextSecondary)
                    }
                    OutlinedButton(onClick = onClose) {
                        Text("Chiudi")
                    }
                }
            }

            // Music Search Bar (2-level smart search: local fuzzy library -> global app search)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color.White.copy(alpha = 0.07f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = CoolwalkIcons.MusicNote,
                        contentDescription = "Cerca musica",
                        tint = accent,
                        modifier = Modifier.size(18.dp),
                    )
                    androidx.compose.foundation.text.BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(accent),
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 8.dp),
                        decorationBox = { innerTextField ->
                            if (searchQuery.isBlank()) {
                                Text(
                                    text = "Cerca canzone o artista...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = CoolwalkPalette.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            innerTextField()
                        },
                    )
                    Surface(
                        onClick = {
                            val clean = searchQuery.trim()
                            if (clean.isNotBlank()) {
                                onSearchAndPlay(clean)
                                searchQuery = ""
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = if (searchQuery.isNotBlank()) accent else Color.White.copy(alpha = 0.08f),
                    ) {
                        Text(
                            text = "Riproduci",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (searchQuery.isNotBlank()) Color(0xFF0A0D12) else CoolwalkPalette.TextSecondary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }

            // Tabs: show only working sections (hide library tab completely if browsing is unsupported/empty)
            val visibleLibraryItems = remember(libraryState.libraryItems) {
                libraryState.libraryItems.filter { it.isPlayable || it.isBrowsable }
            }
            val showLibraryTab = libraryState.supportsBrowsing && visibleLibraryItems.isNotEmpty()
            LaunchedEffect(showLibraryTab) {
                if (!showLibraryTab && activeTab == 1) {
                    activeTab = 0
                }
            }

            if (showLibraryTab) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val tabs = listOf(
                        0 to "In Coda (${libraryState.queueItems.size})",
                        1 to "Libreria",
                    )
                    for ((idx, title) in tabs) {
                        val selected = activeTab == idx
                        Surface(
                            onClick = { activeTab = idx },
                            shape = CoolwalkPalette.PillShape,
                            color = if (selected) accent else Color.White.copy(alpha = 0.08f),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 9.dp, horizontal = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) Color(0xFF0A0D12) else Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            } else {
                Text(
                    text = "In Coda (${libraryState.queueItems.size})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            if (libraryState.loading) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = accent)
                }
            } else if (activeTab == 0) {
                // Tab 0: Modern Queue list with active track indicator
                if (libraryState.queueItems.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Nessun brano nella coda di ${libraryState.appName.ifBlank { "riproduzione" }}.\nUsa la barra di ricerca in alto per riprodurre un brano.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = CoolwalkPalette.TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(libraryState.queueItems, key = { "${it.queueId}_${it.mediaId}" }) { qItem ->
                            val isCurrent = currentTrackTitle.isNotBlank() &&
                                qItem.title.equals(currentTrackTitle, ignoreCase = true)
                            Surface(
                                onClick = { onPlayQueueItem(qItem.queueId, qItem.mediaId) },
                                shape = RoundedCornerShape(16.dp),
                                color = if (isCurrent) accent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f),
                                border = BorderStroke(
                                    1.dp,
                                    if (isCurrent) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.07f),
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (isCurrent) accent else Color.White.copy(alpha = 0.08f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = if (isCurrent && isPlaying) CoolwalkIcons.Play else CoolwalkIcons.MusicNote,
                                            contentDescription = null,
                                            tint = if (isCurrent) Color(0xFF0A0D12) else accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = qItem.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isCurrent) accent else Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (qItem.subtitle.isNotBlank()) {
                                            Text(
                                                text = qItem.subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = CoolwalkPalette.TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    if (isCurrent) {
                                        Surface(
                                            shape = CoolwalkPalette.PillShape,
                                            color = accent.copy(alpha = 0.22f),
                                        ) {
                                            Text(
                                                text = if (isPlaying) "In riproduzione" else "In pausa",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = accent,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Tab 1: Accessible library cards only (never shows blocked/empty folders)
                if (libraryState.parentStack.isNotEmpty()) {
                    Surface(
                        onClick = onNavigateBack,
                        shape = CoolwalkPalette.PillShape,
                        color = Color.White.copy(alpha = 0.08f),
                    ) {
                        Text(
                            text = "← Torna indietro",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
                if (visibleLibraryItems.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Nessun brano disponibile qui. Usa la ricerca in alto.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = CoolwalkPalette.TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(visibleLibraryItems, key = { it.mediaId }) { item ->
                                Surface(
                                    onClick = {
                                        if (item.isPlayable && !item.isBrowsable) {
                                            onPlayLibraryItem(item.mediaId)
                                        } else if (item.isBrowsable) {
                                            onBrowseFolder(item.mediaId, item.title)
                                        } else {
                                            onPlayLibraryItem(item.mediaId)
                                        }
                                    },
                                    shape = RoundedCornerShape(16.dp),
                                    color = Color.White.copy(alpha = 0.05f),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(RoundedCornerShape(11.dp))
                                                .background(
                                                    if (item.isPlayable) accent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.09f),
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = if (item.isPlayable) CoolwalkIcons.Play else CoolwalkIcons.MusicNote,
                                                contentDescription = null,
                                                tint = if (item.isPlayable) accent else Color.White,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color.White,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (item.subtitle.isNotBlank()) {
                                                Text(
                                                    text = item.subtitle,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = CoolwalkPalette.TextSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        if (item.isBrowsable && item.isPlayable) {
                                            Surface(
                                                onClick = { onPlayLibraryItem(item.mediaId) },
                                                shape = CoolwalkPalette.PillShape,
                                                color = accent.copy(alpha = 0.22f),
                                            ) {
                                                Text(
                                                    text = "Play",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = accent,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                )
                                            }
                                        } else if (item.isBrowsable) {
                                            Text(
                                                text = "›",
                                                color = CoolwalkPalette.TextSecondary,
                                                style = MaterialTheme.typography.titleLarge,
                                            )
                                        }
                                    }
                                }
                            }
                    }
                }
            }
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
    isPlaying: Boolean,
    displayedPositionMs: Long,
    durationMs: Long,
    accent: Color,
    onScrubChange: (Float) -> Unit,
    onScrubFinished: () -> Unit,
) {
    val canSeek = durationMs > 0L
    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = sliderValue.coerceIn(0f, 1f),
            onValueChange = { fraction ->
                if (canSeek) onScrubChange(fraction.coerceIn(0f, 1f))
            },
            onValueChangeFinished = {
                if (canSeek) onScrubFinished()
            },
            enabled = canSeek,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = if (canSeek) accent else Color.White.copy(alpha = 0.25f),
                activeTrackColor = if (canSeek) accent else Color.White.copy(alpha = 0.25f),
                inactiveTrackColor = Color.White.copy(alpha = 0.18f),
                disabledThumbColor = Color.White.copy(alpha = 0.22f),
                disabledActiveTrackColor = Color.White.copy(alpha = 0.22f),
                disabledInactiveTrackColor = Color.White.copy(alpha = 0.12f),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatDuration(displayedPositionMs),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = Color.White.copy(alpha = 0.72f),
            )
            Text(
                text = formatDuration(durationMs),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = Color.White.copy(alpha = 0.72f),
            )
        }
    }
}

@Composable
private fun WaveformSeekBar(
    progress: Float,
    isPlaying: Boolean,
    enabled: Boolean,
    accentColor: Color,
    onScrubChange: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clampedProgress = progress.coerceIn(0f, 1f)
    val amplitudeFactor by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = tween(durationMillis = 420),
        label = "waveformAmplitude",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "waveformSeek")
    val primaryPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "primaryPhase",
    )
    val rhythmModPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_850, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "rhythmModPhase",
    )

    Canvas(
        modifier = modifier
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    val fraction = (offset.x / width).coerceIn(0f, 1f)
                    onScrubChange(fraction)
                    onScrubFinished()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        onScrubChange((offset.x / width).coerceIn(0f, 1f))
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        onScrubChange((change.position.x / width).coerceIn(0f, 1f))
                    },
                    onDragEnd = { onScrubFinished() },
                    onDragCancel = { onScrubFinished() },
                )
            },
    ) {
        val thumbRadius = 7.dp.toPx()
        val trackStart = thumbRadius
        val trackEnd = (size.width - thumbRadius).coerceAtLeast(trackStart)
        val trackWidth = (trackEnd - trackStart).coerceAtLeast(1f)
        val centerY = size.height / 2f
        val activeX = trackStart + trackWidth * clampedProgress

        // Inactive (remaining) thin semi-transparent track
        drawLine(
            color = Color.White.copy(alpha = 0.22f),
            start = Offset(activeX, centerY),
            end = Offset(trackEnd, centerY),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round,
        )

        // Active (played) multi-harmonic dynamic sine wave
        val activeLength = (activeX - trackStart).coerceAtLeast(0f)
        if (activeLength > 1f) {
            val maxAmp = (size.height * 0.34f) * amplitudeFactor
            val rhythmPulse = 0.72f + 0.28f * sin(rhythmModPhase).toFloat()
            val effectiveAmp = maxAmp * rhythmPulse
            val stepPx = 3f
            val path = Path()

            var x = 0f
            var first = true
            while (x <= activeLength) {
                val edgeTaper = (
                    (x / 18f).coerceIn(0f, 1f) *
                        ((activeLength - x) / 18f).coerceIn(0f, 1f)
                    )
                val h1 = sin(x * 0.095f - primaryPhase).toFloat()
                val h2 = sin(x * 0.19f + primaryPhase * 1.45f).toFloat()
                val h3 = sin(x * 0.048f - rhythmModPhase * 2.0f).toFloat()
                val combined = 0.58f * h1 + 0.28f * h2 + 0.14f * h3
                val y = centerY + combined * effectiveAmp * edgeTaper

                if (first) {
                    path.moveTo(trackStart + x, y)
                    first = false
                } else {
                    path.lineTo(trackStart + x, y)
                }
                x += stepPx
            }
            path.lineTo(activeX, centerY)

            drawPath(
                path = path,
                color = accentColor,
                style = Stroke(
                    width = 3.4.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }

        // Glowing thumb at current playback position
        drawCircle(
            color = accentColor.copy(alpha = 0.28f),
            radius = thumbRadius * 1.55f,
            center = Offset(activeX, centerY),
        )
        drawCircle(
            color = accentColor,
            radius = thumbRadius,
            center = Offset(activeX, centerY),
        )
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
    val sideSize = if (large) 60.dp else 56.dp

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
    var dragValue by remember(safeMax) { mutableFloatStateOf(volume.coerceIn(0, safeMax).toFloat()) }
    var lastAppliedStep by remember(safeMax) { mutableStateOf(volume.coerceIn(0, safeMax)) }

    // Only sync external volume updates when the user is NOT actively dragging the slider.
    val effectiveSliderValue = if (isDragging) {
        dragValue
    } else {
        volume.coerceIn(0, safeMax).toFloat()
    }

    val displayedVolume = if (isDragging) {
        kotlin.math.round(dragValue).toInt().coerceIn(0, safeMax)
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
            value = effectiveSliderValue,
            onValueChange = { raw ->
                isDragging = true
                dragValue = raw
                val step = kotlin.math.round(raw).toInt().coerceIn(0, safeMax)
                if (step != lastAppliedStep) {
                    lastAppliedStep = step
                    onSetVolume(step)
                }
            },
            onValueChangeFinished = {
                val finalStep = kotlin.math.round(dragValue).toInt().coerceIn(0, safeMax)
                lastAppliedStep = finalStep
                onSetVolume(finalStep)
                isDragging = false
            },
            valueRange = 0f..safeMax.toFloat(),
            steps = (safeMax - 1).coerceAtLeast(0),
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

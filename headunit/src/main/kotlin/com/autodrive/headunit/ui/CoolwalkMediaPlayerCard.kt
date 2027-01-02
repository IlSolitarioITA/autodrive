package com.autodrive.headunit.ui

import android.content.Context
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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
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
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private const val LYRICS_PREFS_NAME = "headunit_lyrics_prefs"
private const val KEY_LYRICS_OFFSET_MS = "lyrics_offset_ms"
private const val DEFAULT_LYRICS_OFFSET_MS = -350L // Bluetooth A2DP audio latency compensation
private const val LYRICS_OFFSET_STEP_MS = 500L
private const val MIN_LYRICS_OFFSET_MS = -5_000L
private const val MAX_LYRICS_OFFSET_MS = 5_000L
private const val DOUBLE_TAP_MIN_MS = 60L
private const val DOUBLE_TAP_MAX_MS = 320L
private const val DOUBLE_TAP_COOLDOWN_MS = 650L
private const val DOUBLE_TAP_MAX_DIST_DP = 56f
private const val DOUBLE_TAP_DRAG_SLOP_DP = 16f

@Composable
fun CoolwalkMediaPlayerCard(
    mediaState: HeadunitMediaUiState,
    libraryState: MediaLibraryUiState = MediaLibraryUiState(),
    isExpanded: Boolean,
    isKaraokeFullScreen: Boolean = false,
    isCarAudioActive: Boolean = true,
    showLyrics: Boolean? = null,
    onShowLyricsChange: ((Boolean) -> Unit)? = null,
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
    // Runs at 50ms when Lyrics view is open for silky progressive word highlighting.
    val context = LocalContext.current
    val lyricsPrefs = remember(context) {
        context.getSharedPreferences(LYRICS_PREFS_NAME, Context.MODE_PRIVATE)
    }
    var lyricsOffsetMs by remember(lyricsPrefs) {
        mutableLongStateOf(lyricsPrefs.getLong(KEY_LYRICS_OFFSET_MS, DEFAULT_LYRICS_OFFSET_MS))
    }
    fun updateLyricsOffset(nextOffsetMs: Long) {
        val clamped = nextOffsetMs.coerceIn(MIN_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)
        lyricsOffsetMs = clamped
        lyricsPrefs.edit().putLong(KEY_LYRICS_OFFSET_MS, clamped).apply()
    }

    var internalShowLyrics by remember { mutableStateOf(false) }
    val activeShowLyrics = showLyrics ?: internalShowLyrics
    val setShowLyrics: (Boolean) -> Unit = { next ->
        if (onShowLyricsChange != null) {
            onShowLyricsChange(next)
        } else {
            internalShowLyrics = next
        }
    }
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 48.dp.toPx() }
    val doubleTapMaxDistPx = with(density) { DOUBLE_TAP_MAX_DIST_DP.dp.toPx() }
    val doubleTapDragSlopPx = with(density) { DOUBLE_TAP_DRAG_SLOP_DP.dp.toPx() }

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
        activeShowLyrics,
    ) {
        val initialElapsed = if (mediaState.isPlaying && mediaState.lastSyncedElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - mediaState.lastSyncedElapsedMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val initialPos = mediaState.positionMs + initialElapsed
        livePositionMs = if (mediaState.durationMs > 0L) initialPos.coerceIn(0L, mediaState.durationMs) else initialPos
        val tickMs = if (activeShowLyrics) 50L else 500L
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

    val cardShape = if (isKaraokeFullScreen) RoundedCornerShape(0.dp) else CoolwalkPalette.CardShape
    Surface(
        modifier = modifier
            .clip(cardShape)
            .antiBumpDoubleTap(
                maxDistPx = doubleTapMaxDistPx,
                dragSlopPx = doubleTapDragSlopPx,
                onDoubleTap = onToggleExpand,
            ),
        shape = cardShape,
        color = CoolwalkPalette.ElevatedSurface,
        border = if (isKaraokeFullScreen) null else CoolwalkPalette.GlassBorder,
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
                targetState = activeShowLyrics,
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
                        if (!activeShowLyrics) {
                            Modifier.pointerInput(swipeThresholdPx) {
                                var totalDragY = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { totalDragY = 0f },
                                    onVerticalDrag = { _, dragAmount -> totalDragY += dragAmount },
                                    onDragEnd = {
                                        if (totalDragY < -swipeThresholdPx) {
                                            setShowLyrics(true)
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
                        sliderValue = sliderValue,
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
                        lyricsOffsetMs = lyricsOffsetMs,
                        onAdjustOffsetMs = { delta -> updateLyricsOffset(lyricsOffsetMs + delta) },
                        onResetOffset = { updateLyricsOffset(DEFAULT_LYRICS_OFFSET_MS) },
                        isFullScreen = isKaraokeFullScreen,
                        accent = accent,
                        swipeThresholdPx = swipeThresholdPx,
                        onCloseLyrics = { setShowLyrics(false) },
                        onToggleFullScreen = onToggleExpand,
                        onPrev = onPrev,
                        onPlayPause = onPlayPause,
                        onNext = onNext,
                        onSeek = onSeek,
                    )
                } else if (isExpanded) {
                    ExpandedMediaContent(
                        mediaState = mediaState,
                        libraryState = libraryState,
                        isKaraokeFullScreen = isKaraokeFullScreen,
                        isCarAudioActive = isCarAudioActive,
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
                        onOpenLyrics = { setShowLyrics(true) },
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
                        isCarAudioActive = isCarAudioActive,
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
                        onOpenLyrics = { setShowLyrics(true) },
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
    isCarAudioActive: Boolean = true,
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
        // Discreet one-tap "Audio BT" MCU unlock pill (highlighted in amber if audio was hijacked by another BT device)
        Surface(
            onClick = onUnlockMcuAudio,
            shape = CoolwalkPalette.PillShape,
            color = if (isCarAudioActive) Color.White.copy(alpha = 0.08f) else Color(0xFF45280B),
            border = BorderStroke(
                1.dp,
                if (isCarAudioActive) CoolwalkPalette.GlassBorderColor else Color(0xFFF59E0B),
            ),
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
                    tint = if (isCarAudioActive) accent else Color(0xFFFBBF24),
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = if (isCarAudioActive) "Audio BT" else "Audio su altro BT — Tocca per ripristinare",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isCarAudioActive) Color.White.copy(alpha = 0.9f) else Color(0xFFFDE68A),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
    isKaraokeFullScreen: Boolean = false,
    isCarAudioActive: Boolean = true,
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
                .padding(horizontal = 32.dp, vertical = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Album cover with soft Palette-tinted radial glow / shadow behind it
            Box(
                modifier = Modifier
                    .fillMaxHeight(0.84f)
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
                    .padding(10.dp),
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

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // Dedicated well-spaced top action chips row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            onClick = onUnlockMcuAudio,
                            shape = CoolwalkPalette.PillShape,
                            color = if (isCarAudioActive) Color.White.copy(alpha = 0.08f) else Color(0xFF45280B),
                            border = BorderStroke(
                                1.dp,
                                if (isCarAudioActive) CoolwalkPalette.GlassBorderColor else Color(0xFFF59E0B),
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = CoolwalkIcons.BluetoothAudio,
                                    contentDescription = "Sblocca Audio BT",
                                    tint = if (isCarAudioActive) accent else Color(0xFFFBBF24),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = if (isCarAudioActive) "Audio BT" else "Audio su altro BT — Tocca per ripristinare",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isCarAudioActive) Color.White else Color(0xFFFDE68A),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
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
                        Surface(
                            onClick = onOpenLyrics,
                            shape = CoolwalkPalette.PillShape,
                            color = accent.copy(alpha = 0.20f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = CoolwalkIcons.Lyrics,
                                    contentDescription = "Testi Karaoke",
                                    tint = accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = if (isKaraokeFullScreen) "Testi Karaoke ↑" else "Testi",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                )
                            }
                        }
                    }
                    Surface(
                        onClick = onToggleExpand,
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, CoolwalkPalette.GlassBorderColor),
                        modifier = Modifier.size(if (isKaraokeFullScreen) 56.dp else 44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = CoolwalkIcons.SplitScreen,
                                contentDescription = if (isKaraokeFullScreen) "Riduci a Split" else "Schermo intero",
                                tint = Color.White.copy(alpha = 0.92f),
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }

                // Prominent track metadata block (29.sp bold title + crisp artist/album)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = mediaState.title.ifBlank { "Nessun brano in riproduzione" },
                        fontSize = 29.sp,
                        lineHeight = 34.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = mediaState.artist.ifBlank { "Collega il telefono e avvia la musica" },
                        fontSize = 18.sp,
                        lineHeight = 23.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.84f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (mediaState.album.isNotBlank()) {
                        Text(
                            text = mediaState.album,
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            color = Color.White.copy(alpha = 0.56f),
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

/**
 * Anti-bump automotive double-tap detector on the Main pointer pass:
 * - Only triggers on unconsumed single-finger taps (so child buttons, sliders, and clickable rows
 *   never accidentally fire double-tap).
 * - Filters interval 60..320ms, max distance < 56dp, drag slop < 16dp, cooldown 650ms.
 */
private fun Modifier.antiBumpDoubleTap(
    maxDistPx: Float,
    dragSlopPx: Float,
    onDoubleTap: () -> Unit,
): Modifier = pointerInput(maxDistPx, dragSlopPx, onDoubleTap) {
    var lastTapUpMs = 0L
    var lastTapUpX = 0f
    var lastTapUpY = 0f
    var lastToggleMs = 0L

    awaitPointerEventScope {
        while (true) {
            val downEvent = awaitPointerEvent(PointerEventPass.Main)
            val pressedChanges = downEvent.changes.filter { it.pressed }
            if (pressedChanges.size != 1) continue
            val downChange = pressedChanges.first()
            if (downChange.previousPressed || downChange.isConsumed) continue

            val downX = downChange.position.x
            val downY = downChange.position.y
            var gestureValid = true

            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                if (event.changes.size > 1) {
                    gestureValid = false
                }
                val change = event.changes.firstOrNull { it.id == downChange.id } ?: break
                if (change.isConsumed) {
                    gestureValid = false
                }
                val moved = hypot(change.position.x - downX, change.position.y - downY)
                if (moved > dragSlopPx) {
                    gestureValid = false
                }
                if (!change.pressed) {
                    if (gestureValid && !change.isConsumed) {
                        val now = SystemClock.elapsedRealtime()
                        val dt = now - lastTapUpMs
                        val dist = hypot(change.position.x - lastTapUpX, change.position.y - lastTapUpY)
                        if (lastTapUpMs > 0L &&
                            dt in DOUBLE_TAP_MIN_MS..DOUBLE_TAP_MAX_MS &&
                            dist < maxDistPx &&
                            (now - lastToggleMs) >= DOUBLE_TAP_COOLDOWN_MS
                        ) {
                            lastToggleMs = now
                            lastTapUpMs = 0L
                            onDoubleTap()
                        } else {
                            lastTapUpMs = now
                            lastTapUpX = change.position.x
                            lastTapUpY = change.position.y
                        }
                    }
                    break
                }
            }
        }
    }
}

/**
 * Dynamically computes the largest readable font size for a lyric line using [rememberTextMeasurer]
 * so that:
 * 1. Full-Screen Karaoke active line scales up to 54.sp (min 22.sp), adjacent lines 68%.
 * 2. Split-Screen active line scales up to 32.sp (min 16.sp), adjacent lines 72%.
 * 3. No single word is ever broken mid-word across lines, total height <= 42% of viewport height,
 *    and line count <= 2 (or 3 for very long verses) with zero visual overflow.
 */
@Composable
private fun AutoSizedLyricText(
    text: String,
    annotatedString: AnnotatedString?,
    isActive: Boolean,
    isFullScreen: Boolean,
    maxWidthPx: Int,
    maxHeightPx: Int,
    color: Color,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val safeWidthPx = maxWidthPx.coerceAtLeast(80)
    val safeHeightPx = maxHeightPx.coerceAtLeast(80)

    val optimalFontSp = remember(text, safeWidthPx, safeHeightPx, isActive, isFullScreen) {
        val activeMaxSp = if (isFullScreen) 54 else 32
        val activeMinSp = if (isFullScreen) 22 else 16
        val ratio = if (isFullScreen) 0.68f else 0.72f
        val maxSp = if (isActive) activeMaxSp else (activeMaxSp * ratio).roundToInt()
        val minSp = if (isActive) activeMinSp else (activeMinSp * ratio).roundToInt().coerceAtLeast(13)

        val longestWord = text.trim().split(Regex("\\s+")).maxByOrNull { it.length }.orEmpty()
        val maxAllowedLines = if (text.length > 52) 3 else 2
        val maxAllowedHeightPx = (safeHeightPx * 0.42f).roundToInt().coerceAtLeast(48)

        var chosen = minSp
        var candidate = maxSp
        while (candidate >= minSp) {
            val style = TextStyle(
                fontSize = candidate.sp,
                lineHeight = (candidate * 1.18f).sp,
                fontWeight = fontWeight,
                textAlign = TextAlign.Center,
            )
            // Guarantee the longest single word fits on one line without mid-word wrapping.
            val wordFits = if (longestWord.isNotEmpty()) {
                val wordLayout = textMeasurer.measure(
                    text = longestWord,
                    style = style,
                    maxLines = 1,
                    softWrap = false,
                    constraints = Constraints(maxWidth = safeWidthPx),
                )
                !wordLayout.hasVisualOverflow && wordLayout.size.width <= safeWidthPx
            } else {
                true
            }

            if (wordFits) {
                val fullLayout = textMeasurer.measure(
                    text = text,
                    style = style,
                    maxLines = maxAllowedLines,
                    softWrap = true,
                    constraints = Constraints(maxWidth = safeWidthPx),
                )
                if (!fullLayout.hasVisualOverflow &&
                    fullLayout.lineCount <= maxAllowedLines &&
                    fullLayout.size.height <= maxAllowedHeightPx
                ) {
                    chosen = candidate
                    break
                }
            }
            candidate -= 2
        }
        chosen
    }

    val lineHeightSp = (optimalFontSp * 1.18f).sp
    if (annotatedString != null) {
        Text(
            text = annotatedString,
            fontSize = optimalFontSp.sp,
            lineHeight = lineHeightSp,
            textAlign = TextAlign.Center,
            softWrap = true,
            modifier = modifier,
        )
    } else {
        Text(
            text = text,
            fontSize = optimalFontSp.sp,
            lineHeight = lineHeightSp,
            fontWeight = fontWeight,
            color = color,
            textAlign = TextAlign.Center,
            softWrap = true,
            modifier = modifier,
        )
    }
}

@Composable
private fun SyncedLyricsContent(
    mediaState: HeadunitMediaUiState,
    livePositionMs: Long,
    sliderValue: Float,
    durationMs: Long,
    onScrubChange: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    lyricsOffsetMs: Long,
    onAdjustOffsetMs: (Long) -> Unit,
    onResetOffset: () -> Unit,
    isFullScreen: Boolean,
    accent: Color,
    swipeThresholdPx: Float,
    onCloseLyrics: () -> Unit,
    onToggleFullScreen: () -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
) {
    val lyrics: AutoMessage.MediaLyricsState? = mediaState.lyrics
    val listState = rememberLazyListState()
    var lastManualScrollElapsedMs by remember { mutableLongStateOf(0L) }
    val effectivePosMs = (livePositionMs + lyricsOffsetMs).coerceAtLeast(0L)

    // Detect free manual scrolling by the user and pause auto-scroll for 4 seconds.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start || interaction is DragInteraction.Stop) {
                lastManualScrollElapsedMs = SystemClock.elapsedRealtime()
            }
        }
    }

    val activeIndex = remember(lyrics, effectivePosMs) {
        val lines = lyrics?.lines.orEmpty()
        if (lines.isEmpty()) {
            -1
        } else {
            var idx = 0
            for (i in lines.indices) {
                if (lines[i].timeMs <= effectivePosMs) {
                    idx = i
                } else {
                    break
                }
            }
            idx
        }
    }

    LaunchedEffect(activeIndex, lyrics?.trackKey, isFullScreen) {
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
            .padding(
                horizontal = if (isFullScreen) 24.dp else 10.dp,
                vertical = if (isFullScreen) 14.dp else 10.dp,
            ),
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
                                onCloseLyrics()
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
                    .width(46.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.30f)),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = mediaState.title.ifBlank { "Testo brano" },
                        style = if (isFullScreen) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (mediaState.artist.isNotBlank()) {
                        Text(
                            text = mediaState.artist,
                            style = if (isFullScreen) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.68f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (lyrics?.isSynced == true) {
                        val offsetLabel = String.format(Locale.US, "%+.2fs", lyricsOffsetMs / 1000f)
                        Surface(
                            shape = CoolwalkPalette.PillShape,
                            color = Color.White.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, CoolwalkPalette.GlassBorderColor),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "-0.5s",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier
                                        .clip(CoolwalkPalette.PillShape)
                                        .clickable { onAdjustOffsetMs(-LYRICS_OFFSET_STEP_MS) }
                                        .padding(horizontal = 7.dp, vertical = 4.dp),
                                )
                                Text(
                                    text = offsetLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accent,
                                    modifier = Modifier
                                        .clip(CoolwalkPalette.PillShape)
                                        .clickable { onResetOffset() }
                                        .padding(horizontal = 5.dp, vertical = 4.dp),
                                )
                                Text(
                                    text = "+0.5s",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier
                                        .clip(CoolwalkPalette.PillShape)
                                        .clickable { onAdjustOffsetMs(LYRICS_OFFSET_STEP_MS) }
                                        .padding(horizontal = 7.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    Surface(
                        onClick = onCloseLyrics,
                        shape = CoolwalkPalette.PillShape,
                        color = Color.White.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, CoolwalkPalette.GlassBorderColor),
                    ) {
                        Text(
                            text = "Copertina",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        )
                    }
                    if (isFullScreen) {
                        // Dedicated 56.dp touch target exit/reduce button in Full-Screen Karaoke
                        Surface(
                            onClick = onToggleFullScreen,
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, CoolwalkPalette.GlassBorderColor),
                            modifier = Modifier.size(56.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = CoolwalkIcons.SplitScreen,
                                    contentDescription = "Esci da Full-Screen",
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Main lyrics viewport with BoxWithConstraints for exact AutoSizedLyricText measurement
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            val viewportWidthPx = constraints.maxWidth
            val viewportHeightPx = constraints.maxHeight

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
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = accent,
                        )
                        Text(
                            text = "Ricerca testo sincronizzato...",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White.copy(alpha = 0.72f),
                        )
                    }
                }

                lyrics.isSynced && lyrics.lines.isNotEmpty() -> {
                    val lineHorizontalPadPx = with(LocalDensity.current) {
                        (if (isFullScreen) 24.dp else 8.dp).roundToPx()
                    }
                    val usableTextWidthPx = (viewportWidthPx - lineHorizontalPadPx * 2).coerceAtLeast(100)
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                            .drawWithContent {
                                drawContent()
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        0.0f to Color.Transparent,
                                        0.10f to Color.Black,
                                        0.90f to Color.Black,
                                        1.0f to Color.Transparent,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            },
                        contentPadding = PaddingValues(vertical = if (isFullScreen) 96.dp else 64.dp),
                        verticalArrangement = Arrangement.spacedBy(if (isFullScreen) 20.dp else 12.dp),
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
                                val lineDurationMs = (nextLineTimeMs - line.timeMs).coerceIn(900L, 6_500L)
                                val rawProgress = ((effectivePosMs - line.timeMs).toFloat() / lineDurationMs.toFloat())
                                    .coerceIn(0f, 1f)
                                // Complete word highlighting at 90% of the line window so the final word always lights up in time.
                                val scaledProgress = (rawProgress / 0.90f).coerceIn(0f, 1f)

                                val words = remember(line.text) {
                                    line.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                                }
                                val totalWeight = remember(words) {
                                    words.sumOf { it.length.coerceAtLeast(1) + 1 }.coerceAtLeast(1)
                                }
                                val targetWeight = scaledProgress * totalWeight.toFloat()

                                val annotated = buildAnnotatedString {
                                    var cumulativeWeight = 0f
                                    words.forEachIndexed { wIdx, word ->
                                        val wordWeight = (word.length.coerceAtLeast(1) + 1).toFloat()
                                        val isWordLit = scaledProgress >= 1f ||
                                            (cumulativeWeight + wordWeight * 0.35f) <= targetWeight
                                        cumulativeWeight += wordWeight
                                        val wordColor = if (isWordLit) {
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

                                AutoSizedLyricText(
                                    text = line.text,
                                    annotatedString = annotated,
                                    isActive = true,
                                    isFullScreen = isFullScreen,
                                    maxWidthPx = usableTextWidthPx,
                                    maxHeightPx = viewportHeightPx,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onSeek(line.timeMs) }
                                        .padding(horizontal = if (isFullScreen) 12.dp else 4.dp, vertical = 4.dp),
                                )
                            } else {
                                val alpha = when (dist) {
                                    1 -> 0.35f
                                    else -> 0.22f
                                }
                                AutoSizedLyricText(
                                    text = line.text,
                                    annotatedString = null,
                                    isActive = false,
                                    isFullScreen = isFullScreen,
                                    maxWidthPx = usableTextWidthPx,
                                    maxHeightPx = viewportHeightPx,
                                    color = Color.White.copy(alpha = alpha),
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onSeek(line.timeMs) }
                                        .padding(horizontal = if (isFullScreen) 12.dp else 4.dp, vertical = 2.dp),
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
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                            .drawWithContent {
                                drawContent()
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        0.0f to Color.Transparent,
                                        0.10f to Color.Black,
                                        0.90f to Color.Black,
                                        1.0f to Color.Transparent,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            },
                        contentPadding = PaddingValues(vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(if (isFullScreen) 12.dp else 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        items(plainLines) { plainLine ->
                            if (plainLine.isEmpty()) {
                                Spacer(modifier = Modifier.height(6.dp))
                            } else {
                                Text(
                                    text = plainLine,
                                    fontSize = if (isFullScreen) 24.sp else 16.sp,
                                    lineHeight = if (isFullScreen) 32.sp else 23.sp,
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
                        style = if (isFullScreen) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                        color = Color.White.copy(alpha = 0.58f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // Unified compact semi-transparent bottom dock (slim WavyMusicSeekBar + 56.dp controls in Full-Screen)
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.White.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, CoolwalkPalette.GlassBorderColor),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (isFullScreen) 20.dp else 14.dp,
                        vertical = if (isFullScreen) 6.dp else 5.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (isFullScreen && durationMs > 0L) {
                    WavyMusicSeekBar(
                        progress = sliderValue,
                        isPlaying = mediaState.isPlaying,
                        enabled = true,
                        accentColor = accent,
                        onScrubChange = onScrubChange,
                        onScrubFinished = onScrubFinished,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(24.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onPrev,
                        modifier = Modifier.size(if (isFullScreen) 56.dp else 42.dp),
                    ) {
                        Icon(
                            imageVector = CoolwalkIcons.SkipPrevious,
                            contentDescription = "Precedente",
                            tint = Color.White,
                            modifier = Modifier.size(if (isFullScreen) 30.dp else 24.dp),
                        )
                    }
                    Surface(
                        onClick = onPlayPause,
                        shape = CircleShape,
                        color = accent,
                        modifier = Modifier.size(if (isFullScreen) 56.dp else 44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (mediaState.isPlaying) CoolwalkIcons.Pause else CoolwalkIcons.Play,
                                contentDescription = if (mediaState.isPlaying) "Pausa" else "Riproduci",
                                tint = Color(0xFF0A0D12),
                                modifier = Modifier.size(if (isFullScreen) 30.dp else 24.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = onNext,
                        modifier = Modifier.size(if (isFullScreen) 56.dp else 42.dp),
                    ) {
                        Icon(
                            imageVector = CoolwalkIcons.SkipNext,
                            contentDescription = "Successivo",
                            tint = Color.White,
                            modifier = Modifier.size(if (isFullScreen) 30.dp else 24.dp),
                        )
                    }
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
        WavyMusicSeekBar(
            progress = sliderValue.coerceIn(0f, 1f),
            isPlaying = isPlaying,
            enabled = canSeek,
            accentColor = if (canSeek) accent else Color.White.copy(alpha = 0.25f),
            onScrubChange = { fraction ->
                if (canSeek) onScrubChange(fraction.coerceIn(0f, 1f))
            },
            onScrubFinished = {
                if (canSeek) onScrubFinished()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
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

/**
 * Android 14/15-style dynamic wavy/squiggly music seekbar:
 * - Animated sine wave (amplitude 3.5.dp, wavelength ~26.dp, continuous phase) when playing.
 * - Smoothly flattens to 0.dp straight line when paused.
 * - Translucent remaining track (alpha 0.28f) and luminous thumb (14.dp -> 18.dp while dragging).
 */
@Composable
private fun WavyMusicSeekBar(
    progress: Float,
    isPlaying: Boolean,
    enabled: Boolean,
    accentColor: Color,
    onScrubChange: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clampedProgress = progress.coerceIn(0f, 1f)
    var isDragging by remember { mutableStateOf(false) }

    val animatedAmplitudeDp by animateFloatAsState(
        targetValue = if (isPlaying) 3.5f else 0f,
        animationSpec = tween(durationMillis = 380),
        label = "wavySeekAmplitude",
    )
    val thumbDiameterDp by animateFloatAsState(
        targetValue = if (isDragging) 18f else 14f,
        animationSpec = tween(durationMillis = 160),
        label = "wavyThumbSize",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "wavyMusicSeek")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavyPhase",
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
                        isDragging = true
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        onScrubChange((offset.x / width).coerceIn(0f, 1f))
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        onScrubChange((change.position.x / width).coerceIn(0f, 1f))
                    },
                    onDragEnd = {
                        isDragging = false
                        onScrubFinished()
                    },
                    onDragCancel = {
                        isDragging = false
                        onScrubFinished()
                    },
                )
            },
    ) {
        val thumbRadius = (thumbDiameterDp / 2f).dp.toPx()
        val maxThumbRadius = 9.dp.toPx()
        val trackStart = maxThumbRadius
        val trackEnd = (size.width - maxThumbRadius).coerceAtLeast(trackStart)
        val trackWidth = (trackEnd - trackStart).coerceAtLeast(1f)
        val centerY = size.height / 2f
        val activeX = trackStart + trackWidth * clampedProgress

        // Remaining portion: thin translucent straight line (alpha = 0.28f)
        drawLine(
            color = Color.White.copy(alpha = 0.28f),
            start = Offset(activeX, centerY),
            end = Offset(trackEnd, centerY),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round,
        )

        // Played portion: smooth flowing sine wave (wavelength ~26.dp, amplitude 3.5.dp -> 0.dp)
        val activeLength = (activeX - trackStart).coerceAtLeast(0f)
        if (activeLength > 1f) {
            val ampPx = animatedAmplitudeDp.dp.toPx()
            val waveLenPx = 26.dp.toPx().coerceAtLeast(12f)
            val angularFreq = (2f * PI.toFloat()) / waveLenPx

            if (ampPx < 0.2f) {
                drawLine(
                    color = accentColor,
                    start = Offset(trackStart, centerY),
                    end = Offset(activeX, centerY),
                    strokeWidth = 3.6.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            } else {
                val path = Path()
                val stepPx = 2.5f
                var x = 0f
                var first = true
                while (x <= activeLength) {
                    val edgeTaper = ((x / 16f).coerceIn(0f, 1f) * ((activeLength - x) / 16f).coerceIn(0f, 1f))
                    val y = centerY + sin(x * angularFreq - wavePhase) * ampPx * edgeTaper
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
                        width = 3.6.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }

        // Luminous circular thumb (14.dp resting -> 18.dp while dragging)
        drawCircle(
            color = accentColor.copy(alpha = if (isDragging) 0.42f else 0.28f),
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
    @Suppress("UNUSED_PARAMETER") onUnlockMcuAudio: () -> Unit,
    large: Boolean = false,
) {
    val playSize = if (large) 72.dp else 62.dp
    val sideSize = if (large) 56.dp else 52.dp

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
                modifier = Modifier.size(if (large) 34.dp else 30.dp),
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
                    modifier = Modifier.size(if (large) 36.dp else 32.dp),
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
                modifier = Modifier.size(if (large) 34.dp else 30.dp),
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

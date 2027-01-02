package com.autodrive.headunit.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.autodrive.headunit.data.MapThemePreference
import com.autodrive.headunit.navigation.ActiveRoute
import com.autodrive.headunit.navigation.IncidentKind
import com.autodrive.headunit.navigation.NavigationUiState
import com.autodrive.headunit.navigation.SearchResultPlace
import com.autodrive.headunit.navigation.SolarCalculator
import com.autodrive.headunit.navigation.TrafficIncident
import com.autodrive.headunit.navigation.TrafficSeverity
import com.autodrive.protocol.AlongRoutePoi
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.LaneInfo
import com.autodrive.protocol.PlaceCategory
import com.autodrive.protocol.RoadSignPoint
import com.autodrive.protocol.SavedPlace
import com.autodrive.protocol.TrafficSegment as ProtocolTrafficSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import com.autodrive.protocol.NetworkConfig
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

private const val MAP_DAY_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
private const val MAP_NIGHT_STYLE_URL = "https://basemaps.cartocdn.com/gl/dark-matter-gl-style/style.json"
private const val DRIVING_ZOOM = 18.9
private const val DRIVING_TILT = 60.0
private const val ESTIMATED_LATENCY_SEC = 0.12 // 120ms GPS -> WebSocket -> render latency compensation
private const val ROUTE_SOURCE_ID = "autodrive-route-source"
private const val ROUTE_LAYER_ID = "autodrive-route-layer"
private const val TRAFFIC_MOD_SOURCE_ID = "autodrive-traffic-mod-source"
private const val TRAFFIC_MOD_LAYER_ID = "autodrive-traffic-mod-layer"
private const val TRAFFIC_SEV_SOURCE_ID = "autodrive-traffic-sev-source"
private const val TRAFFIC_SEV_LAYER_ID = "autodrive-traffic-sev-layer"
private const val INCIDENTS_SOURCE_ID = "autodrive-incidents-source"
private const val INCIDENTS_CIRCLE_LAYER_ID = "autodrive-incidents-circle-layer"
private const val INCIDENTS_LABEL_LAYER_ID = "autodrive-incidents-label-layer"
private const val CAR_PUCK_SOURCE_ID = "autodrive-car-puck-source"
private const val CAR_PUCK_LAYER_ID = "autodrive-car-puck-layer"
private const val CAR_PUCK_IMAGE_ID = "autodrive_nav_puck"
private const val ROAD_SIGNS_SOURCE_ID = "autodrive-road-signs-source"
private const val ROAD_SIGNS_LAYER_ID = "autodrive-road-signs-layer"
private const val SIGN_IMG_TRAFFIC_LIGHT = "autodrive_sign_traffic_light"
private const val SIGN_IMG_STOP = "autodrive_sign_stop"
private const val SIGN_IMG_LEVEL_CROSSING = "autodrive_sign_level_crossing"
private const val GPS_MAX_ACCURACY_METERS = 45f
private const val FREE_DRIVE_BEARING_FREEZE_MPS = 2.5f // ~9 km/h
private const val COMPLEMENTARY_POS_TAU_SEC = 0.28 // smooth exponential convergence tau
private const val COMPLEMENTARY_BEARING_TAU_SEC = 0.25 // smooth circular bearing filter tau
private const val MAX_LATENCY_COMP_SEC = 0.60 // clamp fix age + transport compensation to 0.6s
private const val BASE_TRANSPORT_LATENCY_SEC = 0.08 // 80ms WebSocket + render transport overhead
private const val SNAP_TELEPORT_THRESHOLD_METERS = 50.0 // immediate snap only if > 50m off
private const val MIN_KINEMATIC_SPEED_MPS = 1.0f // continuous advance threshold
private const val FREE_DRIVE_DR_TIMEOUT_MS = 1_800L // 1.8s free-drive dead-reckoning timeout
private const val TUNNEL_DEAD_RECKONING_TRIGGER_MS = 1_800L // enter tunnel DR after 1.8s without fix
private const val TUNNEL_DEAD_RECKONING_MAX_MS = 20_000L // max 20s tunnel DR along active route
private const val MAP_AMBIENT_CACHE_BYTES = 150L * 1024L * 1024L // 150 MB MapLibre ambient cache
private const val MAP_HTTP_DISK_CACHE_BYTES = 100L * 1024L * 1024L // 100 MB OkHttp tile cache
private const val AUTO_DAY_BRIGHTNESS = 0.92f
private const val AUTO_NIGHT_BRIGHTNESS = 0.28f
private const val PHONE_GPS_FALLBACK_TIMEOUT_MS = 3_000L
private const val CAMERA_ANIM_DURATION_MS = 250
private const val MANUAL_PAN_REALIGN_MS = 8_000L
private const val ROAD_SNAP_MAX_METERS = 30.0
private const val FREE_DRIVE_SNAP_MAX_METERS = 14.0
private const val FREE_DRIVE_SNAP_MIN_SPEED_MPS = 1.5f
private const val FREE_DRIVE_SNAP_MAX_ANGLE_DEG = 45.0
private const val FREE_DRIVE_SNAP_QUERY_RADIUS_PX = 24f
private const val FREE_DRIVE_SNAP_INTERVAL_MS = 200L // max 5 Hz queryRenderedFeatures
private const val DOUBLE_TAP_MIN_MS = 60L
private const val DOUBLE_TAP_MAX_MS = 320L
private const val DOUBLE_TAP_COOLDOWN_MS = 650L
private const val DOUBLE_TAP_MAX_DIST_DP = 56f
private const val DOUBLE_TAP_DRAG_SLOP_DP = 16f

/**
 * Plain non-Compose state holder for zero-overhead native MapLibre puck & camera updates.
 * Driven by a Choreographer frame callback (30-60fps) between GPS fixes without triggering
 * Compose recompositions.
 */
private class NativeMapTracker(
    initialLat: Double?,
    initialLon: Double?,
) {
    @Volatile var lastLat: Double? = initialLat
    @Volatile var lastLon: Double? = initialLon
    @Volatile var renderLat: Double? = initialLat
    @Volatile var renderLon: Double? = initialLon
    @Volatile var targetLat: Double? = initialLat
    @Volatile var targetLon: Double? = initialLon
    @Volatile var currentBearing: Float = 0f
    @Volatile var cameraBearing: Float = 0f
    @Volatile var hasCameraBearing: Boolean = false
    @Volatile var anchorSpeedMps: Float = 0f
    @Volatile var lastFixElapsedMs: Long = 0L
    @Volatile var lastFrameNanos: Long = 0L
    @Volatile var latestPhoneGpsReceivedAtMs: Long = 0L
    @Volatile var latestActiveRoute: ActiveRoute? = null
    @Volatile var isTrackingGps: Boolean = true
    @Volatile var orientationMode: MapOrientationMode = MapOrientationMode.HEADING_UP
    @Volatile var isTunnelDeadReckoning: Boolean = false
    @Volatile var smoothedZoom: Double = DRIVING_ZOOM
    @Volatile var lastFreeDriveSnapMs: Long = 0L
    @Volatile var roadLayerIds: Array<String> = emptyArray()
}

private const val SATELLITE_HYBRID_STYLE_JSON = """
{
  "version": 8,
  "name": "AutoDrive Esri Satellite Hybrid",
  "sources": {
    "esri-imagery": {
      "type": "raster",
      "tiles": ["https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"],
      "tileSize": 256,
      "maxzoom": 19
    },
    "esri-transportation": {
      "type": "raster",
      "tiles": ["https://services.arcgisonline.com/ArcGIS/rest/services/Reference/World_Transportation/MapServer/tile/{z}/{y}/{x}"],
      "tileSize": 256,
      "maxzoom": 19
    },
    "esri-labels": {
      "type": "raster",
      "tiles": ["https://services.arcgisonline.com/ArcGIS/rest/services/Reference/World_Boundaries_and_Places/MapServer/tile/{z}/{y}/{x}"],
      "tileSize": 256,
      "maxzoom": 19
    }
  },
  "layers": [
    { "id": "bg", "type": "background", "paint": { "background-color": "#0B0E14" } },
    { "id": "esri-imagery-layer", "type": "raster", "source": "esri-imagery" },
    { "id": "esri-transportation-layer", "type": "raster", "source": "esri-transportation", "paint": { "raster-opacity": 0.85 } },
    { "id": "esri-labels-layer", "type": "raster", "source": "esri-labels", "paint": { "raster-opacity": 0.95 } }
  ]
}
"""
private const val FALLBACK_DARK_STYLE_JSON = """
{
  "version": 8,
  "name": "AutoDrive Carbon Fallback",
  "sources": {},
  "layers": [
    {
      "id": "background",
      "type": "background",
      "paint": { "background-color": "#0B0E14" }
    }
  ]
}
"""

private enum class MapOrientationMode {
    HEADING_UP,
    NORTH_UP,
}

private enum class MapPlaceDialogMode {
    HOME,
    WORK,
    FAVORITE,
}

@Composable
fun CoolwalkMapPanel(
    navState: NavigationUiState,
    places: List<SavedPlace>,
    tripStats: AutoMessage.TripStatsUpdate? = null,
    expanded: Boolean,
    mapThemeMode: MapThemePreference = MapThemePreference.AUTO,
    onQuickToggleDayNight: (nightMode: Boolean) -> Unit = {},
    onToggleVoiceGuidanceMuted: () -> Unit = {},
    proxyActive: Boolean = false,
    proxyHost: String = "",
    onNavigateQuery: (String) -> Unit,
    onSearchPoi: (String) -> Unit,
    onNavigatePlace: (SavedPlace) -> Unit,
    onSelectSearchResult: (SearchResultPlace) -> Unit,
    onClearSearchResults: () -> Unit,
    onStopNavigation: () -> Unit,
    onToggleAvoidTolls: () -> Unit = {},
    onSelectPreviewRoute: (Int) -> Unit = {},
    onConfirmStartPreviewRoute: () -> Unit = {},
    onSearchPoiAlongRoute: (String) -> Unit = {},
    onAddPoiWaypoint: (AlongRoutePoi) -> Unit = {},
    onClearAlongRoutePois: () -> Unit = {},
    onUpdateGpsLocation: (Double, Double) -> Unit,
    onSaveHome: (String) -> Unit,
    onSaveWork: (String) -> Unit,
    onSaveFavorite: (label: String, address: String) -> Unit,
    onOpenGoogleMaps: () -> Unit,
    onExpandToggle: () -> Unit,
    onMapInteraction: () -> Unit = {},
    modifier: Modifier = Modifier,
    bottomOverlay: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var searchQuery by remember { mutableStateOf("") }
    var dialogMode by remember { mutableStateOf<MapPlaceDialogMode?>(null) }
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var mapTilesLoaded by remember { mutableStateOf(false) }
    var styleLoadFailed by remember { mutableStateOf(false) }
    var lastProxyAppliedHost by remember { mutableStateOf("") }

    var isTrackingGps by remember { mutableStateOf(true) }
    var lastManualGestureMs by remember { mutableLongStateOf(0L) }
    var orientationMode by remember { mutableStateOf(MapOrientationMode.HEADING_UP) }
    var currentBearing by remember { mutableFloatStateOf(0f) }
    var isTunnelEstimatedGps by remember { mutableStateOf(false) }
    var manualBrightnessOverride by remember { mutableStateOf<Float?>(null) }
    var brightnessPillOpen by remember { mutableStateOf(false) }
    var mapOkHttpClient by remember { mutableStateOf<OkHttpClient?>(null) }
    val mapPrefs = remember { context.getSharedPreferences("headunit_map_prefs", Context.MODE_PRIVATE) }
    var satelliteMode by remember { mutableStateOf(mapPrefs.getBoolean("satellite_mode", false)) }
    val liveSpeedKmhFlow = remember { kotlinx.coroutines.flow.MutableStateFlow(navState.currentSpeedKmh) }
    var lastSpeedFlowUpdateMs by remember { mutableLongStateOf(0L) }

    // Non-Compose holder: high-frequency GPS updates NEVER trigger Compose recompositions.
    val nativeTracker = remember {
        NativeMapTracker(
            initialLat = navState.currentLat,
            initialLon = navState.currentLon,
        )
    }
    nativeTracker.latestActiveRoute = navState.activeRoute
    nativeTracker.latestPhoneGpsReceivedAtMs = navState.phoneGpsReceivedAtMs
    nativeTracker.isTrackingGps = isTrackingGps
    nativeTracker.orientationMode = orientationMode

    var autoIsNight by remember {
        mutableStateOf(!SolarCalculator.isDaytime(navState.currentLat, navState.currentLon))
    }
    // Tapping the Sun/Moon button on the map acts as a session-only manual override without
    // permanently overwriting AUTO (Sunrise/Sunset) in preferences.
    var sessionNightOverride by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(mapThemeMode) {
        sessionNightOverride = null
    }

    // Periodically recompute astronomical sunrise/sunset in AUTO mode (every 60s or on GPS update).
    LaunchedEffect(mapThemeMode, navState.currentLat, navState.currentLon) {
        if (mapThemeMode == MapThemePreference.AUTO) {
            while (true) {
                autoIsNight = !SolarCalculator.isDaytime(navState.currentLat, navState.currentLon)
                delay(60_000L)
            }
        }
    }

    val effectiveNightMode = sessionNightOverride ?: when (mapThemeMode) {
        MapThemePreference.AUTO -> autoIsNight
        MapThemePreference.DAY -> false
        MapThemePreference.NIGHT -> true
    }

    // Automatic Window-level screen brightness (Sunrise/Sunset via NOAA SolarCalculator) + session override.
    val effectiveBrightness = (manualBrightnessOverride ?: if (autoIsNight) AUTO_NIGHT_BRIGHTNESS else AUTO_DAY_BRIGHTNESS)
        .coerceIn(0.10f, 1.0f)
    LaunchedEffect(effectiveBrightness) {
        runCatching {
            val window = context.findHostActivity()?.window ?: return@runCatching
            val lp = window.attributes
            if (lp.screenBrightness != effectiveBrightness) {
                lp.screenBrightness = effectiveBrightness
                window.attributes = lp
            }
        }
    }

    val homePlace = remember(places) { places.firstOrNull { it.category == PlaceCategory.HOME } }
    val workPlace = remember(places) { places.firstOrNull { it.category == PlaceCategory.WORK } }
    val recentTwoPlaces = remember(places) {
        deduplicatePlaces(
            places
                .filter { it.category == PlaceCategory.RECENT }
                .sortedByDescending { it.updatedAtMs },
        ).take(2)
    }
    val quickPlaces = remember(places) {
        deduplicatePlaces(
            places
                .filter { it.category != PlaceCategory.HOME && it.category != PlaceCategory.WORK }
                .sortedByDescending { it.updatedAtMs },
        ).take(5)
    }

    fun ensureMapLibreProxyClient(host: String) {
        val cleaned = host.trim()
        val needsInit = mapOkHttpClient == null || (cleaned.isNotBlank() && cleaned != lastProxyAppliedHost)
        if (needsInit) {
            runCatching {
                val cacheDir = File(context.cacheDir, "map_tiles_cache").apply { mkdirs() }
                val diskCache = Cache(cacheDir, MAP_HTTP_DISK_CACHE_BYTES)
                val builder = OkHttpClient.Builder()
                    .cache(diskCache)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .addInterceptor { chain ->
                        val request = chain.request()
                        try {
                            chain.proceed(request)
                        } catch (ioe: java.io.IOException) {
                            // Offline fallback: serve cached vector tiles when cellular/proxy is unavailable.
                            val offlineReq = request.newBuilder()
                                .cacheControl(
                                    CacheControl.Builder()
                                        .onlyIfCached()
                                        .maxStale(30, TimeUnit.DAYS)
                                        .build(),
                                )
                                .build()
                            chain.proceed(offlineReq)
                        }
                    }
                    .addNetworkInterceptor { chain ->
                        val response = chain.proceed(chain.request())
                        if (response.header("Cache-Control").isNullOrBlank()) {
                            response.newBuilder()
                                .header("Cache-Control", "public, max-age=604800")
                                .build()
                        } else {
                            response
                        }
                    }

                if (cleaned.isNotBlank()) {
                    builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(cleaned, NetworkConfig.PROXY_PORT)))
                    lastProxyAppliedHost = cleaned
                }
                val client = builder.build()
                mapOkHttpClient = client
                HttpRequestUtil.setOkHttpClient(client)
            }
        }
    }

    // Low-priority background tile pre-fetch along newly calculated routes (zoom 13 & 15)
    // so vector tiles stay warmed in the 100MB HTTP disk cache through tunnels / dead zones.
    LaunchedEffect(navState.activeRoute?.destinationLabel, navState.activeRoute?.geometry?.size) {
        val route = navState.activeRoute ?: return@LaunchedEffect
        if (route.geometry.size < 2) return@LaunchedEffect
        val client = mapOkHttpClient ?: return@LaunchedEffect
        val isNight = effectiveNightMode
        withContext(Dispatchers.IO) {
            runCatching {
                val sampled = samplePolylinePoints(route.geometry, maxSamples = 20)
                val tileKeys = LinkedHashSet<Triple<Int, Int, Int>>()
                for ((lat, lon) in sampled) {
                    tileKeys.add(latLonToTile(lat, lon, 13))
                    tileKeys.add(latLonToTile(lat, lon, 15))
                }
                for ((z, x, y) in tileKeys) {
                    if (!isActive) break
                    val tileUrl = if (isNight) {
                        "https://tiles.basemaps.cartocdn.com/vectortiles/carto.streets/v1/$z/$x/$y.mvt"
                    } else {
                        "https://tiles.openfreemap.org/planet/20241106_001001_pt/$z/$x/$y.pbf"
                    }
                    runCatching {
                        val req = Request.Builder().url(tileUrl).build()
                        client.newCall(req).execute().use { resp ->
                            resp.body?.bytes()
                        }
                    }
                    delay(80L)
                }
            }
        }
    }

    fun isMapSafe(): Boolean {
        val mv = mapViewRef ?: return false
        return !mv.isDestroyed
    }

    fun targetDrivingZoom(speedMps: Float): Double {
        val kmh = speedMps * 3.6f
        return when {
            kmh < 45f -> 18.9
            kmh < 85f -> 18.1
            kmh < 115f -> 17.3
            else -> 16.6
        }
    }

    fun drivingCameraPadding(mode: MapOrientationMode): DoubleArray {
        if (mode != MapOrientationMode.HEADING_UP) {
            return doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        }
        val h = (mapViewRef?.height ?: 0).toDouble()
        if (h <= 100.0) return doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        // Android Auto first-person framing: car puck sits in the lower third, road opens wide ahead.
        return doubleArrayOf(0.0, (h * 0.44).toInt().toDouble(), 0.0, h * 0.10)
    }

    fun animateToDrivingCamera(
        map: MapLibreMap?,
        lat: Double?,
        lon: Double?,
        mode: MapOrientationMode,
        bearingDeg: Float,
        durationMs: Int = CAMERA_ANIM_DURATION_MS,
    ) {
        if (map == null || lat == null || lon == null || !isMapSafe()) return
        mainHandler.post {
            if (!isMapSafe()) return@post
            runCatching {
                val targetTilt = if (mode == MapOrientationMode.HEADING_UP) DRIVING_TILT else 0.0
                val targetBearing = if (mode == MapOrientationMode.HEADING_UP) bearingDeg.toDouble() else 0.0
                val targetZoom = targetDrivingZoom(nativeTracker.anchorSpeedMps)
                nativeTracker.smoothedZoom = targetZoom
                val padding = drivingCameraPadding(mode)
                // Cancel any in-flight animation so highway updates never queue up lag.
                map.cancelTransitions()
                map.animateCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(LatLng(lat, lon))
                            .zoom(targetZoom)
                            .tilt(targetTilt)
                            .bearing(targetBearing)
                            .padding(padding)
                            .build(),
                    ),
                    durationMs,
                )
            }
        }
    }

    fun applyMapStyle(
        map: MapLibreMap,
        nightMode: Boolean,
        isSatellite: Boolean,
        activeRoute: ActiveRoute?,
    ) {
        if (!isMapSafe()) return
        mainHandler.post {
            if (!isMapSafe()) return@post
            runCatching {
                // Always apply the phone HTTP proxy BEFORE calling setStyle().
                ensureMapLibreProxyClient(proxyHost)
                styleLoadFailed = false
                val styleBuilder = if (isSatellite) {
                    Style.Builder().fromJson(SATELLITE_HYBRID_STYLE_JSON)
                } else {
                    val styleUrl = if (nightMode) MAP_NIGHT_STYLE_URL else MAP_DAY_STYLE_URL
                    Style.Builder().fromUri(styleUrl)
                }
                map.setStyle(styleBuilder) { style ->
                    if (!isMapSafe() || !style.isFullyLoaded) return@setStyle
                    mapTilesLoaded = true
                    styleLoadFailed = false
                    nativeTracker.roadLayerIds = extractRenderedRoadLayerIds(style)
                    if (!isSatellite) {
                        if (nightMode) {
                            enhanceNightRoadContrast(style)
                        }
                        enhanceRoadWidthsForDriving(style, nightMode)
                    }
                    renderRouteOnStyle(style, activeRoute)
                    renderRoadSignsOnStyle(style, navState.roadSigns, isSatellite)
                    renderSnappedCarPuck(
                        style = style,
                        lat = nativeTracker.lastLat,
                        lon = nativeTracker.lastLon,
                        bearingDeg = nativeTracker.cameraBearing,
                        showSnappedPuck = true,
                    )
                }
            }
        }
    }

    fun processGpsCoordinates(
        latitude: Double,
        longitude: Double,
        speedMps: Float,
        hasBearing: Boolean,
        bearing: Float,
        hasAccuracy: Boolean,
        accuracy: Float,
        fixAgeMs: Long = 0L,
        notifyNavState: Boolean = true,
    ) {
        // Discard only genuinely poor fixes (> 45m).
        if (hasAccuracy && accuracy > GPS_MAX_ACCURACY_METERS) {
            return
        }

        // Update dedicated speedometer StateFlow (throttled ~160ms) so the gauge is always live.
        val nowWallMs = System.currentTimeMillis()
        val computedKmh = (speedMps * 3.6f).roundToInt().coerceAtLeast(0)
        if (nowWallMs - lastSpeedFlowUpdateMs >= 160L || computedKmh == 0) {
            lastSpeedFlowUpdateMs = nowWallMs
            liveSpeedKmhFlow.value = computedKmh
        }

        // 1. Estimate current targetPos compensating for exact fixAgeMs + 80ms transport (clamped <= 0.6s).
        val effectiveBearingForComp = if (hasBearing && speedMps >= FREE_DRIVE_BEARING_FREEZE_MPS) {
            bearing
        } else {
            nativeTracker.currentBearing
        }
        val compSec = ((fixAgeMs.coerceAtLeast(0L) / 1000.0) + BASE_TRANSPORT_LATENCY_SEC)
            .coerceIn(0.0, MAX_LATENCY_COMP_SEC)
        val (compLat, compLon) = if (speedMps >= MIN_KINEMATIC_SPEED_MPS) {
            val leadM = speedMps * compSec
            val rad = Math.toRadians(effectiveBearingForComp.toDouble())
            val lonScale = 111_320.0 * cos(Math.toRadians(latitude)).coerceAtLeast(0.01)
            (latitude + (leadM * cos(rad)) / 111_320.0) to (longitude + (leadM * sin(rad)) / lonScale)
        } else {
            latitude to longitude
        }

        // 2. Snap-to-Road (< 30m) when navigation is active; use road segment bearing.
        val activeRoute = nativeTracker.latestActiveRoute
        val snappedRouteMatch = if (activeRoute != null && activeRoute.geometry.size >= 2) {
            snapToRouteWithBearing(compLat, compLon, activeRoute.geometry, ROAD_SNAP_MAX_METERS)
        } else {
            null
        }

        val targetLat: Double
        val targetLon: Double
        if (snappedRouteMatch != null) {
            targetLat = snappedRouteMatch.first
            targetLon = snappedRouteMatch.second
            nativeTracker.currentBearing = snappedRouteMatch.third
        } else {
            // Free drive: freeze bearing below 2.5 m/s (~9 km/h) so map never spins when slow/stopped.
            if (hasBearing && speedMps >= FREE_DRIVE_BEARING_FREEZE_MPS) {
                nativeTracker.currentBearing = bearing
            }
            // Free-drive local MapLibre Snap-to-Road (<= 14m, +-45 deg bearing, max 5 Hz) when moving >= 1.5 m/s.
            val nowSnapMs = SystemClock.elapsedRealtime()
            val map = mapRef
            val roadIds = nativeTracker.roadLayerIds
            val freeDriveSnapped = if (
                activeRoute == null &&
                speedMps >= FREE_DRIVE_SNAP_MIN_SPEED_MPS &&
                map != null &&
                isMapSafe() &&
                roadIds.isNotEmpty() &&
                nowSnapMs - nativeTracker.lastFreeDriveSnapMs >= FREE_DRIVE_SNAP_INTERVAL_MS
            ) {
                nativeTracker.lastFreeDriveSnapMs = nowSnapMs
                snapToRenderedRoad(
                    map = map,
                    lat = compLat,
                    lon = compLon,
                    bearingDeg = nativeTracker.currentBearing.toDouble(),
                    useBearingFilter = hasBearing || nativeTracker.hasCameraBearing,
                    roadLayerIds = roadIds,
                )
            } else {
                null
            }
            if (freeDriveSnapped != null) {
                targetLat = freeDriveSnapped.first
                targetLon = freeDriveSnapped.second
            } else {
                targetLat = compLat
                targetLon = compLon
            }
        }

        if (!nativeTracker.hasCameraBearing) {
            nativeTracker.cameraBearing = nativeTracker.currentBearing
            nativeTracker.hasCameraBearing = true
        }

        nativeTracker.isTunnelDeadReckoning = false
        if (isTunnelEstimatedGps) {
            isTunnelEstimatedGps = false
        }

        val prevRenderLat = nativeTracker.renderLat
        val prevRenderLon = nativeTracker.renderLon
        val isFirstFix = prevRenderLat == null || prevRenderLon == null
        val jumpDistM = if (!isFirstFix) {
            val lonScale = 111_320.0 * cos(Math.toRadians(targetLat)).coerceAtLeast(0.01)
            hypot((targetLon - prevRenderLon!!) * lonScale, (targetLat - prevRenderLat!!) * 111_320.0)
        } else {
            Double.MAX_VALUE
        }

        // Never teleport the puck unless first fix or > 50m jump; otherwise let 60fps complementary filter converge smoothly.
        if (isFirstFix || jumpDistM > SNAP_TELEPORT_THRESHOLD_METERS) {
            nativeTracker.renderLat = targetLat
            nativeTracker.renderLon = targetLon
        }
        nativeTracker.targetLat = targetLat
        nativeTracker.targetLon = targetLon
        nativeTracker.lastLat = targetLat
        nativeTracker.lastLon = targetLon
        nativeTracker.anchorSpeedMps = speedMps
        nativeTracker.lastFixElapsedMs = SystemClock.elapsedRealtime()
        if (notifyNavState) {
            onUpdateGpsLocation(targetLat, targetLon)
        }

        if (isFirstFix) {
            val map = mapRef
            if (map != null && isMapSafe()) {
                mainHandler.post {
                    if (!isMapSafe()) return@post
                    runCatching {
                        val style = map.style
                        if (style != null && style.isFullyLoaded) {
                            renderSnappedCarPuck(
                                style = style,
                                lat = targetLat,
                                lon = targetLon,
                                bearingDeg = nativeTracker.cameraBearing,
                                showSnappedPuck = true,
                            )
                        }
                        if (nativeTracker.isTrackingGps) {
                            val mode = nativeTracker.orientationMode
                            val targetTilt = if (mode == MapOrientationMode.HEADING_UP) DRIVING_TILT else 0.0
                            val targetBearing = if (mode == MapOrientationMode.HEADING_UP) nativeTracker.cameraBearing.toDouble() else 0.0
                            val desiredZoom = targetDrivingZoom(speedMps)
                            nativeTracker.smoothedZoom = desiredZoom
                            map.moveCamera(
                                CameraUpdateFactory.newCameraPosition(
                                    CameraPosition.Builder()
                                        .target(LatLng(targetLat, targetLon))
                                        .zoom(desiredZoom)
                                        .tilt(targetTilt)
                                        .bearing(targetBearing)
                                        .padding(drivingCameraPadding(mode))
                                        .build(),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    // Exclusive GPS source: high-priority fixes streamed from :phone over WebSocket (Android Auto style).
    LaunchedEffect(navState.phoneGpsFix, navState.phoneGpsReceivedAtMs) {
        val fix = navState.phoneGpsFix ?: return@LaunchedEffect
        processGpsCoordinates(
            latitude = fix.lat,
            longitude = fix.lon,
            speedMps = fix.speedMps,
            hasBearing = fix.bearing != 0f || fix.speedMps >= FREE_DRIVE_BEARING_FREEZE_MPS,
            bearing = fix.bearing,
            hasAccuracy = fix.accuracy > 0f,
            accuracy = fix.accuracy,
            fixAgeMs = fix.fixAgeMs,
            notifyNavState = false, // GoogleMapsLauncher already updated route progress on receipt
        )
    }

    // Google Maps-style 60fps continuous kinematic engine OUTSIDE Compose (zero recompositions, moveCamera only):
    // 1. Continuous advance by speedMps * dt along bearing (or polyline when navigating) up to 1.8s free-drive / 20s tunnel.
    // 2. Smooth complementary-filter error convergence toward targetPos: errorCorrection = 1 - exp(-dt / 0.28).
    // 3. Smooth circular bearing filter (tau = 0.25s).
    DisposableEffect(Unit) {
        val choreographer = Choreographer.getInstance()
        val frameCallback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val prevFrame = nativeTracker.lastFrameNanos
                nativeTracker.lastFrameNanos = frameTimeNanos
                val dt = if (prevFrame > 0L) {
                    ((frameTimeNanos - prevFrame) / 1_000_000_000.0).coerceIn(0.001, 0.10)
                } else {
                    1.0 / 60.0
                }

                val map = mapRef
                val rLat = nativeTracker.renderLat
                val rLon = nativeTracker.renderLon
                val tLat = nativeTracker.targetLat
                val tLon = nativeTracker.targetLon
                val lastFixMs = nativeTracker.lastFixElapsedMs

                if (map != null && isMapSafe() && rLat != null && rLon != null && tLat != null && tLon != null && lastFixMs > 0L) {
                    val speed = nativeTracker.anchorSpeedMps
                    val elapsedSinceFixMs = (SystemClock.elapsedRealtime() - lastFixMs).coerceAtLeast(0L)
                    val activeRoute = nativeTracker.latestActiveRoute
                    val hasRoute = activeRoute != null && activeRoute.geometry.size >= 2

                    val maxDrTimeoutMs = if (hasRoute) TUNNEL_DEAD_RECKONING_MAX_MS else FREE_DRIVE_DR_TIMEOUT_MS
                    val isTunnelDr = hasRoute && elapsedSinceFixMs > TUNNEL_DEAD_RECKONING_TRIGGER_MS && elapsedSinceFixMs <= TUNNEL_DEAD_RECKONING_MAX_MS && speed >= MIN_KINEMATIC_SPEED_MPS
                    if (isTunnelDr != nativeTracker.isTunnelDeadReckoning) {
                        nativeTracker.isTunnelDeadReckoning = isTunnelDr
                        isTunnelEstimatedGps = isTunnelDr
                    }

                    var curRenderLat = rLat
                    var curRenderLon = rLon
                    var curTargetLat = tLat
                    var curTargetLon = tLon
                    var desiredBearingDeg = nativeTracker.currentBearing

                    // 1. Continuous kinematic advance by speed * dt
                    if (speed >= MIN_KINEMATIC_SPEED_MPS && elapsedSinceFixMs <= maxDrTimeoutMs) {
                        val stepMeters = speed * dt
                        if (hasRoute) {
                            val alongTarget = advanceAlongPolyline(curTargetLat, curTargetLon, stepMeters, activeRoute!!.geometry)
                            curTargetLat = alongTarget.first
                            curTargetLon = alongTarget.second
                            desiredBearingDeg = alongTarget.third.toFloat()
                            val alongRender = advanceAlongPolyline(curRenderLat, curRenderLon, stepMeters, activeRoute.geometry)
                            curRenderLat = alongRender.first
                            curRenderLon = alongRender.second
                        } else {
                            val rad = Math.toRadians(desiredBearingDeg.toDouble())
                            val lonScale = 111_320.0 * cos(Math.toRadians(curRenderLat)).coerceAtLeast(0.01)
                            val dLat = (stepMeters * cos(rad)) / 111_320.0
                            val dLon = (stepMeters * sin(rad)) / lonScale
                            curTargetLat += dLat
                            curTargetLon += dLon
                            curRenderLat += dLat
                            curRenderLon += dLon
                        }
                    }

                    // 2. Smooth complementary-filter convergence toward targetPos (snap only if > 50m)
                    val lonScale = 111_320.0 * cos(Math.toRadians(curTargetLat)).coerceAtLeast(0.01)
                    val errDistM = hypot((curTargetLon - curRenderLon) * lonScale, (curTargetLat - curRenderLat) * 111_320.0)
                    if (errDistM > SNAP_TELEPORT_THRESHOLD_METERS) {
                        curRenderLat = curTargetLat
                        curRenderLon = curTargetLon
                    } else if (errDistM > 0.05) {
                        val errAlpha = 1.0 - exp(-dt / COMPLEMENTARY_POS_TAU_SEC)
                        curRenderLat += (curTargetLat - curRenderLat) * errAlpha
                        curRenderLon += (curTargetLon - curRenderLon) * errAlpha
                    }

                    nativeTracker.targetLat = curTargetLat
                    nativeTracker.targetLon = curTargetLon
                    nativeTracker.renderLat = curRenderLat
                    nativeTracker.renderLon = curRenderLon

                    // 3. Smooth circular bearing filter (tau = 0.25s)
                    val bearingAlpha = (1.0 - exp(-dt / COMPLEMENTARY_BEARING_TAU_SEC)).toFloat().coerceIn(0.02f, 0.5f)
                    val smoothCamBearing = if (nativeTracker.hasCameraBearing) {
                        smoothBearing(nativeTracker.cameraBearing, desiredBearingDeg, bearingAlpha)
                    } else {
                        desiredBearingDeg
                    }
                    nativeTracker.cameraBearing = smoothCamBearing
                    nativeTracker.hasCameraBearing = true

                    runCatching {
                        val style = map.style
                        if (style != null && style.isFullyLoaded) {
                            renderSnappedCarPuck(
                                style = style,
                                lat = curRenderLat,
                                lon = curRenderLon,
                                bearingDeg = smoothCamBearing,
                                showSnappedPuck = true,
                            )
                        }
                        if (nativeTracker.isTrackingGps) {
                            val mode = nativeTracker.orientationMode
                            val targetTilt = if (mode == MapOrientationMode.HEADING_UP) DRIVING_TILT else 0.0
                            val camBearing = if (mode == MapOrientationMode.HEADING_UP) smoothCamBearing.toDouble() else 0.0
                            val desiredZoom = targetDrivingZoom(speed)
                            val zoomAlpha = (1.0 - exp(-dt / 0.5)).coerceIn(0.01, 0.25)
                            nativeTracker.smoothedZoom += (desiredZoom - nativeTracker.smoothedZoom) * zoomAlpha
                            map.moveCamera(
                                CameraUpdateFactory.newCameraPosition(
                                    CameraPosition.Builder()
                                        .target(LatLng(curRenderLat, curRenderLon))
                                        .zoom(nativeTracker.smoothedZoom)
                                        .tilt(targetTilt)
                                        .bearing(camBearing)
                                        .padding(drivingCameraPadding(mode))
                                        .build(),
                                ),
                            )
                        }
                    }
                }
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(frameCallback)
        onDispose {
            choreographer.removeFrameCallback(frameCallback)
        }
    }

    // Auto-realign camera 8 seconds after the last manual finger pan/gesture.
    LaunchedEffect(isTrackingGps, lastManualGestureMs) {
        if (!isTrackingGps) {
            delay(MANUAL_PAN_REALIGN_MS)
            isTrackingGps = true
            animateToDrivingCamera(
                map = mapRef,
                lat = nativeTracker.lastLat ?: navState.currentLat,
                lon = nativeTracker.lastLon ?: navState.currentLon,
                mode = orientationMode,
                bearingDeg = currentBearing,
                durationMs = CAMERA_ANIM_DURATION_MS,
            )
        }
    }

    val mapView = remember(context) {
        MapLibre.getInstance(context.applicationContext)
        runCatching {
            OfflineManager.getInstance(context.applicationContext)
                .setMaximumAmbientCacheSize(MAP_AMBIENT_CACHE_BYTES, null)
        }
        ensureMapLibreProxyClient(proxyHost)
        MapView(context).apply {
            mapViewRef = this
            setBackgroundColor(android.graphics.Color.parseColor("#0B0E14"))
            onCreate(null)
            addOnDidFinishLoadingMapListener {
                if (!isDestroyed && !styleLoadFailed) {
                    mapTilesLoaded = true
                }
            }
            getMapAsync { map ->
                if (isDestroyed) return@getMapAsync
                mapRef = map
                map.uiSettings.apply {
                    isAttributionEnabled = false
                    isLogoEnabled = false
                    isCompassEnabled = false
                    isDoubleTapGesturesEnabled = false
                }
                val initialLat = nativeTracker.lastLat ?: navState.currentLat ?: 45.4642
                val initialLon = nativeTracker.lastLon ?: navState.currentLon ?: 9.1900
                map.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(initialLat, initialLon))
                    .zoom(DRIVING_ZOOM)
                    .tilt(if (orientationMode == MapOrientationMode.HEADING_UP) DRIVING_TILT else 0.0)
                    .bearing(if (orientationMode == MapOrientationMode.HEADING_UP) currentBearing.toDouble() else 0.0)
                    .build()

                map.addOnMapClickListener {
                    onMapInteraction()
                    false
                }
                map.addOnCameraMoveStartedListener { reason ->
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                        isTrackingGps = false
                        lastManualGestureMs = System.currentTimeMillis()
                        onMapInteraction()
                    }
                }

                applyMapStyle(map, effectiveNightMode, satelliteMode, navState.activeRoute)

                addOnDidFailLoadingMapListener { errorMessage ->
                    if (isDestroyed) return@addOnDidFailLoadingMapListener
                    Log.w("CoolwalkMapPanel", "MapLibre onDidFailLoadingMap: $errorMessage")
                    mapTilesLoaded = false
                    styleLoadFailed = true
                    mainHandler.post {
                        if (isDestroyed) return@post
                        runCatching {
                            Toast.makeText(
                                context.applicationContext,
                                "Mappa offline/errore stile: ${errorMessage.take(60)}",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        runCatching {
                            map.setStyle(Style.Builder().fromJson(FALLBACK_DARK_STYLE_JSON)) { style ->
                                if (!isDestroyed && style.isFullyLoaded) {
                                    renderRouteOnStyle(style, nativeTracker.latestActiveRoute)
                                    renderSnappedCarPuck(
                                        style = style,
                                        lat = nativeTracker.lastLat,
                                        lon = nativeTracker.lastLon,
                                        bearingDeg = nativeTracker.cameraBearing,
                                        showSnappedPuck = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Apply real style reload ONLY when Day/Night or Satellite state actually changes.
    var lastAppliedStyleKey by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    LaunchedEffect(mapRef, effectiveNightMode, satelliteMode) {
        val map = mapRef ?: return@LaunchedEffect
        val key = effectiveNightMode to satelliteMode
        if (lastAppliedStyleKey != null && lastAppliedStyleKey != key) {
            applyMapStyle(map, effectiveNightMode, satelliteMode, nativeTracker.latestActiveRoute)
        }
        lastAppliedStyleKey = key
    }

    // When phone connects and proxy becomes reachable, apply OkHttpClient and force style reload
    // if MapLibre had failed or not yet loaded tiles during offline tablet boot.
    LaunchedEffect(mapRef, proxyHost, proxyActive) {
        if (proxyHost.isNotBlank()) {
            ensureMapLibreProxyClient(proxyHost)
        }
        val map = mapRef
        if (map != null && proxyHost.isNotBlank() && (styleLoadFailed || !mapTilesLoaded)) {
            applyMapStyle(map, effectiveNightMode, satelliteMode, nativeTracker.latestActiveRoute)
        }
    }

    // Update road signs (Traffic Lights, STOP, Level Crossings) whenever phone sends a new batch or mode changes.
    LaunchedEffect(mapRef, navState.roadSigns, satelliteMode) {
        val map = mapRef ?: return@LaunchedEffect
        if (!isMapSafe()) return@LaunchedEffect
        val signs = navState.roadSigns
        val isSat = satelliteMode
        mainHandler.post {
            if (!isMapSafe()) return@post
            val style = map.style
            if (style != null && style.isFullyLoaded) {
                renderRoadSignsOnStyle(style, signs, isSat)
            }
        }
    }

    // Draw/update the route polyline and center camera with navigation zoom whenever activeRoute changes.
    LaunchedEffect(mapRef, navState.activeRoute?.geometry) {
        val map = mapRef ?: return@LaunchedEffect
        if (!isMapSafe()) return@LaunchedEffect
        val route = navState.activeRoute
        mainHandler.post {
            if (!isMapSafe()) return@post
            val style = map.style
            if (style != null && style.isFullyLoaded) {
                renderRouteOnStyle(style, route)
                // Re-anchor puck layer above the newly added route polyline layers.
                style.removeLayer(CAR_PUCK_LAYER_ID)
                renderSnappedCarPuck(
                    style = style,
                    lat = nativeTracker.lastLat,
                    lon = nativeTracker.lastLon,
                    bearingDeg = nativeTracker.cameraBearing,
                    showSnappedPuck = true,
                )
            }
        }
        if (route != null) {
            val targetLat = nativeTracker.lastLat ?: route.geometry.firstOrNull()?.first ?: route.destinationLat
            val targetLon = nativeTracker.lastLon ?: route.geometry.firstOrNull()?.second ?: route.destinationLon
            animateToDrivingCamera(
                map = map,
                lat = targetLat,
                lon = targetLon,
                mode = orientationMode,
                bearingDeg = currentBearing,
                durationMs = 750,
            )
        }
    }

    // Dedicated anti-bump double-tap detector on MapView surface (never intercepts overlay buttons).
    val currentExpandToggle by rememberUpdatedState(onExpandToggle)
    DisposableEffect(mapView) {
        val density = context.resources.displayMetrics.density
        val maxDragSlopPx = DOUBLE_TAP_DRAG_SLOP_DP * density
        val maxTapDistPx = DOUBLE_TAP_MAX_DIST_DP * density

        var downX = 0f
        var downY = 0f
        var gestureValid = false
        var lastTapUpMs = 0L
        var lastTapUpX = 0f
        var lastTapUpY = 0f
        var lastToggleMs = 0L

        mapView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (event.pointerCount == 1) {
                        downX = event.x
                        downY = event.y
                        gestureValid = true
                    } else {
                        gestureValid = false
                    }
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    gestureValid = false
                }

                MotionEvent.ACTION_MOVE -> {
                    if (gestureValid) {
                        val moved = hypot(event.x - downX, event.y - downY)
                        if (moved > maxDragSlopPx) {
                            gestureValid = false
                        }
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (gestureValid && event.pointerCount == 1) {
                        val now = SystemClock.elapsedRealtime()
                        val dt = now - lastTapUpMs
                        val dist = hypot(event.x - lastTapUpX, event.y - lastTapUpY)
                        if (lastTapUpMs > 0L &&
                            dt in DOUBLE_TAP_MIN_MS..DOUBLE_TAP_MAX_MS &&
                            dist < maxTapDistPx &&
                            (now - lastToggleMs) >= DOUBLE_TAP_COOLDOWN_MS
                        ) {
                            lastToggleMs = now
                            lastTapUpMs = 0L
                            currentExpandToggle()
                        } else {
                            lastTapUpMs = now
                            lastTapUpX = event.x
                            lastTapUpY = event.y
                        }
                    }
                    gestureValid = false
                }

                MotionEvent.ACTION_CANCEL -> {
                    gestureValid = false
                }
            }
            false // Allow MapLibre to process single-finger pan and pinch-zoom normally.
        }
        onDispose {
            mapView.setOnTouchListener(null)
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    Surface(
        modifier = modifier.clip(CoolwalkPalette.CardShape),
        shape = CoolwalkPalette.CardShape,
        color = CoolwalkPalette.CarbonBackground,
        border = CoolwalkPalette.GlassBorder,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(CoolwalkPalette.CarbonBackground),
        ) {
            // Embedded MapLibre Vector Map
            AndroidView(
                factory = { mapView },
                modifier = Modifier
                    .fillMaxSize()
                    .background(CoolwalkPalette.CarbonBackground),
            )

            // Discreet offline / waiting badge when vector tiles have not loaded yet and proxy is not active
            if (!mapTilesLoaded && !proxyActive) {
                Surface(
                    modifier = Modifier.align(Alignment.Center),
                    shape = CoolwalkPalette.PillShape,
                    color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                    border = CoolwalkPalette.GlassBorder,
                ) {
                    Text(
                        text = "In attesa di rete / proxy",
                        style = MaterialTheme.typography.labelMedium,
                        color = CoolwalkPalette.TextSecondary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }

            // Top overlay: Turn-by-Turn Coolwalk Banner (when navigating) OR Search bar + shortcuts
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopStart)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val activeRoute = navState.activeRoute
                val inRoutePreview = navState.routePreviewOptions.isNotEmpty()
                if (activeRoute != null && inRoutePreview) {
                    RoutePreviewOverlayCard(
                        options = navState.routePreviewOptions,
                        selectedIndex = navState.selectedPreviewIndex,
                        avoidTolls = navState.avoidTolls,
                        isRouting = navState.isRouting,
                        onToggleAvoidTolls = onToggleAvoidTolls,
                        onSelectRoute = onSelectPreviewRoute,
                        onStart = onConfirmStartPreviewRoute,
                        onCancel = onStopNavigation,
                    )
                } else if (activeRoute != null) {
                    TurnByTurnBanner(
                        route = activeRoute,
                        isRerouting = navState.isRouting,
                        expanded = expanded,
                        onExpandToggle = onExpandToggle,
                        onStopNavigation = onStopNavigation,
                    )
                    // Compact 3-button Along-Route POI quick bar (Benzinaio / Area di servizio / Parcheggio)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MapShortcutChip(
                            label = "⛽ Benzinaio",
                            accent = navState.alongRoutePoiCategory == "Benzinaio",
                            onClick = { onSearchPoiAlongRoute("Benzinaio") },
                        )
                        MapShortcutChip(
                            label = "☕ Area di servizio",
                            accent = navState.alongRoutePoiCategory == "Area di servizio",
                            onClick = { onSearchPoiAlongRoute("Area di servizio") },
                        )
                        MapShortcutChip(
                            label = "🅿️ Parcheggio",
                            accent = navState.alongRoutePoiCategory == "Parcheggio",
                            onClick = { onSearchPoiAlongRoute("Parcheggio") },
                        )
                        if (navState.isSearchingAlongRoutePoi) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = CoolwalkPalette.AccentCyan,
                            )
                        }
                    }
                    if (navState.alongRoutePois.isNotEmpty()) {
                        AlongRoutePoiOverlayCard(
                            category = navState.alongRoutePoiCategory ?: "POI",
                            pois = navState.alongRoutePois,
                            onSelectPoi = onAddPoiWaypoint,
                            onDismiss = onClearAlongRoutePois,
                        )
                    }
                    activeRoute.nearbyIncident?.let { (incident, distMeters) ->
                        IncidentProximityBanner(
                            incident = incident,
                            distanceMeters = distMeters,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Compact Glass Search Pill
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                            shape = CoolwalkPalette.PillShape,
                            color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                            border = CoolwalkPalette.GlassBorder,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = CoolwalkIcons.Navigation,
                                    contentDescription = null,
                                    tint = CoolwalkPalette.AccentCyan,
                                    modifier = Modifier.size(18.dp),
                                )
                                Box(
                                    modifier = Modifier.weight(1f),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = "Cerca destinazione o indirizzo...",
                                            color = CoolwalkPalette.TextMuted,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            color = CoolwalkPalette.TextPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        cursorBrush = SolidColor(CoolwalkPalette.AccentCyan),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (navState.isSearching || navState.isRouting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = CoolwalkPalette.AccentCyan,
                                    )
                                } else if (searchQuery.isNotBlank()) {
                                    Surface(
                                        onClick = {
                                            onNavigateQuery(searchQuery)
                                            searchQuery = ""
                                        },
                                        shape = CoolwalkPalette.PillShape,
                                        color = CoolwalkPalette.AccentBlue,
                                    ) {
                                        Text(
                                            text = "Cerca",
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }

                        // Expand / Split Toggle Button
                        Surface(
                            onClick = onExpandToggle,
                            shape = CircleShape,
                            color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                            border = CoolwalkPalette.GlassBorder,
                            modifier = Modifier.size(46.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (expanded) CoolwalkIcons.SplitScreen else CoolwalkIcons.Fullscreen,
                                    contentDescription = if (expanded) "Modalità Split" else "Espandi Mappa",
                                    tint = CoolwalkPalette.TextPrimary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    // Compact Favorites & Recents chips row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MapShortcutChip(
                            label = if (homePlace != null) "Casa" else "+ Casa",
                            accent = homePlace != null,
                            onClick = {
                                if (homePlace != null) onNavigatePlace(homePlace)
                                else dialogMode = MapPlaceDialogMode.HOME
                            },
                        )
                        MapShortcutChip(
                            label = if (workPlace != null) "Lavoro" else "+ Lavoro",
                            accent = workPlace != null,
                            onClick = {
                                if (workPlace != null) onNavigatePlace(workPlace)
                                else dialogMode = MapPlaceDialogMode.WORK
                            },
                        )
                        for (place in quickPlaces) {
                            MapShortcutChip(
                                label = place.label,
                                accent = false,
                                onClick = { onNavigatePlace(place) },
                            )
                        }
                        MapShortcutChip(
                            label = "Benzinaio",
                            accent = false,
                            onClick = { onSearchPoi("Benzinaio") },
                        )
                        MapShortcutChip(
                            label = "+ Preferito",
                            accent = false,
                            onClick = { dialogMode = MapPlaceDialogMode.FAVORITE },
                        )
                    }
                    if (tripStats != null && tripStats.distanceKm >= 0.1) {
                        val mins = (tripStats.durationSec / 60L).coerceAtLeast(1L)
                        Surface(
                            shape = CoolwalkPalette.PillShape,
                            color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                            border = CoolwalkPalette.GlassBorder,
                        ) {
                            Text(
                                text = "Viaggio: ${String.format(Locale.ITALIAN, "%.1f", tripStats.distanceKm)} km • $mins min • media ${tripStats.avgSpeedKmh} km/h",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = CoolwalkPalette.TextSecondary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            )
                        }
                    }
                }

                // Photon selectable search results overlay directly on top of the map
                if (navState.searchResults.isNotEmpty() || !navState.searchError.isNullOrBlank()) {
                    SearchResultsOverlayCard(
                        results = navState.searchResults,
                        errorMessage = navState.searchError,
                        onSelect = onSelectSearchResult,
                        onDismiss = onClearSearchResults,
                    )
                }

                // High-contrast Speed Camera / Tutor proximity alert banner with smooth slide+fade animation
                AnimatedVisibility(
                    visible = navState.activeSpeedCameraAlert != null,
                    enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(tween(220)),
                    exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(tween(180)),
                ) {
                    navState.activeSpeedCameraAlert?.let { cameraAlert ->
                        SpeedCameraAlertBanner(alert = cameraAlert)
                    }
                }
            }

            // Right-edge discrete Brightness + Voice Mute + Sun/Moon + Compass + Recenter + discreet "Esterno" button
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(14.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (brightnessPillOpen) {
                        Surface(
                            shape = CoolwalkPalette.PillShape,
                            color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                            border = BorderStroke(1.dp, Color(0x88FFD54F)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "${(effectiveBrightness * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFFD54F),
                                )
                                Slider(
                                    value = effectiveBrightness,
                                    onValueChange = { manualBrightnessOverride = it },
                                    valueRange = 0.10f..1.0f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color(0xFFFFD54F),
                                        activeTrackColor = Color(0xFFFFD54F),
                                        inactiveTrackColor = Color.White.copy(alpha = 0.22f),
                                    ),
                                    modifier = Modifier.width(120.dp),
                                )
                                Surface(
                                    onClick = { manualBrightnessOverride = null },
                                    shape = CoolwalkPalette.PillShape,
                                    color = if (manualBrightnessOverride == null) {
                                        CoolwalkPalette.AccentBlue
                                    } else {
                                        Color.White.copy(alpha = 0.12f)
                                    },
                                ) {
                                    Text(
                                        text = "Auto",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }

                    Surface(
                        onClick = { brightnessPillOpen = !brightnessPillOpen },
                        shape = CircleShape,
                        color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                        border = BorderStroke(
                            1.dp,
                            if (manualBrightnessOverride != null) Color(0xCCFFD54F) else CoolwalkPalette.GlassBorderColor,
                        ),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = CoolwalkIcons.Sun,
                                contentDescription = "Luminosità schermo",
                                tint = if (brightnessPillOpen || manualBrightnessOverride != null) {
                                    Color(0xFFFFD54F)
                                } else {
                                    CoolwalkPalette.TextSecondary
                                },
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }

                Surface(
                    onClick = onToggleVoiceGuidanceMuted,
                    shape = CircleShape,
                    color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                    border = BorderStroke(
                        1.dp,
                        if (navState.voiceGuidanceMuted) Color(0x99EF4444) else CoolwalkPalette.AccentCyan.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier.sizeIn(minWidth = 56.dp, minHeight = 56.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (navState.voiceGuidanceMuted) CoolwalkIcons.VolumeOff else CoolwalkIcons.VolumeUp,
                            contentDescription = if (navState.voiceGuidanceMuted) "Voce navigazione disattivata" else "Voce navigazione attiva",
                            tint = if (navState.voiceGuidanceMuted) Color(0xFFEF4444) else CoolwalkPalette.AccentCyan,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Satellite Hybrid / Standard Map Layer toggle button (next to Sun/Moon)
                Surface(
                    onClick = {
                        val nextSat = !satelliteMode
                        satelliteMode = nextSat
                        mapPrefs.edit().putBoolean("satellite_mode", nextSat).apply()
                    },
                    shape = CircleShape,
                    color = if (satelliteMode) Color(0xE6103048) else CoolwalkPalette.ElevatedSurfaceTranslucent,
                    border = BorderStroke(
                        1.dp,
                        if (satelliteMode) CoolwalkPalette.AccentCyan else CoolwalkPalette.GlassBorderColor,
                    ),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = CoolwalkIcons.Layers,
                            contentDescription = if (satelliteMode) "Vista Satellitare attiva" else "Attiva vista Satellitare",
                            tint = if (satelliteMode) CoolwalkPalette.AccentCyan else CoolwalkPalette.TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Surface(
                    onClick = {
                        val nextNight = !effectiveNightMode
                        sessionNightOverride = nextNight
                        onQuickToggleDayNight(nextNight)
                    },
                    shape = CircleShape,
                    color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                    border = BorderStroke(
                        1.dp,
                        if (effectiveNightMode) CoolwalkPalette.AccentCyan.copy(alpha = 0.55f) else Color(0x99FFB74D),
                    ),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (effectiveNightMode) CoolwalkIcons.Moon else CoolwalkIcons.Sun,
                            contentDescription = if (effectiveNightMode) "Modalità Notte" else "Modalità Giorno",
                            tint = if (effectiveNightMode) CoolwalkPalette.AccentCyan else Color(0xFFFFD54F),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Google Maps-style Compass button: toggles Heading-Up <-> North-Up
                val needleRotation by animateFloatAsState(
                    targetValue = if (orientationMode == MapOrientationMode.NORTH_UP) 0f else -currentBearing,
                    animationSpec = tween(durationMillis = 350),
                    label = "compassNeedle",
                )
                Surface(
                    onClick = {
                        val nextMode = if (orientationMode == MapOrientationMode.HEADING_UP) {
                            MapOrientationMode.NORTH_UP
                        } else {
                            MapOrientationMode.HEADING_UP
                        }
                        orientationMode = nextMode
                        isTrackingGps = true
                        val lat = nativeTracker.lastLat ?: navState.currentLat
                        val lon = nativeTracker.lastLon ?: navState.currentLon
                        if (lat != null && lon != null) {
                            animateToDrivingCamera(
                                map = mapRef,
                                lat = lat,
                                lon = lon,
                                mode = nextMode,
                                bearingDeg = currentBearing,
                            )
                        } else {
                            mapRef?.let { m ->
                                val cur = m.cameraPosition
                                m.animateCamera(
                                    CameraUpdateFactory.newCameraPosition(
                                        CameraPosition.Builder(cur)
                                            .tilt(if (nextMode == MapOrientationMode.HEADING_UP) DRIVING_TILT else 0.0)
                                            .bearing(if (nextMode == MapOrientationMode.HEADING_UP) currentBearing.toDouble() else 0.0)
                                            .build(),
                                    ),
                                    450,
                                )
                            }
                        }
                    },
                    shape = CircleShape,
                    color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                    border = BorderStroke(
                        1.dp,
                        if (orientationMode == MapOrientationMode.HEADING_UP) {
                            CoolwalkPalette.AccentCyan.copy(alpha = 0.55f)
                        } else {
                            CoolwalkPalette.GlassBorderColor
                        },
                    ),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        CompassNeedleGraphic(
                            modifier = Modifier
                                .size(24.dp)
                                .rotate(needleRotation),
                        )
                    }
                }

                // Recenter button: prominent "Ricentra" pill when user manually panned away, circular icon otherwise
                if (!isTrackingGps) {
                    Surface(
                        onClick = {
                            isTrackingGps = true
                            val lat = nativeTracker.lastLat ?: navState.currentLat
                            val lon = nativeTracker.lastLon ?: navState.currentLon
                            if (lat != null && lon != null) {
                                animateToDrivingCamera(
                                    map = mapRef,
                                    lat = lat,
                                    lon = lon,
                                    mode = orientationMode,
                                    bearingDeg = currentBearing,
                                    durationMs = 600,
                                )
                            }
                        },
                        shape = CoolwalkPalette.PillShape,
                        color = CoolwalkPalette.AccentBlue,
                        border = BorderStroke(1.dp, CoolwalkPalette.AccentCyan.copy(alpha = 0.75f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = CoolwalkIcons.Navigation,
                                contentDescription = "Ricentra",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Ricentra",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    }
                } else {
                    Surface(
                        onClick = {
                            isTrackingGps = true
                            val lat = nativeTracker.lastLat ?: navState.currentLat
                            val lon = nativeTracker.lastLon ?: navState.currentLon
                            if (lat != null && lon != null) {
                                animateToDrivingCamera(
                                    map = mapRef,
                                    lat = lat,
                                    lon = lon,
                                    mode = orientationMode,
                                    bearingDeg = currentBearing,
                                    durationMs = 600,
                                )
                            }
                        },
                        shape = CircleShape,
                        color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                        border = BorderStroke(1.dp, CoolwalkPalette.AccentCyan.copy(alpha = 0.45f)),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = CoolwalkIcons.Navigation,
                                contentDescription = "Centra GPS",
                                tint = CoolwalkPalette.AccentCyan,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Small secondary external Google Maps fallback chip
                Surface(
                    onClick = onOpenGoogleMaps,
                    shape = CoolwalkPalette.PillShape,
                    color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                    border = CoolwalkPalette.GlassBorder,
                ) {
                    Text(
                        text = "Esterno",
                        style = MaterialTheme.typography.labelSmall,
                        color = CoolwalkPalette.TextMuted,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            // Bottom-left Google Maps-style Speed + Road Speed Limit badges (+ tunnel DR badge)
            // High zIndex guarantees visibility above MapView in both Split-Screen and Full-Screen.
            val liveSpeedKmh by liveSpeedKmhFlow.collectAsState()
            SpeedAndLimitBadges(
                speedKmh = liveSpeedKmh.takeIf { it > 0 } ?: navState.currentSpeedKmh,
                speedLimitKmh = navState.currentSpeedLimitKmh,
                isTunnelEstimatedGps = isTunnelEstimatedGps,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .zIndex(20f)
                    .padding(start = 14.dp, bottom = 14.dp),
            )

            // Bottom-center overlay slot (hosts the Dynamic Floating Audio Pill in Expanded mode)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp),
            ) {
                bottomOverlay()
            }
        }
    }

    dialogMode?.let { mode ->
        MapSavePlaceDialog(
            mode = mode,
            onDismiss = { dialogMode = null },
            onSave = { label, address ->
                when (mode) {
                    MapPlaceDialogMode.HOME -> onSaveHome(address)
                    MapPlaceDialogMode.WORK -> onSaveWork(address)
                    MapPlaceDialogMode.FAVORITE -> onSaveFavorite(label, address)
                }
                dialogMode = null
            },
        )
    }
}

@Composable
private fun RoutePreviewOverlayCard(
    options: List<ActiveRoute>,
    selectedIndex: Int,
    avoidTolls: Boolean,
    isRouting: Boolean,
    onToggleAvoidTolls: () -> Unit,
    onSelectRoute: (Int) -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
) {
    val destinationTitle = options.firstOrNull()?.destinationLabel ?: "Destinazione"
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color(0xF5111827),
        border = BorderStroke(1.5.dp, CoolwalkPalette.AccentCyan.copy(alpha = 0.6f)),
        shadowElevation = 12.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = destinationTitle,
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Scegli il percorso prima di avviare",
                        color = CoolwalkPalette.TextSecondary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Surface(
                    onClick = onToggleAvoidTolls,
                    shape = CoolwalkPalette.PillShape,
                    color = if (avoidTolls) CoolwalkPalette.AccentBlue else Color.White.copy(alpha = 0.08f),
                    border = BorderStroke(
                        1.dp,
                        if (avoidTolls) CoolwalkPalette.AccentCyan else CoolwalkPalette.GlassBorderColor,
                    ),
                ) {
                    Text(
                        text = if (avoidTolls) "✓ Senza pedaggi" else "Senza pedaggi",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            if (isRouting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = CoolwalkPalette.AccentCyan,
                    )
                    Text(
                        text = "Ricalcolo opzioni percorso...",
                        color = CoolwalkPalette.TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    options.take(2).forEachIndexed { idx, route ->
                        val selected = idx == selectedIndex
                        val mins = (route.totalDurationSeconds / 60.0).roundToInt().coerceAtLeast(1)
                        val km = String.format(Locale.ITALIAN, "%.1f km", route.totalDistanceMeters / 1000.0)
                        Surface(
                            onClick = { onSelectRoute(idx) },
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) Color(0xFF173154) else Color.White.copy(alpha = 0.05f),
                            border = BorderStroke(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) CoolwalkPalette.AccentCyan else CoolwalkPalette.GlassBorderColor,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = if (idx == 0) "Più veloce" else "Alternativo",
                                    color = if (selected) CoolwalkPalette.AccentCyan else CoolwalkPalette.TextMuted,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = "$mins min • $km",
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    onClick = onCancel,
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White.copy(alpha = 0.08f),
                    border = CoolwalkPalette.GlassBorder,
                    modifier = Modifier.weight(0.4f),
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Annulla", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
                Button(
                    onClick = onStart,
                    enabled = !isRouting,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(0.6f),
                ) {
                    Text("Avvia guida", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun AlongRoutePoiOverlayCard(
    category: String,
    pois: List<AlongRoutePoi>,
    onSelectPoi: (AlongRoutePoi) -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color(0xF5111827),
        border = BorderStroke(1.5.dp, CoolwalkPalette.AccentCyan.copy(alpha = 0.65f)),
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$category lungo il percorso (aggiungi tappa)",
                    color = CoolwalkPalette.AccentCyan,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Chiudi",
                    color = CoolwalkPalette.TextSecondary,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            for (poi in pois.take(3)) {
                Surface(
                    onClick = { onSelectPoi(poi) },
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.06f),
                    border = CoolwalkPalette.GlassBorder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = poi.name,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (poi.address.isNotBlank()) {
                                Text(
                                    text = poi.address,
                                    color = CoolwalkPalette.TextSecondary,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Text(
                            text = "+${poi.detourMin} min • +${String.format(Locale.ITALIAN, "%.1f", poi.detourKm)} km",
                            color = Color(0xFF38BDF8),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedCameraAlertBanner(alert: AutoMessage.SpeedCameraAlert) {
    val isTutor = alert.type.equals("TUTOR", ignoreCase = true)
    val accent = if (isTutor) Color(0xFFF59E0B) else Color(0xFFEF4444)
    val label = if (isTutor) "TUTOR" else "AUTOVELOX"

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color(0xF51A1014),
        border = BorderStroke(2.dp, accent),
        shadowElevation = 10.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = CoolwalkIcons.SpeedCamera,
                        contentDescription = label,
                        tint = accent,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column {
                    Text(
                        text = "$label tra ${alert.distanceMeters} m",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Rallenta e verifica la velocità",
                        color = accent,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (alert.maxSpeedKmh != null && alert.maxSpeedKmh!! > 0) {
                Surface(
                    shape = CircleShape,
                    color = Color.White,
                    border = BorderStroke(4.dp, Color(0xFFDC2626)),
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = alert.maxSpeedKmh.toString(),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = Color.Black,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedAndLimitBadges(
    speedKmh: Int,
    speedLimitKmh: Int?,
    isTunnelEstimatedGps: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val safeSpeedKmh = speedKmh.coerceAtLeast(0)
    val hasValidLimit = speedLimitKmh != null && speedLimitKmh > 0
    val isSpeeding = hasValidLimit && safeSpeedKmh > (speedLimitKmh!! + 5)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isTunnelEstimatedGps) {
            Surface(
                shape = CoolwalkPalette.PillShape,
                color = Color(0xE8241C0C),
                border = BorderStroke(1.dp, Color(0xFFF59E0B)),
            ) {
                Text(
                    text = "GPS stimato (galleria)",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFFBBF24),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
        // Current Speed Badge (dark high-contrast circle/pill; red border/text if > limit + 5 km/h)
        Surface(
            shape = CircleShape,
            color = Color(0xF0111622),
            border = BorderStroke(
                width = if (isSpeeding) 2.5.dp else 1.5.dp,
                color = if (isSpeeding) Color(0xFFEF4444) else Color.White.copy(alpha = 0.25f),
            ),
            shadowElevation = 8.dp,
            modifier = Modifier.size(62.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = speedKmh.toString(),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = 24.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (isSpeeding) Color(0xFFEF4444) else Color.White,
                    maxLines = 1,
                )
                Text(
                    text = "km/h",
                    fontSize = 9.sp,
                    lineHeight = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isSpeeding) Color(0xFFFCA5A5) else CoolwalkPalette.TextSecondary,
                    maxLines = 1,
                )
            }
        }

        // Road Speed Limit Sign (classic European white circle with thick red border & black number)
        if (hasValidLimit) {
            Surface(
                shape = CircleShape,
                color = Color.White,
                border = BorderStroke(5.dp, Color(0xFFDC2626)),
                shadowElevation = 8.dp,
                modifier = Modifier.size(56.dp),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = speedLimitKmh.toString(),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = if (speedLimitKmh!! >= 100) 18.sp else 21.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = Color(0xFF0A0D12),
                        maxLines = 1,
                    )
                }
            }
        }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

/**
 * Advances [distanceMeters] along [polyline] starting from the closest projected point to
 * ([startLat], [startLon]), returning Triple(lat, lon, segmentBearingDegrees).
 */
private fun advanceAlongPolyline(
    startLat: Double,
    startLon: Double,
    distanceMeters: Double,
    polyline: List<Pair<Double, Double>>,
): Triple<Double, Double, Double> {
    if (polyline.size < 2) {
        return Triple(startLat, startLon, 0.0)
    }

    val latScale = 111_320.0
    val lonScale = 111_320.0 * cos(Math.toRadians(startLat)).coerceAtLeast(0.01)

    // 1. Project starting position onto the closest segment of the polyline.
    var bestSegIdx = 0
    var bestT = 0.0
    var bestDist = Double.MAX_VALUE
    for (i in 0 until polyline.size - 1) {
        val (aLat, aLon) = polyline[i]
        val (bLat, bLon) = polyline[i + 1]
        val ax = (aLon - startLon) * lonScale
        val ay = (aLat - startLat) * latScale
        val bx = (bLon - startLon) * lonScale
        val by = (bLat - startLat) * latScale
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        val t = if (lenSq > 0.0) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
        val d = hypot(ax + t * dx, ay + t * dy)
        if (d < bestDist) {
            bestDist = d
            bestSegIdx = i
            bestT = t
        }
    }

    // 2. Walk forward along consecutive polyline segments for [distanceMeters].
    var remaining = distanceMeters.coerceAtLeast(0.0)
    var curIdx = bestSegIdx
    var curLat = polyline[curIdx].first + bestT * (polyline[curIdx + 1].first - polyline[curIdx].first)
    var curLon = polyline[curIdx].second + bestT * (polyline[curIdx + 1].second - polyline[curIdx].second)

    while (curIdx < polyline.size - 1) {
        val nextLat = polyline[curIdx + 1].first
        val nextLon = polyline[curIdx + 1].second
        val segDx = (nextLon - curLon) * lonScale
        val segDy = (nextLat - curLat) * latScale
        val segLen = hypot(segDx, segDy)
        val bearingDeg = (Math.toDegrees(atan2(segDx, segDy)) + 360.0) % 360.0

        if (segLen <= 0.1) {
            curIdx++
            if (curIdx < polyline.size) {
                curLat = polyline[curIdx].first
                curLon = polyline[curIdx].second
            }
            continue
        }

        if (remaining <= segLen) {
            val frac = remaining / segLen
            val resLat = curLat + frac * (nextLat - curLat)
            val resLon = curLon + frac * (nextLon - curLon)
            return Triple(resLat, resLon, bearingDeg)
        }

        remaining -= segLen
        curIdx++
        curLat = nextLat
        curLon = nextLon
    }

    val lastIdx = polyline.size - 1
    val prev = polyline[lastIdx - 1]
    val last = polyline[lastIdx]
    val endBearing = (Math.toDegrees(atan2((last.second - prev.second) * lonScale, (last.first - prev.first) * latScale)) + 360.0) % 360.0
    return Triple(last.first, last.second, endBearing)
}

private fun samplePolylinePoints(
    polyline: List<Pair<Double, Double>>,
    maxSamples: Int,
): List<Pair<Double, Double>> {
    if (polyline.size <= maxSamples) return polyline
    val step = (polyline.size - 1).toDouble() / (maxSamples - 1).toDouble()
    return List(maxSamples) { idx ->
        polyline[(idx * step).roundToInt().coerceIn(0, polyline.lastIndex)]
    }
}

private fun latLonToTile(lat: Double, lon: Double, zoom: Int): Triple<Int, Int, Int> {
    val n = 1 shl zoom
    val x = floor(((lon + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
    val latRad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
    val y = floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
    return Triple(zoom, x, y)
}

@Composable
private fun TurnByTurnBanner(
    route: ActiveRoute,
    isRerouting: Boolean,
    expanded: Boolean,
    onExpandToggle: () -> Unit,
    onStopNavigation: () -> Unit,
) {
    val step = route.currentStep
    val maneuverArrow = maneuverArrowGlyph(step?.maneuverType, step?.maneuverModifier)
    val distanceText = formatDistanceMeters(route.distanceToNextManeuverMeters)
    val etaText = "${formatDurationMinutes(route.remainingDurationSeconds)} • ${formatDistanceMeters(route.remainingDistanceMeters)}"

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(22.dp),
                color = Color(0xF010253A),
                border = BorderStroke(1.dp, Color(0xFF29B6F6).copy(alpha = 0.65f)),
                shadowElevation = 10.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // Next turn glyph badge (48dp icon presence)
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF29B6F6).copy(alpha = 0.24f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = maneuverArrow,
                                fontSize = 36.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFF29B6F6),
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = if (isRerouting) "Ricalcolo..." else distanceText,
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        fontSize = 28.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = Color.White,
                                )
                                Text(
                                    text = etaText,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = Color(0xFF81D4FA),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = step?.roadName?.ifBlank { step.instruction } ?: route.destinationLabel,
                                fontSize = 20.sp,
                                lineHeight = 24.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (step != null && step.instruction.isNotBlank() && step.roadName.isNotBlank()) {
                                Text(
                                    text = step.instruction,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.78f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Surface(
                            onClick = onStopNavigation,
                            shape = CoolwalkPalette.PillShape,
                            color = Color(0xFFDC2626),
                        ) {
                            Text(
                                text = "Termina",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }

                    // Integrated Traffic Progress Bar along the route
                    RouteTrafficProgressBar(
                        segments = route.trafficBarSegments,
                        progressFraction = route.routeProgressFraction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    )
                }
            }

            Surface(
                onClick = onExpandToggle,
                shape = CircleShape,
                color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                border = CoolwalkPalette.GlassBorder,
                modifier = Modifier.size(46.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (expanded) CoolwalkIcons.SplitScreen else CoolwalkIcons.Fullscreen,
                        contentDescription = if (expanded) "Modalità Split" else "Espandi Mappa",
                        tint = CoolwalkPalette.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // Compact Lane Guidance strip right below the turn banner (within 600m of maneuver)
        if (route.laneGuidance.lanes.isNotEmpty()) {
            LaneGuidanceStrip(lanes = route.laneGuidance.lanes)
        }
    }
}

@Composable
private fun RouteTrafficProgressBar(
    segments: List<ProtocolTrafficSegment>,
    progressFraction: Float,
    modifier: Modifier = Modifier,
) {
    val safeProgress = progressFraction.coerceIn(0f, 1f)
    val effectiveSegments = segments.ifEmpty { listOf(ProtocolTrafficSegment(0f, 1f, 0)) }

    androidx.compose.foundation.Canvas(
        modifier = modifier.height(10.dp),
    ) {
        val barHeight = 5.dp.toPx()
        val barTop = (size.height - barHeight) / 2f
        val corner = androidx.compose.ui.geometry.CornerRadius(barHeight / 2f, barHeight / 2f)

        // Base track
        drawRoundRect(
            color = Color(0xFF334155),
            topLeft = androidx.compose.ui.geometry.Offset(0f, barTop),
            size = androidx.compose.ui.geometry.Size(size.width, barHeight),
            cornerRadius = corner,
        )

        // Draw upcoming traffic segments colored by severity
        for (seg in effectiveSegments) {
            val segStart = seg.startFraction.coerceIn(0f, 1f)
            val segEnd = seg.endFraction.coerceIn(segStart, 1f)
            val visibleStart = maxOf(segStart, safeProgress)
            if (segEnd <= visibleStart) continue

            val segColor = when (seg.severity) {
                3 -> Color(0xFFEF4444) // Red (jam)
                2 -> Color(0xFFF97316) // Orange (heavy)
                1 -> Color(0xFFEAB308) // Yellow (slow)
                else -> Color(0xFF22C55E) // Green (free flow)
            }
            val x0 = visibleStart * size.width
            val x1 = segEnd * size.width
            drawRoundRect(
                color = segColor,
                topLeft = androidx.compose.ui.geometry.Offset(x0, barTop),
                size = androidx.compose.ui.geometry.Size((x1 - x0).coerceAtLeast(2f), barHeight),
                cornerRadius = corner,
            )
        }

        // Attenuated gray for already-traveled portion
        if (safeProgress > 0f) {
            drawRoundRect(
                color = Color(0xFF64748B).copy(alpha = 0.72f),
                topLeft = androidx.compose.ui.geometry.Offset(0f, barTop),
                size = androidx.compose.ui.geometry.Size(safeProgress * size.width, barHeight),
                cornerRadius = corner,
            )
        }

        // Luminous vehicle position cursor
        val cursorX = (safeProgress * size.width).coerceIn(
            5.dp.toPx(),
            (size.width - 5.dp.toPx()).coerceAtLeast(5.dp.toPx()),
        )
        val centerY = size.height / 2f
        drawCircle(
            color = Color(0xFF38BDF8).copy(alpha = 0.40f),
            radius = 5.5.dp.toPx(),
            center = androidx.compose.ui.geometry.Offset(cursorX, centerY),
        )
        drawCircle(
            color = Color.White,
            radius = 3.2.dp.toPx(),
            center = androidx.compose.ui.geometry.Offset(cursorX, centerY),
        )
    }
}

@Composable
private fun LaneGuidanceStrip(lanes: List<LaneInfo>) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xEB0D1E30),
        border = BorderStroke(1.dp, Color(0xFF38BDF8).copy(alpha = 0.45f)),
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            lanes.forEachIndexed { idx, lane ->
                if (idx > 0) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(22.dp)
                            .background(Color.White.copy(alpha = 0.16f)),
                    )
                }
                val glyph = lane.directions.joinToString("") { laneDirectionGlyph(it) }.ifBlank { "↑" }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (lane.isRecommended) Color(0xFF38BDF8).copy(alpha = 0.20f) else Color.Transparent,
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = glyph,
                        fontSize = 20.sp,
                        fontWeight = if (lane.isRecommended) FontWeight.ExtraBold else FontWeight.Medium,
                        color = if (lane.isRecommended) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.35f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun laneDirectionGlyph(direction: String): String = when (direction.uppercase()) {
    "SHARP_LEFT" -> "↰"
    "LEFT" -> "←"
    "SLIGHT_LEFT" -> "↖"
    "STRAIGHT" -> "↑"
    "SLIGHT_RIGHT" -> "↗"
    "RIGHT" -> "→"
    "SHARP_RIGHT" -> "↱"
    "LEFT_U_TURN", "RIGHT_U_TURN", "UTURN" -> "↺"
    else -> "↑"
}

@Composable
private fun SearchResultsOverlayCard(
    results: List<SearchResultPlace>,
    errorMessage: String?,
    onSelect: (SearchResultPlace) -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color(0xF2121926),
        border = CoolwalkPalette.GlassBorder,
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (results.isNotEmpty()) "Scegli destinazione" else "Ricerca",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = CoolwalkPalette.AccentCyan,
                )
                TextButton(onClick = onDismiss) {
                    Text("Chiudi", color = CoolwalkPalette.TextSecondary)
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFCA5A5),
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }

            if (results.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 210.dp),
                ) {
                    items(results) { place ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(place) }
                                .padding(vertical = 8.dp),
                        ) {
                            Text(
                                text = place.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (place.subtitle.isNotBlank()) {
                                Text(
                                    text = place.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CoolwalkPalette.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    }
                }
            }
        }
    }
}

@Composable
private fun CompassNeedleGraphic(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val halfW = size.width * 0.22f
        val tipTop = size.height * 0.08f
        val tipBottom = size.height * 0.92f

        // North needle (red)
        val northPath = Path().apply {
            moveTo(cx, tipTop)
            lineTo(cx - halfW, cy)
            lineTo(cx + halfW, cy)
            close()
        }
        drawPath(northPath, color = Color(0xFFEF4444))

        // South needle (light silver)
        val southPath = Path().apply {
            moveTo(cx, tipBottom)
            lineTo(cx - halfW, cy)
            lineTo(cx + halfW, cy)
            close()
        }
        drawPath(southPath, color = Color(0xFFD1D5DB))
    }
}

private fun smoothBearing(previousDeg: Float, targetDeg: Float, alpha: Float): Float {
    var diff = (targetDeg - previousDeg + 540f) % 360f - 180f
    if (diff < -180f) diff += 360f
    val smoothed = (previousDeg + alpha * diff) % 360f
    return if (smoothed < 0f) smoothed + 360f else smoothed
}

private fun snapToRouteWithBearing(
    lat: Double,
    lon: Double,
    polyline: List<Pair<Double, Double>>,
    maxSnapMeters: Double,
): Triple<Double, Double, Float>? {
    if (polyline.size < 2) return null
    val latScale = 111_320.0
    val lonScale = 111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01)

    var bestDist = Double.MAX_VALUE
    var bestLat = lat
    var bestLon = lon
    var bestBearing = 0f

    for (i in 0 until polyline.size - 1) {
        val (aLat, aLon) = polyline[i]
        val (bLat, bLon) = polyline[i + 1]
        val ax = (aLon - lon) * lonScale
        val ay = (aLat - lat) * latScale
        val bx = (bLon - lon) * lonScale
        val by = (bLat - lat) * latScale

        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        val t = if (lenSq > 0.0) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
        val px = ax + t * dx
        val py = ay + t * dy
        val dist = hypot(px, py)
        if (dist < bestDist) {
            bestDist = dist
            bestLat = aLat + t * (bLat - aLat)
            bestLon = aLon + t * (bLon - aLon)
            val segBearing = ((Math.toDegrees(atan2(dx, dy)) % 360.0) + 360.0) % 360.0
            bestBearing = segBearing.toFloat()
        }
    }

    return if (bestDist <= maxSnapMeters) Triple(bestLat, bestLon, bestBearing) else null
}

/**
 * Extracts vector road LineLayer IDs from the currently loaded MapLibre style
 * (compatible with both OpenFreeMap Liberty Day and Carto Dark Matter Night).
 */
private fun extractRenderedRoadLayerIds(style: Style): Array<String> {
    if (!style.isFullyLoaded) return emptyArray()
    return runCatching {
        style.layers
            .asSequence()
            .filterIsInstance<LineLayer>()
            .map { it.id }
            .filter { id ->
                val lower = id.lowercase(java.util.Locale.ROOT)
                !lower.startsWith("autodrive-") && (
                    lower.contains("road") ||
                        lower.contains("highway") ||
                        lower.contains("street") ||
                        lower.contains("motorway") ||
                        lower.contains("trunk") ||
                        lower.contains("primary") ||
                        lower.contains("secondary") ||
                        lower.contains("tertiary") ||
                        lower.contains("residential") ||
                        lower.contains("service") ||
                        lower.contains("bridge") ||
                        lower.contains("tunnel") ||
                        lower.contains("transport")
                    )
            }
            .toList()
            .toTypedArray()
    }.getOrDefault(emptyArray())
}

/**
 * Free-drive local Snap-to-Road using MapLibre rendered vector road features within +-24px.
 * Projects (lat, lon) onto the closest road centerline segment within 14m, preferring segments
 * aligned within +-45 degrees of vehicle bearing. Returns null in parking lots/squares (>14m).
 */
private fun snapToRenderedRoad(
    map: MapLibreMap,
    lat: Double,
    lon: Double,
    bearingDeg: Double,
    useBearingFilter: Boolean,
    roadLayerIds: Array<String>,
): Pair<Double, Double>? {
    if (roadLayerIds.isEmpty()) return null
    val style = map.style ?: return null
    if (!style.isFullyLoaded) return null

    return runCatching {
        val screenPt = map.projection.toScreenLocation(LatLng(lat, lon))
        val queryRect = RectF(
            screenPt.x - FREE_DRIVE_SNAP_QUERY_RADIUS_PX,
            screenPt.y - FREE_DRIVE_SNAP_QUERY_RADIUS_PX,
            screenPt.x + FREE_DRIVE_SNAP_QUERY_RADIUS_PX,
            screenPt.y + FREE_DRIVE_SNAP_QUERY_RADIUS_PX,
        )
        val features = map.queryRenderedFeatures(queryRect, *roadLayerIds)
        if (features.isEmpty()) return null

        val latScale = 111_320.0
        val lonScale = 111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01)

        var bestDist = Double.MAX_VALUE
        var bestLat = lat
        var bestLon = lon
        var foundCompatible = false

        fun evaluateLineString(ls: LineString) {
            val pts = ls.coordinates()
            if (pts.size < 2) return
            for (i in 0 until pts.lastIndex) {
                val p1 = pts[i]
                val p2 = pts[i + 1]
                val aLat = p1.latitude()
                val aLon = p1.longitude()
                val bLat = p2.latitude()
                val bLon = p2.longitude()

                val ax = (aLon - lon) * lonScale
                val ay = (aLat - lat) * latScale
                val bx = (bLon - lon) * lonScale
                val by = (bLat - lat) * latScale

                val dx = bx - ax
                val dy = by - ay
                val lenSq = dx * dx + dy * dy
                if (lenSq < 1e-4) continue

                val t = (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0)
                val projX = ax + t * dx
                val projY = ay + t * dy
                val distM = hypot(projX, projY)
                if (distM > FREE_DRIVE_SNAP_MAX_METERS) continue

                if (useBearingFilter) {
                    val segBearing = ((Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0)
                    val diffFwd = abs(((segBearing - bearingDeg + 540.0) % 360.0) - 180.0)
                    val diffRev = abs(((((segBearing + 180.0) % 360.0) - bearingDeg + 540.0) % 360.0) - 180.0)
                    val minAngleDiff = minOf(diffFwd, diffRev)
                    if (minAngleDiff > FREE_DRIVE_SNAP_MAX_ANGLE_DEG) continue
                }

                if (distM < bestDist) {
                    bestDist = distM
                    bestLat = aLat + t * (bLat - aLat)
                    bestLon = aLon + t * (bLon - aLon)
                    foundCompatible = true
                }
            }
        }

        for (feature in features) {
            when (val geom = feature.geometry()) {
                is LineString -> evaluateLineString(geom)
                is MultiLineString -> {
                    for (ls in geom.lineStrings()) {
                        evaluateLineString(ls)
                    }
                }
            }
        }

        if (foundCompatible && bestDist <= FREE_DRIVE_SNAP_MAX_METERS) {
            bestLat to bestLon
        } else {
            null
        }
    }.getOrNull()
}

private val androidAutoNavPuckBitmap: Bitmap by lazy {
    createAndroidAutoNavPuckBitmap()
}

/**
 * Generates a sharp 128x128 px Android Auto-style navigation puck bitmap:
 * soft cyan/blue outer halo + drop-shadowed white disc + bold #1A73E8 directional chevron.
 */
private fun createAndroidAutoNavPuckBitmap(): Bitmap {
    val size = 128
    val cx = size / 2f
    val cy = size / 2f
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)

    // 1. Soft semi-transparent outer blue halo
    val haloPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy,
            62f,
            intArrayOf(
                AndroidColor.argb(125, 26, 115, 232),
                AndroidColor.argb(65, 56, 189, 248),
                AndroidColor.argb(0, 26, 115, 232),
            ),
            floatArrayOf(0.45f, 0.78f, 1.0f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawCircle(cx, cy, 62f, haloPaint)

    // 2. Subtle drop shadow underneath white circle
    val shadowPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(90, 0, 0, 0)
        style = AndroidPaint.Style.FILL
    }
    canvas.drawCircle(cx, cy + 2.5f, 41f, shadowPaint)

    // 3. Solid white disc
    val whiteDiscPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = AndroidPaint.Style.FILL
    }
    canvas.drawCircle(cx, cy, 39.5f, whiteDiscPaint)

    // 4. Crisp Android Auto blue (#1A73E8) directional arrow pointing UP (North = 0 deg)
    val arrowPath = AndroidPath().apply {
        moveTo(cx, cy - 26f)          // top tip
        lineTo(cx + 21f, cy + 20f)    // bottom-right wing
        lineTo(cx, cy + 10.5f)        // center-bottom notch
        lineTo(cx - 21f, cy + 20f)    // bottom-left wing
        close()
    }
    val arrowPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#1A73E8")
        style = AndroidPaint.Style.FILL
        strokeJoin = AndroidPaint.Join.ROUND
    }
    canvas.drawPath(arrowPath, arrowPaint)

    return bitmap
}

private fun renderSnappedCarPuck(
    style: Style,
    lat: Double?,
    lon: Double?,
    bearingDeg: Float = 0f,
    showSnappedPuck: Boolean,
) {
    if (!style.isFullyLoaded) return
    runCatching {
        if (!showSnappedPuck || lat == null || lon == null) {
            style.removeLayer(CAR_PUCK_LAYER_ID)
            style.removeSource(CAR_PUCK_SOURCE_ID)
            return
        }
        val normalizedBearing = ((bearingDeg % 360f) + 360f) % 360f
        val pointJson = """
            {
              "type": "Feature",
              "properties": {
                "bearing": $normalizedBearing
              },
              "geometry": {
                "type": "Point",
                "coordinates": [$lon, $lat]
              }
            }
        """.trimIndent()
        val existingSource = style.getSourceAs<GeoJsonSource>(CAR_PUCK_SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(pointJson)
        } else {
            style.addSource(GeoJsonSource(CAR_PUCK_SOURCE_ID, pointJson))
        }
        if (style.getImage(CAR_PUCK_IMAGE_ID) == null) {
            style.addImage(CAR_PUCK_IMAGE_ID, androidAutoNavPuckBitmap)
        }
        if (style.getLayer(CAR_PUCK_LAYER_ID) == null) {
            val puckLayer = SymbolLayer(CAR_PUCK_LAYER_ID, CAR_PUCK_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(CAR_PUCK_IMAGE_ID),
                PropertyFactory.iconSize(0.85f),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconRotate(Expression.get("bearing")),
            )
            style.addLayer(puckLayer)
        }
    }
}

private fun deduplicatePlaces(places: List<SavedPlace>): List<SavedPlace> {
    val kept = mutableListOf<SavedPlace>()
    for (candidate in places) {
        val candLabel = candidate.label.trim().lowercase(Locale.ITALIAN)
        val candAddr = candidate.address?.trim()?.lowercase(Locale.ITALIAN).orEmpty()
        val isDup = kept.any { existing ->
            val existLabel = existing.label.trim().lowercase(Locale.ITALIAN)
            val existAddr = existing.address?.trim()?.lowercase(Locale.ITALIAN).orEmpty()
            val sameLabel = candLabel.isNotEmpty() && candLabel == existLabel
            val sameAddr = candAddr.isNotEmpty() && candAddr == existAddr
            val closeBy = if (
                candidate.lat != null && candidate.lon != null &&
                existing.lat != null && existing.lon != null
            ) {
                val latScale = 111_320.0
                val lonScale = 111_320.0 * cos(Math.toRadians(candidate.lat!!)).coerceAtLeast(0.01)
                val distM = hypot(
                    (candidate.lon!! - existing.lon!!) * lonScale,
                    (candidate.lat!! - existing.lat!!) * latScale,
                )
                distM < 100.0
            } else {
                false
            }
            sameLabel || sameAddr || closeBy
        }
        if (!isDup) {
            kept.add(candidate)
        }
    }
    return kept
}

@Composable
private fun IncidentProximityBanner(
    incident: TrafficIncident,
    distanceMeters: Double,
) {
    val isCritical = incident.kind == IncidentKind.ROAD_CLOSED || incident.kind == IncidentKind.ACCIDENT
    val glyph = when (incident.kind) {
        IncidentKind.ROAD_CLOSED -> "⛔"
        IncidentKind.ROADWORKS -> "🚧"
        IncidentKind.ACCIDENT -> "⚠️"
        IncidentKind.TRAFFIC_JAM -> "🚗"
        IncidentKind.OTHER -> "⚠️"
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = if (isCritical) Color(0xF25C1616) else Color(0xF25A350E),
        border = BorderStroke(
            2.dp,
            if (isCritical) Color(0xFFF44336) else Color(0xFFFF9800),
        ),
        shadowElevation = 10.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier.size(34.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = glyph, fontSize = 26.sp)
            }
            Text(
                text = "Tra ${formatDistanceMeters(distanceMeters)}: ${incident.description}",
                fontSize = 19.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun renderRouteOnStyle(style: Style, route: ActiveRoute?) {
    if (!style.isFullyLoaded) return
    runCatching {
        style.removeLayer(INCIDENTS_LABEL_LAYER_ID)
        style.removeLayer(INCIDENTS_CIRCLE_LAYER_ID)
        style.removeSource(INCIDENTS_SOURCE_ID)
        style.removeLayer(TRAFFIC_SEV_LAYER_ID)
        style.removeSource(TRAFFIC_SEV_SOURCE_ID)
        style.removeLayer(TRAFFIC_MOD_LAYER_ID)
        style.removeSource(TRAFFIC_MOD_SOURCE_ID)
        style.removeLayer(ROUTE_LAYER_ID)
        style.removeSource(ROUTE_SOURCE_ID)

        if (route == null || route.geometry.size < 2) return

        val coordsJson = route.geometry.joinToString(",") { (lat, lon) -> "[$lon,$lat]" }
        val geoJson = """
            {
              "type": "Feature",
              "geometry": {
                "type": "LineString",
                "coordinates": [$coordsJson]
              }
            }
        """.trimIndent()

        style.addSource(GeoJsonSource(ROUTE_SOURCE_ID, geoJson))
        val lineLayer = LineLayer(ROUTE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
            PropertyFactory.lineColor("#29B6F6"),
            PropertyFactory.lineWidth(6.5f),
            PropertyFactory.lineOpacity(0.95f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
        style.addLayer(lineLayer)

        // Overlay moderate traffic segments in orange (#FF9800).
        val moderateSegs = route.trafficSegments.filter { it.severity == TrafficSeverity.MODERATE }
        if (moderateSegs.isNotEmpty()) {
            val features = moderateSegs.joinToString(",") { seg ->
                val pts = seg.coordinates.joinToString(",") { (lat, lon) -> "[$lon,$lat]" }
                """{"type":"Feature","geometry":{"type":"LineString","coordinates":[$pts]}}"""
            }
            style.addSource(
                GeoJsonSource(TRAFFIC_MOD_SOURCE_ID, """{"type":"FeatureCollection","features":[$features]}"""),
            )
            style.addLayer(
                LineLayer(TRAFFIC_MOD_LAYER_ID, TRAFFIC_MOD_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor("#FF9800"),
                    PropertyFactory.lineWidth(7.0f),
                    PropertyFactory.lineOpacity(0.95f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                ),
            )
        }

        // Overlay severe congestion / roadworks / closures in red (#F44336).
        val severeSegs = route.trafficSegments.filter { it.severity == TrafficSeverity.SEVERE }
        if (severeSegs.isNotEmpty()) {
            val features = severeSegs.joinToString(",") { seg ->
                val pts = seg.coordinates.joinToString(",") { (lat, lon) -> "[$lon,$lat]" }
                """{"type":"Feature","geometry":{"type":"LineString","coordinates":[$pts]}}"""
            }
            style.addSource(
                GeoJsonSource(TRAFFIC_SEV_SOURCE_ID, """{"type":"FeatureCollection","features":[$features]}"""),
            )
            style.addLayer(
                LineLayer(TRAFFIC_SEV_LAYER_ID, TRAFFIC_SEV_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor("#F44336"),
                    PropertyFactory.lineWidth(7.5f),
                    PropertyFactory.lineOpacity(0.98f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                ),
            )
        }

        // Overlay traffic incidents (road closed, roadworks, accidents) as warning markers.
        if (route.incidents.isNotEmpty()) {
            val incFeatures = route.incidents.joinToString(",") { inc ->
                val glyph = when (inc.kind) {
                    IncidentKind.ROAD_CLOSED -> "!"
                    IncidentKind.ROADWORKS -> "W"
                    IncidentKind.ACCIDENT -> "X"
                    IncidentKind.TRAFFIC_JAM -> "T"
                    IncidentKind.OTHER -> "!"
                }
                """{"type":"Feature","geometry":{"type":"Point","coordinates":[${inc.lon},${inc.lat}]},"properties":{"glyph":"$glyph"}}"""
            }
            style.addSource(
                GeoJsonSource(INCIDENTS_SOURCE_ID, """{"type":"FeatureCollection","features":[$incFeatures]}"""),
            )
            style.addLayer(
                CircleLayer(INCIDENTS_CIRCLE_LAYER_ID, INCIDENTS_SOURCE_ID).withProperties(
                    PropertyFactory.circleColor("#F44336"),
                    PropertyFactory.circleRadius(10.0f),
                    PropertyFactory.circleStrokeColor("#FFFFFF"),
                    PropertyFactory.circleStrokeWidth(2.0f),
                ),
            )
            style.addLayer(
                SymbolLayer(INCIDENTS_LABEL_LAYER_ID, INCIDENTS_SOURCE_ID).withProperties(
                    PropertyFactory.textField("{glyph}"),
                    PropertyFactory.textColor("#FFFFFF"),
                    PropertyFactory.textSize(11.0f),
                    PropertyFactory.textAllowOverlap(true),
                ),
            )
        }
    }
}

private fun maneuverArrowGlyph(type: String?, modifier: String?): String {
    return when {
        type == "arrive" -> "⚑"
        type == "roundabout" || type == "rotary" -> "⟳"
        modifier == "uturn" -> "↶"
        modifier == "left" || modifier == "sharp left" -> "↰"
        modifier == "slight left" -> "↖"
        modifier == "right" || modifier == "sharp right" -> "↱"
        modifier == "slight right" -> "↗"
        else -> "↑"
    }
}

private fun formatDistanceMeters(meters: Double): String {
    val safe = meters.coerceAtLeast(0.0)
    return if (safe >= 1000.0) {
        String.format(Locale.ITALIAN, "%.1f km", safe / 1000.0)
    } else {
        val rounded = ((safe / 10.0).roundToInt() * 10).coerceAtLeast(10)
        "$rounded m"
    }
}

private fun formatDurationMinutes(seconds: Double): String {
    val mins = (seconds / 60.0).roundToInt().coerceAtLeast(1)
    return if (mins >= 60) {
        val h = mins / 60
        val m = mins % 60
        "${h}h ${m}m"
    } else {
        "$mins min"
    }
}

@Composable
private fun MapShortcutChip(
    label: String,
    accent: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CoolwalkPalette.PillShape,
        color = if (accent) {
            CoolwalkPalette.AccentBlue.copy(alpha = 0.28f)
        } else {
            CoolwalkPalette.ElevatedSurfaceTranslucent
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (accent) CoolwalkPalette.AccentCyan.copy(alpha = 0.45f) else CoolwalkPalette.GlassBorderColor,
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (accent) FontWeight.SemiBold else FontWeight.Medium,
            color = CoolwalkPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun MapSavePlaceDialog(
    mode: MapPlaceDialogMode,
    onDismiss: () -> Unit,
    onSave: (label: String, address: String) -> Unit,
) {
    var label by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }

    val title = when (mode) {
        MapPlaceDialogMode.HOME -> "Imposta indirizzo Casa"
        MapPlaceDialogMode.WORK -> "Imposta indirizzo Lavoro"
        MapPlaceDialogMode.FAVORITE -> "Aggiungi Preferito"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mode == MapPlaceDialogMode.FAVORITE) {
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("Nome (es. Palestra)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("Indirizzo o luogo") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(label, address) },
                enabled = address.isNotBlank(),
            ) {
                Text("Salva")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annulla")
            }
        },
    )
}

private val roadSignTrafficLightBitmap: Bitmap by lazy { createTrafficLightBitmap() }
private val roadSignStopBitmap: Bitmap by lazy { createStopSignBitmap() }
private val roadSignLevelCrossingBitmap: Bitmap by lazy { createLevelCrossingBitmap() }

private fun createTrafficLightBitmap(): Bitmap {
    val size = 64
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val border = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = AndroidPaint.Style.FILL
    }
    c.drawRoundRect(15f, 4f, 49f, 60f, 10f, 10f, border)
    val body = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#181C24")
        style = AndroidPaint.Style.FILL
    }
    c.drawRoundRect(18f, 7f, 46f, 57f, 8f, 8f, body)
    val red = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.parseColor("#EF4444") }
    val yellow = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.parseColor("#FBBF24") }
    val green = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.parseColor("#22C55E") }
    c.drawCircle(32f, 17f, 6.2f, red)
    c.drawCircle(32f, 32f, 6.2f, yellow)
    c.drawCircle(32f, 47f, 6.2f, green)
    return bmp
}

private fun createStopSignBitmap(): Bitmap {
    val size = 64
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val cx = size / 2f
    val cy = size / 2f

    fun octagon(r: Float): AndroidPath {
        val p = AndroidPath()
        for (i in 0 until 8) {
            val angle = Math.toRadians(22.5 + i * 45.0)
            val x = cx + (r * cos(angle)).toFloat()
            val y = cy + (r * sin(angle)).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        return p
    }
    val whitePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = AndroidPaint.Style.FILL
    }
    val redPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#DC2626")
        style = AndroidPaint.Style.FILL
    }
    val textPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        textSize = 15.5f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = AndroidPaint.Align.CENTER
    }
    c.drawPath(octagon(29f), whitePaint)
    c.drawPath(octagon(25.5f), redPaint)
    val fm = textPaint.fontMetrics
    val baseline = cy - (fm.ascent + fm.descent) / 2f
    c.drawText("STOP", cx, baseline, textPaint)
    return bmp
}

private fun createLevelCrossingBitmap(): Bitmap {
    val size = 64
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val bgStroke = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = AndroidPaint.Style.STROKE
        strokeWidth = 14f
        strokeCap = AndroidPaint.Cap.ROUND
    }
    val redStroke = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#DC2626")
        style = AndroidPaint.Style.STROKE
        strokeWidth = 8.5f
        strokeCap = AndroidPaint.Cap.ROUND
    }
    val innerWhite = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = AndroidPaint.Style.STROKE
        strokeWidth = 3.2f
        strokeCap = AndroidPaint.Cap.ROUND
    }
    c.drawLine(12f, 12f, 52f, 52f, bgStroke)
    c.drawLine(52f, 12f, 12f, 52f, bgStroke)
    c.drawLine(12f, 12f, 52f, 52f, redStroke)
    c.drawLine(52f, 12f, 12f, 52f, redStroke)
    c.drawLine(24f, 24f, 40f, 40f, innerWhite)
    c.drawLine(40f, 24f, 24f, 40f, innerWhite)
    return bmp
}

private fun renderRoadSignsOnStyle(
    style: Style,
    signs: List<RoadSignPoint>,
    isSatellite: Boolean,
) {
    if (!style.isFullyLoaded) return
    runCatching {
        if (isSatellite || signs.isEmpty()) {
            style.removeLayer(ROAD_SIGNS_LAYER_ID)
            style.removeSource(ROAD_SIGNS_SOURCE_ID)
            return
        }
        if (style.getImage(SIGN_IMG_TRAFFIC_LIGHT) == null) {
            style.addImage(SIGN_IMG_TRAFFIC_LIGHT, roadSignTrafficLightBitmap)
        }
        if (style.getImage(SIGN_IMG_STOP) == null) {
            style.addImage(SIGN_IMG_STOP, roadSignStopBitmap)
        }
        if (style.getImage(SIGN_IMG_LEVEL_CROSSING) == null) {
            style.addImage(SIGN_IMG_LEVEL_CROSSING, roadSignLevelCrossingBitmap)
        }

        val featuresJson = buildString {
            append("{\"type\":\"FeatureCollection\",\"features\":[")
            var first = true
            for (s in signs) {
                val iconId = when (s.type) {
                    "TRAFFIC_LIGHT" -> SIGN_IMG_TRAFFIC_LIGHT
                    "STOP" -> SIGN_IMG_STOP
                    "LEVEL_CROSSING" -> SIGN_IMG_LEVEL_CROSSING
                    else -> continue
                }
                if (!first) append(',')
                first = false
                append("{\"type\":\"Feature\",\"properties\":{\"icon\":\"")
                append(iconId)
                append("\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[")
                append(s.lon)
                append(',')
                append(s.lat)
                append("]}}")
            }
            append("]}")
        }

        val existingSource = style.getSourceAs<GeoJsonSource>(ROAD_SIGNS_SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(featuresJson)
        } else {
            style.addSource(GeoJsonSource(ROAD_SIGNS_SOURCE_ID, featuresJson))
        }

        if (style.getLayer(ROAD_SIGNS_LAYER_ID) == null) {
            val layer = SymbolLayer(ROAD_SIGNS_LAYER_ID, ROAD_SIGNS_SOURCE_ID).apply {
                minZoom = 15.2f
                setProperties(
                    PropertyFactory.iconImage(Expression.get("icon")),
                    PropertyFactory.iconSize(0.52f),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                )
            }
            if (style.getLayer(CAR_PUCK_LAYER_ID) != null) {
                style.addLayerBelow(layer, CAR_PUCK_LAYER_ID)
            } else {
                style.addLayer(layer)
            }
        }
    }
}

/**
 * Widens and clarifies ALL vector road layers (including tertiary, minor, residential, service,
 * unclassified), adds subtle dashed carriageway centerlines on primary/secondary/tertiary roads
 * at zoom >= 15.5, and ensures POI/place SymbolLayers remain visible and crisp in Day & Night.
 */
private fun enhanceRoadWidthsForDriving(style: Style, nightMode: Boolean) {
    val centerlineSpecs = mutableListOf<Triple<String, LineLayer, String>>()

    for (layer in style.layers.toList()) {
        val id = layer.id.lowercase(Locale.ROOT)
        if (id.startsWith("autodrive-")) continue

        when (layer) {
            is LineLayer -> {
                val srcLayer = runCatching { layer.sourceLayer.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
                if (id.contains("rail") ||
                    id.contains("ferry") ||
                    id.contains("boundary") ||
                    id.contains("admin") ||
                    id.contains("aeroway") ||
                    id.contains("water")
                ) {
                    continue
                }
                val isRoadLayer = id.contains("road") ||
                    srcLayer.contains("transportation") ||
                    srcLayer.contains("road") ||
                    id.contains("street") ||
                    id.contains("highway") ||
                    id.contains("motorway") ||
                    id.contains("trunk") ||
                    id.contains("primary") ||
                    id.contains("secondary") ||
                    id.contains("tertiary") ||
                    id.contains("minor") ||
                    id.contains("residential") ||
                    id.contains("service") ||
                    id.contains("unclassified") ||
                    id.contains("path") ||
                    id.contains("link") ||
                    id.contains("tunnel") ||
                    id.contains("bridge") ||
                    id.contains("transport")
                if (!isRoadLayer) continue

                val isCasing = id.contains("casing") || id.contains("outline")
                val casingBonus = if (isCasing) 4.0f else 0f
                val isMotorwayOrTrunk = id.contains("motorway") || id.contains("trunk") || id.contains("highway")
                val isPrimary = id.contains("primary") || id.contains("major")
                val isSecondaryOrTertiary = id.contains("secondary") || id.contains("tertiary")
                val isMinorOrResidential = id.contains("minor") ||
                    id.contains("residential") ||
                    id.contains("service") ||
                    id.contains("unclassified") ||
                    id.contains("path")

                // Lower overly restrictive minZoom so tertiary/residential roads are always visible.
                runCatching {
                    val targetMinZoom = when {
                        isMotorwayOrTrunk || isPrimary || isSecondaryOrTertiary -> 12.0f
                        isMinorOrResidential -> 13.5f
                        else -> 13.0f
                    }
                    if (layer.minZoom > targetMinZoom) {
                        layer.minZoom = targetMinZoom
                    }
                }

                val widthExpr = when {
                    isMotorwayOrTrunk -> {
                        Expression.interpolate(
                            Expression.exponential(1.5f),
                            Expression.zoom(),
                            Expression.stop(12, 4.5f + casingBonus),
                            Expression.stop(15, 11.0f + casingBonus),
                            Expression.stop(17, 22.0f + casingBonus),
                            Expression.stop(19, 36.0f + casingBonus),
                        )
                    }

                    isPrimary -> {
                        Expression.interpolate(
                            Expression.exponential(1.5f),
                            Expression.zoom(),
                            Expression.stop(12, 3.5f + casingBonus),
                            Expression.stop(15, 9.5f + casingBonus),
                            Expression.stop(17, 19.0f + casingBonus),
                            Expression.stop(19, 30.0f + casingBonus),
                        )
                    }

                    isSecondaryOrTertiary -> {
                        Expression.interpolate(
                            Expression.exponential(1.5f),
                            Expression.zoom(),
                            Expression.stop(12, 2.5f + casingBonus),
                            Expression.stop(15, 7.5f + casingBonus),
                            Expression.stop(17, 15.5f + casingBonus),
                            Expression.stop(19, 25.0f + casingBonus),
                        )
                    }

                    else -> {
                        Expression.interpolate(
                            Expression.exponential(1.5f),
                            Expression.zoom(),
                            Expression.stop(12, 1.8f + casingBonus),
                            Expression.stop(15, 5.8f + casingBonus),
                            Expression.stop(17, 12.5f + casingBonus),
                            Expression.stop(19, 20.5f + casingBonus),
                        )
                    }
                }

                runCatching {
                    layer.setProperties(
                        PropertyFactory.visibility(Property.VISIBLE),
                        PropertyFactory.lineWidth(widthExpr),
                    )
                    if (isCasing) {
                        layer.setProperties(
                            PropertyFactory.lineColor(if (nightMode) "#111827" else "#64748B"),
                            PropertyFactory.lineOpacity(if (nightMode) 0.95f else 0.85f),
                        )
                    } else if (!nightMode && isMinorOrResidential) {
                        layer.setProperties(
                            PropertyFactory.lineColor("#F8FAFC"),
                            PropertyFactory.lineOpacity(0.96f),
                        )
                    }
                }

                // Queue dashed centerline overlay for primary, secondary & tertiary non-casing road layers.
                if (!isCasing && (isPrimary || isSecondaryOrTertiary) &&
                    !id.contains("link") && !id.contains("tunnel")
                ) {
                    val srcId = runCatching { layer.sourceId }.getOrNull().orEmpty()
                    if (srcId.isNotBlank()) {
                        centerlineSpecs.add(Triple(layer.id, layer, srcId))
                    }
                }
            }

            is SymbolLayer -> {
                val isPoiOrPlace = id.contains("poi") ||
                    id.contains("place") ||
                    id.contains("label") ||
                    id.contains("shop") ||
                    id.contains("amenity") ||
                    id.contains("road") ||
                    id.contains("name")
                if (!isPoiOrPlace) continue

                runCatching {
                    if ((id.contains("poi") || id.contains("shop") || id.contains("amenity")) && layer.minZoom > 14.5f) {
                        layer.minZoom = 14.5f
                    }
                    layer.setProperties(
                        PropertyFactory.visibility(Property.VISIBLE),
                        PropertyFactory.textAllowOverlap(false),
                        PropertyFactory.textHaloWidth(1.8f),
                        PropertyFactory.textColor(if (nightMode) "#F8FAFC" else "#0F172A"),
                        PropertyFactory.textHaloColor(if (nightMode) "#0B0E14" else "#FFFFFF"),
                    )
                }
            }
        }
    }

    // Add lightweight dashed carriageway centerline on primary/secondary/tertiary roads (zoom >= 15.5).
    for ((baseLayerId, baseLayer, srcId) in centerlineSpecs.take(12)) {
        val centerId = "autodrive-centerline-$baseLayerId"
        if (style.getLayer(centerId) != null) continue
        runCatching {
            val centerLayer = LineLayer(centerId, srcId).apply {
                val sl = baseLayer.sourceLayer
                if (!sl.isNullOrBlank()) {
                    sourceLayer = sl
                }
                baseLayer.filter?.let { setFilter(it) }
                minZoom = 15.5f
                setProperties(
                    PropertyFactory.visibility(Property.VISIBLE),
                    PropertyFactory.lineColor(if (nightMode) "#E2E8F0" else "#94A3B8"),
                    PropertyFactory.lineOpacity(if (nightMode) 0.52f else 0.60f),
                    PropertyFactory.lineWidth(1.25f),
                    PropertyFactory.lineDasharray(arrayOf(2.0f, 2.5f)),
                    PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
                )
            }
            style.addLayerAbove(centerLayer, baseLayerId)
        }
    }
}

/**
 * Boosts road stroke contrast and label legibility in Night mode so streets remain
 * clearly marked even with ambient daylight in the car cabin.
 */
private fun enhanceNightRoadContrast(style: Style) {
    for (layer in style.layers) {
        val id = layer.id.lowercase(Locale.ROOT)
        if (id.startsWith("autodrive-")) continue
        when (layer) {
            is LineLayer -> {
                val srcLayer = runCatching { layer.sourceLayer.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
                val isRoadLayer = id.contains("road") ||
                    srcLayer.contains("transportation") ||
                    srcLayer.contains("road") ||
                    id.contains("street") ||
                    id.contains("highway") ||
                    id.contains("motorway") ||
                    id.contains("trunk") ||
                    id.contains("primary") ||
                    id.contains("secondary") ||
                    id.contains("tertiary") ||
                    id.contains("minor") ||
                    id.contains("residential") ||
                    id.contains("service") ||
                    id.contains("unclassified") ||
                    id.contains("link") ||
                    id.contains("tunnel") ||
                    id.contains("bridge")
                if (!isRoadLayer) continue
                if (id.contains("casing") || id.contains("outline")) continue

                when {
                    id.contains("motorway") || id.contains("trunk") || id.contains("highway") -> {
                        runCatching {
                            layer.setProperties(
                                PropertyFactory.lineColor("#38BDF8"),
                                PropertyFactory.lineOpacity(0.98f),
                            )
                        }
                    }

                    id.contains("primary") || id.contains("major") -> {
                        runCatching {
                            layer.setProperties(
                                PropertyFactory.lineColor("#CBD5E1"),
                                PropertyFactory.lineOpacity(0.96f),
                            )
                        }
                    }

                    id.contains("secondary") || id.contains("tertiary") -> {
                        runCatching {
                            layer.setProperties(
                                PropertyFactory.lineColor("#94A3B8"),
                                PropertyFactory.lineOpacity(0.94f),
                            )
                        }
                    }

                    else -> {
                        runCatching {
                            layer.setProperties(
                                PropertyFactory.lineColor("#64748B"),
                                PropertyFactory.lineOpacity(0.92f),
                            )
                        }
                    }
                }
            }

            is SymbolLayer -> {
                if (id.contains("road") || id.contains("label") || id.contains("place") || id.contains("name") || id.contains("poi")) {
                    runCatching {
                        layer.setProperties(
                            PropertyFactory.textSize(14.5f),
                            PropertyFactory.textColor("#FFFFFF"),
                            PropertyFactory.textHaloColor("#0B0E14"),
                            PropertyFactory.textHaloWidth(2.0f),
                        )
                    }
                }
            }
        }
    }
}

package com.autodrive.headunit.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.autodrive.headunit.navigation.ActiveRoute
import com.autodrive.headunit.navigation.NavigationUiState
import com.autodrive.headunit.navigation.SearchResultPlace
import com.autodrive.headunit.navigation.SolarCalculator
import com.autodrive.protocol.PlaceCategory
import com.autodrive.protocol.SavedPlace
import kotlinx.coroutines.delay
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale
import kotlin.math.roundToInt

private const val MAP_DAY_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
private const val MAP_NIGHT_STYLE_URL = "https://tiles.openfreemap.org/styles/dark"
private const val ROUTE_SOURCE_ID = "autodrive-route-source"
private const val ROUTE_LAYER_ID = "autodrive-route-layer"
private const val MAP_PREFS_NAME = "headunit_map_prefs"
private const val KEY_MAP_THEME_MODE = "map_theme_mode"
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

enum class MapThemeMode {
    AUTO,
    DAY,
    NIGHT,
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
    expanded: Boolean,
    proxyActive: Boolean = false,
    proxyHost: String = "",
    onNavigateQuery: (String) -> Unit,
    onSearchPoi: (String) -> Unit,
    onNavigatePlace: (SavedPlace) -> Unit,
    onSelectSearchResult: (SearchResultPlace) -> Unit,
    onClearSearchResults: () -> Unit,
    onStopNavigation: () -> Unit,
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
    val mapPrefs = remember(context) {
        context.applicationContext.getSharedPreferences(MAP_PREFS_NAME, Context.MODE_PRIVATE)
    }

    var searchQuery by remember { mutableStateOf("") }
    var dialogMode by remember { mutableStateOf<MapPlaceDialogMode?>(null) }
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var mapTilesLoaded by remember { mutableStateOf(false) }

    var themeMode by remember {
        val savedName = mapPrefs.getString(KEY_MAP_THEME_MODE, MapThemeMode.AUTO.name)
        val initial = MapThemeMode.entries.firstOrNull { it.name == savedName } ?: MapThemeMode.AUTO
        mutableStateOf(initial)
    }

    var autoIsNight by remember {
        mutableStateOf(!SolarCalculator.isDaytime(navState.currentLat, navState.currentLon))
    }

    // Periodically recompute astronomical sunrise/sunset in AUTO mode (every 60s or on GPS update).
    LaunchedEffect(themeMode, navState.currentLat, navState.currentLon) {
        if (themeMode == MapThemeMode.AUTO) {
            while (true) {
                autoIsNight = !SolarCalculator.isDaytime(navState.currentLat, navState.currentLon)
                delay(60_000L)
            }
        }
    }

    val effectiveNightMode = when (themeMode) {
        MapThemeMode.AUTO -> autoIsNight
        MapThemeMode.DAY -> false
        MapThemeMode.NIGHT -> true
    }

    val homePlace = remember(places) { places.firstOrNull { it.category == PlaceCategory.HOME } }
    val workPlace = remember(places) { places.firstOrNull { it.category == PlaceCategory.WORK } }
    val quickPlaces = remember(places) {
        places
            .filter { it.category != PlaceCategory.HOME && it.category != PlaceCategory.WORK }
            .take(5)
    }

    fun applyMapStyle(map: MapLibreMap, nightMode: Boolean, activeRoute: ActiveRoute?) {
        val styleUrl = if (nightMode) MAP_NIGHT_STYLE_URL else MAP_DAY_STYLE_URL
        map.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
            if (nightMode) {
                enhanceNightRoadContrast(style)
            }
            enableGpsTrackingIfPermitted(context, map, style)
            renderRouteOnStyle(style, activeRoute)
        }
    }

    // Track real GPS updates for turn-by-turn progress, rerouting (>50m), and NOAA solar calculation.
    DisposableEffect(context) {
        val fineGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                onUpdateGpsLocation(location.latitude, location.longitude)
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }

        if ((fineGranted || coarseGranted) && locationManager != null) {
            runCatching {
                val lastKnown = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (lastKnown != null) {
                    onUpdateGpsLocation(lastKnown.latitude, lastKnown.longitude)
                }
                if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        2_000L,
                        3f,
                        listener,
                    )
                } else if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                        LocationManager.NETWORK_PROVIDER,
                        4_000L,
                        10f,
                        listener,
                    )
                }
            }
        }

        onDispose {
            runCatching { locationManager?.removeUpdates(listener) }
        }
    }

    val mapView = remember(context) {
        MapLibre.getInstance(context.applicationContext)
        MapView(context).apply {
            setBackgroundColor(android.graphics.Color.parseColor("#0B0E14"))
            onCreate(null)
            addOnDidFinishLoadingMapListener {
                mapTilesLoaded = true
            }
            getMapAsync { map ->
                mapRef = map
                map.uiSettings.apply {
                    isAttributionEnabled = false
                    isLogoEnabled = false
                    isCompassEnabled = true
                }
                map.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(45.4642, 9.1900))
                    .zoom(14.5)
                    .tilt(35.0)
                    .build()

                map.addOnMapClickListener {
                    onMapInteraction()
                    false
                }
                map.addOnCameraMoveStartedListener {
                    onMapInteraction()
                }

                applyMapStyle(map, effectiveNightMode, navState.activeRoute)

                addOnDidFailLoadingMapListener {
                    mapTilesLoaded = false
                    map.setStyle(Style.Builder().fromJson(FALLBACK_DARK_STYLE_JSON)) { style ->
                        enableGpsTrackingIfPermitted(context, map, style)
                        renderRouteOnStyle(style, navState.activeRoute)
                    }
                }
            }
        }
    }

    // Apply real style reload whenever Day/Night state changes (manual or astronomical Auto).
    var lastAppliedNightMode by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(mapRef, effectiveNightMode) {
        val map = mapRef ?: return@LaunchedEffect
        if (lastAppliedNightMode != null && lastAppliedNightMode != effectiveNightMode) {
            applyMapStyle(map, effectiveNightMode, navState.activeRoute)
        }
        lastAppliedNightMode = effectiveNightMode
    }

    // Reload tiles when proxy becomes available.
    LaunchedEffect(proxyHost, proxyActive) {
        val map = mapRef
        if (map != null && proxyHost.isNotBlank() && !mapTilesLoaded) {
            applyMapStyle(map, effectiveNightMode, navState.activeRoute)
        }
    }

    // Draw/update the route polyline and center camera with navigation zoom whenever activeRoute changes.
    LaunchedEffect(mapRef, navState.activeRoute?.geometry) {
        val map = mapRef ?: return@LaunchedEffect
        val route = navState.activeRoute
        map.getStyle { style ->
            renderRouteOnStyle(style, route)
        }
        if (route != null) {
            val targetLat = navState.currentLat ?: route.geometry.firstOrNull()?.first ?: route.destinationLat
            val targetLon = navState.currentLon ?: route.geometry.firstOrNull()?.second ?: route.destinationLon
            map.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(targetLat, targetLon))
                        .zoom(16.5)
                        .tilt(45.0)
                        .build(),
                ),
                750,
            )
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
                if (activeRoute != null) {
                    TurnByTurnBanner(
                        route = activeRoute,
                        isRerouting = navState.isRouting,
                        expanded = expanded,
                        onExpandToggle = onExpandToggle,
                        onStopNavigation = onStopNavigation,
                    )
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
            }

            // Right-edge 3-state Auto/Giorno/Notte selector + GPS Recenter + discreet "Esterno" button
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(14.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MapThemeSelectorPill(
                    selectedMode = themeMode,
                    effectiveNightMode = effectiveNightMode,
                    onSelectMode = { nextMode ->
                        themeMode = nextMode
                        mapPrefs.edit().putString(KEY_MAP_THEME_MODE, nextMode.name).apply()
                        if (nextMode == MapThemeMode.AUTO) {
                            autoIsNight = !SolarCalculator.isDaytime(navState.currentLat, navState.currentLon)
                        }
                    },
                )

                Surface(
                    onClick = { recenterOnGps(context, mapRef) },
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Next turn glyph badge
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF29B6F6).copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = maneuverArrow,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF29B6F6),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = if (isRerouting) "Ricalcolo..." else distanceText,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                        )
                        Text(
                            text = etaText,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFF81D4FA),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = step?.roadName?.ifBlank { step.instruction } ?: route.destinationLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.92f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (step != null && step.instruction.isNotBlank()) {
                        Text(
                            text = step.instruction,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.68f),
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
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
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
private fun MapThemeSelectorPill(
    selectedMode: MapThemeMode,
    effectiveNightMode: Boolean,
    onSelectMode: (MapThemeMode) -> Unit,
) {
    Surface(
        shape = CoolwalkPalette.PillShape,
        color = CoolwalkPalette.ElevatedSurfaceTranslucent,
        border = BorderStroke(
            1.dp,
            if (effectiveNightMode) CoolwalkPalette.AccentCyan.copy(alpha = 0.55f) else Color(0x99FFB74D),
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val options = listOf(
                MapThemeMode.AUTO to "Auto",
                MapThemeMode.DAY to "Giorno",
                MapThemeMode.NIGHT to "Notte",
            )
            for ((mode, label) in options) {
                val isSelected = selectedMode == mode
                Surface(
                    onClick = { onSelectMode(mode) },
                    shape = CoolwalkPalette.PillShape,
                    color = if (isSelected) CoolwalkPalette.AccentBlue else Color.Transparent,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) Color.White else CoolwalkPalette.TextSecondary,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

private fun renderRouteOnStyle(style: Style, route: ActiveRoute?) {
    runCatching {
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

@SuppressLint("MissingPermission")
private fun enableGpsTrackingIfPermitted(
    context: Context,
    map: MapLibreMap,
    style: Style,
) {
    val fineGranted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
    val coarseGranted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED

    if (!fineGranted && !coarseGranted) return

    runCatching {
        val locationComponent = map.locationComponent
        locationComponent.activateLocationComponent(
            LocationComponentActivationOptions.builder(context, style).build(),
        )
        locationComponent.isLocationComponentEnabled = true
        locationComponent.cameraMode = CameraMode.TRACKING_COMPASS
        locationComponent.renderMode = RenderMode.GPS
    }
}

@SuppressLint("MissingPermission")
private fun recenterOnGps(
    context: Context,
    map: MapLibreMap?,
) {
    if (map == null) return
    val fineGranted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
    if (!fineGranted) return

    runCatching {
        val locComp = map.locationComponent
        if (locComp.isLocationComponentActivated) {
            locComp.cameraMode = CameraMode.TRACKING_COMPASS
            locComp.lastKnownLocation?.let { loc ->
                map.animateCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(LatLng(loc.latitude, loc.longitude))
                            .zoom(16.0)
                            .tilt(40.0)
                            .build(),
                    ),
                    650,
                )
            }
        }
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

/**
 * Boosts road stroke contrast and label legibility in Night mode so streets remain
 * clearly marked even with ambient daylight in the car cabin.
 */
private fun enhanceNightRoadContrast(style: Style) {
    for (layer in style.layers) {
        val id = layer.id.lowercase()
        when (layer) {
            is LineLayer -> {
                when {
                    id.contains("motorway") || id.contains("trunk") || id.contains("highway") -> {
                        runCatching {
                            layer.setProperties(
                                PropertyFactory.lineColor("#60A5FA"),
                                PropertyFactory.lineOpacity(0.95f),
                            )
                        }
                    }

                    id.contains("primary") || id.contains("secondary") || id.contains("major") -> {
                        runCatching {
                            layer.setProperties(
                                PropertyFactory.lineColor("#93C5FD"),
                                PropertyFactory.lineOpacity(0.9f),
                            )
                        }
                    }

                    id.contains("road") || id.contains("street") || id.contains("tertiary") || id.contains("minor") -> {
                        runCatching {
                            layer.setProperties(
                                PropertyFactory.lineColor("#64748B"),
                                PropertyFactory.lineOpacity(0.88f),
                            )
                        }
                    }
                }
            }

            is SymbolLayer -> {
                if (id.contains("label") || id.contains("road") || id.contains("place") || id.contains("name")) {
                    runCatching {
                        layer.setProperties(
                            PropertyFactory.textColor("#F1F5F9"),
                            PropertyFactory.textHaloColor("#0B0E14"),
                            PropertyFactory.textHaloWidth(1.4f),
                        )
                    }
                }
            }
        }
    }
}

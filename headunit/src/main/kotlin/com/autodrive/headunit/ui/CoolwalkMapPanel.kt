package com.autodrive.headunit.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.autodrive.headunit.navigation.NavigationUiState
import com.autodrive.protocol.PlaceCategory
import com.autodrive.protocol.SavedPlace
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import android.content.Context
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

private const val MAP_DAY_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
private const val MAP_NIGHT_HIGH_CONTRAST_STYLE_URL =
    "https://basemaps.cartocdn.com/gl/dark-matter-gl-style/style.json"
private const val MAP_PREFS_NAME = "headunit_map_prefs"
private const val KEY_MAP_NIGHT_MODE = "map_night_mode"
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
    var isNightMode by remember { mutableStateOf(mapPrefs.getBoolean(KEY_MAP_NIGHT_MODE, false)) }

    val homePlace = remember(places) { places.firstOrNull { it.category == PlaceCategory.HOME } }
    val workPlace = remember(places) { places.firstOrNull { it.category == PlaceCategory.WORK } }
    val quickPlaces = remember(places) {
        places
            .filter { it.category != PlaceCategory.HOME && it.category != PlaceCategory.WORK }
            .take(5)
    }

    fun applyMapStyle(map: MapLibreMap, nightMode: Boolean) {
        val styleUrl = if (nightMode) MAP_NIGHT_HIGH_CONTRAST_STYLE_URL else MAP_DAY_STYLE_URL
        map.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
            if (nightMode) {
                enhanceNightRoadContrast(style)
            }
            enableGpsTrackingIfPermitted(context, map, style)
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

                applyMapStyle(map, isNightMode)

                addOnDidFailLoadingMapListener {
                    mapTilesLoaded = false
                    map.setStyle(Style.Builder().fromJson(FALLBACK_DARK_STYLE_JSON)) { style ->
                        enableGpsTrackingIfPermitted(context, map, style)
                    }
                }
            }
        }
    }

    LaunchedEffect(proxyHost, proxyActive) {
        val map = mapRef
        if (map != null && proxyHost.isNotBlank() && !mapTilesLoaded) {
            applyMapStyle(map, isNightMode)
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
            // Embedded MapLibre Dark Automotive Vector Map
            AndroidView(
                factory = { mapView },
                modifier = Modifier
                    .fillMaxSize()
                    .background(CoolwalkPalette.CarbonBackground),
            )

            // Discreet offline / waiting badge when vector tiles have not loaded yet and proxy is not active
            if (!mapTilesLoaded && !proxyActive) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.Center),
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

            // Top compact glass search bar + shortcuts
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopStart)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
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
                            if (searchQuery.isNotBlank()) {
                                Surface(
                                    onClick = {
                                        onNavigateQuery(searchQuery)
                                        searchQuery = ""
                                    },
                                    shape = CoolwalkPalette.PillShape,
                                    color = CoolwalkPalette.AccentBlue,
                                ) {
                                    Text(
                                        text = "Vai",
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

            // Right-edge Day/Night switch + GPS Recenter button + discreet "Apri Google Maps" chip
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(14.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    onClick = {
                        val nextNight = !isNightMode
                        isNightMode = nextNight
                        mapPrefs.edit().putBoolean(KEY_MAP_NIGHT_MODE, nextNight).apply()
                        mapRef?.let { applyMapStyle(it, nextNight) }
                    },
                    shape = CoolwalkPalette.PillShape,
                    color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                    border = BorderStroke(
                        1.dp,
                        if (isNightMode) CoolwalkPalette.AccentCyan.copy(alpha = 0.55f) else Color(0x99FFB74D),
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (isNightMode) CoolwalkIcons.Moon else CoolwalkIcons.Sun,
                            contentDescription = if (isNightMode) "Modalità Notte" else "Modalità Giorno",
                            tint = if (isNightMode) CoolwalkPalette.AccentCyan else Color(0xFFFFD54F),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (isNightMode) "Notte" else "Giorno",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = CoolwalkPalette.TextPrimary,
                        )
                    }
                }

                Surface(
                    onClick = {
                        recenterOnGps(context, mapRef)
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

                Surface(
                    onClick = onOpenGoogleMaps,
                    shape = CoolwalkPalette.PillShape,
                    color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                    border = CoolwalkPalette.GlassBorder,
                ) {
                    Text(
                        text = "Apri Google Maps",
                        style = MaterialTheme.typography.labelSmall,
                        color = CoolwalkPalette.TextSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                }
            }

            // Optional active destination badge at bottom-left when navigating
            if (!navState.activeDestinationLabel.isNullOrBlank() && !expanded) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(14.dp),
                    shape = CoolwalkPalette.PillShape,
                    color = CoolwalkPalette.ElevatedSurfaceTranslucent,
                    border = CoolwalkPalette.GlassBorder,
                ) {
                    Text(
                        text = "Meta: ${navState.activeDestinationLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = CoolwalkPalette.AccentCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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
    context: android.content.Context,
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
    context: android.content.Context,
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

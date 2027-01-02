package com.autodrive.headunit.navigation

import android.content.Context
import android.content.Intent
import android.location.Location
import android.net.Uri
import android.provider.Settings
import com.autodrive.headunit.diagnostics.DiagnosticLogger
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.protocol.AlongRoutePoi
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.LaneGuidanceState
import com.autodrive.protocol.LaneInfo
import com.autodrive.protocol.NavAction
import com.autodrive.protocol.NetworkConfig
import com.autodrive.protocol.RoadSignPoint
import com.autodrive.protocol.SavedPlace
import com.autodrive.protocol.TrafficSegment as ProtocolTrafficSegment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

data class SearchResultPlace(
    val name: String,
    val subtitle: String,
    val lat: Double,
    val lon: Double,
)

data class RouteStep(
    val instruction: String,
    val roadName: String,
    val maneuverType: String,
    val maneuverModifier: String?,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val maneuverLat: Double,
    val maneuverLon: Double,
    val lanes: List<LaneInfo> = emptyList(),
)

enum class TrafficSeverity {
    MODERATE,
    SEVERE,
}

data class TrafficSegment(
    val coordinates: List<Pair<Double, Double>>,
    val severity: TrafficSeverity,
)

enum class IncidentKind {
    ROAD_CLOSED,
    ROADWORKS,
    ACCIDENT,
    TRAFFIC_JAM,
    OTHER,
}

data class TrafficIncident(
    val kind: IncidentKind,
    val description: String,
    val lat: Double,
    val lon: Double,
)

data class SpeedLimitSegment(
    val startPointIndex: Int,
    val endPointIndex: Int,
    val speedLimitKmh: Int,
)

data class ActiveRoute(
    val destinationLabel: String,
    val destinationLat: Double,
    val destinationLon: Double,
    val geometry: List<Pair<Double, Double>>, // (lat, lon)
    val steps: List<RouteStep>,
    val totalDistanceMeters: Double,
    val totalDurationSeconds: Double,
    val remainingDistanceMeters: Double,
    val remainingDurationSeconds: Double,
    val currentStepIndex: Int = 0,
    val distanceToNextManeuverMeters: Double = 0.0,
    val trafficSegments: List<TrafficSegment> = emptyList(),
    val incidents: List<TrafficIncident> = emptyList(),
    val speedLimitSegments: List<SpeedLimitSegment> = emptyList(),
    val nearbyIncident: Pair<TrafficIncident, Double>? = null,
    val laneGuidance: LaneGuidanceState = LaneGuidanceState(),
    val trafficBarSegments: List<ProtocolTrafficSegment> = listOf(ProtocolTrafficSegment(0f, 1f, 0)),
    val routeProgressFraction: Float = 0f,
) {
    val currentStep: RouteStep?
        get() = steps.getOrNull(currentStepIndex) ?: steps.lastOrNull()
}

data class NavigationUiState(
    val activeDestinationLabel: String? = null,
    val lastActionStatus: String = "Navigazione MapLibre pronta",
    val overlayPermissionGranted: Boolean = false,
    val isSearching: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<SearchResultPlace> = emptyList(),
    val searchError: String? = null,
    val isRouting: Boolean = false,
    val activeRoute: ActiveRoute? = null,
    val currentLat: Double? = null,
    val currentLon: Double? = null,
    val currentSpeedMps: Float = 0f,
    val currentSpeedKmh: Int = 0,
    val currentSpeedLimitKmh: Int? = null,
    val phoneGpsFix: AutoMessage.LocationUpdate? = null,
    val phoneGpsReceivedAtMs: Long = 0L,
    val voiceGuidanceMuted: Boolean = false,
    val activeSpeedCameraAlert: AutoMessage.SpeedCameraAlert? = null,
    val avoidTolls: Boolean = false,
    val routePreviewOptions: List<ActiveRoute> = emptyList(),
    val selectedPreviewIndex: Int = 0,
    val isSearchingAlongRoutePoi: Boolean = false,
    val alongRoutePois: List<AlongRoutePoi> = emptyList(),
    val alongRoutePoiCategory: String? = null,
    val roadSigns: List<RoadSignPoint> = emptyList(),
)

class GoogleMapsLauncher(
    context: Context,
    private val server: AutoDriveServer,
    private val favoritesRepository: FavoritesRepository,
    private val proxyHostProvider: () -> String = { "" },
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var returnActivityClass: Class<*>? = null
    private var searchJob: Job? = null
    private var routeJob: Job? = null
    private var speedCameraClearJob: Job? = null
    @Volatile
    private var lastRerouteMs: Long = 0L
    @Volatile
    private var offRouteSinceMs: Long = 0L
    @Volatile
    private var wrongWaySinceMs: Long = 0L
    @Volatile
    private var lastRoutePolyIndex: Int = 0
    @Volatile
    private var latestBearingDegrees: Float? = null
    @Volatile
    private var latestSpeedMps: Float = 0f

    @Volatile
    private var lastSpeedUiUpdateMs: Long = 0L

    @Volatile
    private var lastLoggedRouteSpeedLimit: Int? = null

    private val _speedKmh = MutableStateFlow(0)
    val speedKmh: StateFlow<Int> = _speedKmh.asStateFlow()

    private val spokenStepThresholds = ConcurrentHashMap.newKeySet<String>()
    private val lastSpeedCameraTtsByType = ConcurrentHashMap<String, Long>()

    private val pendingSearches = ConcurrentHashMap<String, CompletableDeferred<AutoMessage.SearchResponse>>()
    private val pendingRoutes = ConcurrentHashMap<String, CompletableDeferred<AutoMessage.RouteResponse>>()
    private val pendingAlongRoutePois = ConcurrentHashMap<String, CompletableDeferred<AutoMessage.AlongRoutePoiResponse>>()

    private val _state = MutableStateFlow(
        NavigationUiState(overlayPermissionGranted = canDrawOverlays()),
    )
    val state: StateFlow<NavigationUiState> = _state.asStateFlow()

    init {
        scope.launch {
            server.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.NavCommand -> handleIncomingNavCommand(message)
                    is AutoMessage.SearchResponse -> {
                        pendingSearches.remove(message.requestId)?.complete(message)
                    }

                    is AutoMessage.RouteResponse -> {
                        pendingRoutes.remove(message.requestId)?.complete(message)
                    }

                    is AutoMessage.AlongRoutePoiResponse -> {
                        pendingAlongRoutePois.remove(message.requestId)?.complete(message)
                    }

                    is AutoMessage.LocationUpdate -> {
                        if (message.speedMps > 1.0f && message.bearing.isFinite()) {
                            latestBearingDegrees = message.bearing
                        }
                        latestSpeedMps = message.speedMps
                        val nowMs = System.currentTimeMillis()
                        val computedSpeedKmh = (message.speedMps * 3.6f).roundToInt().coerceAtLeast(0)
                        if (nowMs - lastSpeedUiUpdateMs >= SPEED_UI_THROTTLE_MS || computedSpeedKmh == 0) {
                            lastSpeedUiUpdateMs = nowMs
                            _speedKmh.value = computedSpeedKmh
                        }

                        val activeRoute = _state.value.activeRoute
                        // Priority 1: TomTom route speedLimit section (100% immune to overpasses).
                        // Priority 2: Free-drive anti-overpass speedLimitKmh from :phone.
                        val routeLimit = resolveRouteSpeedLimit(activeRoute, message.lat, message.lon)
                        if (routeLimit != null && routeLimit != lastLoggedRouteSpeedLimit) {
                            lastLoggedRouteSpeedLimit = routeLimit
                            DiagnosticLogger.logInfo("SPEED_LIMIT", "Limite rilevato (TOMTOM_ROUTE): $routeLimit km/h")
                        }
                        val resolvedLimit = routeLimit ?: message.speedLimitKmh
                        _state.update {
                            it.copy(
                                currentSpeedMps = message.speedMps,
                                currentSpeedKmh = _speedKmh.value,
                                currentSpeedLimitKmh = resolvedLimit ?: it.currentSpeedLimitKmh,
                                phoneGpsFix = message,
                                phoneGpsReceivedAtMs = nowMs,
                            )
                        }
                        updateGpsLocation(message.lat, message.lon)
                    }

                    is AutoMessage.SpeedCameraAlert -> {
                        handleIncomingSpeedCameraAlert(message)
                    }

                    is AutoMessage.RoadSignsUpdate -> {
                        _state.update { it.copy(roadSigns = message.signs) }
                    }

                    is AutoMessage.DirectRoutePush -> {
                        val parsed = parseRouteJson(
                            body = message.rawRouteJson,
                            destLat = message.destLat,
                            destLon = message.destLon,
                            destLabel = message.destinationLabel,
                        )
                        val route = if (parsed != null && message.trafficSegments.isNotEmpty()) {
                            parsed.copy(trafficBarSegments = message.trafficSegments)
                        } else {
                            parsed
                        }
                        if (route != null) {
                            offRouteSinceMs = 0L
                            wrongWaySinceMs = 0L
                            lastRoutePolyIndex = 0
                            spokenStepThresholds.clear()
                            _state.update {
                                it.copy(
                                    isSearching = false,
                                    searchResults = emptyList(),
                                    searchError = null,
                                    isRouting = false,
                                    activeRoute = route.copy(currentStepIndex = 0),
                                    activeDestinationLabel = message.destinationLabel,
                                    lastActionStatus = "In navigazione verso ${message.destinationLabel}",
                                )
                            }
                        }
                    }

                    is AutoMessage.VoiceStopNavigationCommand -> {
                        stopNavigationAndReturn()
                    }

                    else -> Unit
                }
            }
        }
    }

    fun attachReturnActivity(activityClass: Class<*>) {
        returnActivityClass = activityClass
        refreshOverlayPermission()
    }

    fun refreshOverlayPermission() {
        _state.update { it.copy(overlayPermissionGranted = canDrawOverlays()) }
    }

    fun toggleVoiceGuidanceMuted() {
        _state.update { it.copy(voiceGuidanceMuted = !it.voiceGuidanceMuted) }
    }

    fun toggleAvoidTolls() {
        val nextAvoid = !_state.value.avoidTolls
        _state.update { it.copy(avoidTolls = nextAvoid) }
        val active = _state.value.activeRoute ?: return
        val inPreview = _state.value.routePreviewOptions.isNotEmpty()
        calculateRouteTo(
            destLabel = active.destinationLabel,
            destLat = active.destinationLat,
            destLon = active.destinationLon,
            showPreview = inPreview,
        )
    }

    fun selectPreviewRoute(index: Int) {
        val options = _state.value.routePreviewOptions
        val chosen = options.getOrNull(index) ?: return
        _state.update {
            it.copy(
                selectedPreviewIndex = index,
                activeRoute = chosen.copy(currentStepIndex = 0),
            )
        }
    }

    fun confirmStartPreviewRoute() {
        val chosen = _state.value.routePreviewOptions.getOrNull(_state.value.selectedPreviewIndex)
            ?: _state.value.activeRoute
            ?: return
        spokenStepThresholds.clear()
        _state.update {
            it.copy(
                routePreviewOptions = emptyList(),
                selectedPreviewIndex = 0,
                activeRoute = chosen.copy(currentStepIndex = 0),
                lastActionStatus = "In navigazione verso ${chosen.destinationLabel}",
            )
        }
    }

    fun clearAlongRoutePois() {
        _state.update {
            it.copy(
                isSearchingAlongRoutePoi = false,
                alongRoutePois = emptyList(),
                alongRoutePoiCategory = null,
            )
        }
    }

    fun searchPoiAlongRoute(category: String) {
        val route = _state.value.activeRoute ?: return
        if (route.geometry.size < 2) return
        if (server.connectionState.value.status != ServerStatus.CONNECTED) return

        _state.update {
            it.copy(
                isSearchingAlongRoutePoi = true,
                alongRoutePois = emptyList(),
                alongRoutePoiCategory = category,
                lastActionStatus = "Ricerca $category lungo il percorso...",
            )
        }

        scope.launch {
            val curLat = _state.value.currentLat ?: route.geometry.first().first
            val curLon = _state.value.currentLon ?: route.geometry.first().second
            val corridor = sampleAheadCorridor(route.geometry, curLat, curLon, maxAheadMeters = 15_000.0)
            val flatCoords = ArrayList<Double>(corridor.size * 2)
            for ((lat, lon) in corridor) {
                flatCoords.add(lat)
                flatCoords.add(lon)
            }

            val reqId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<AutoMessage.AlongRoutePoiResponse>()
            pendingAlongRoutePois[reqId] = deferred
            try {
                val sent = server.send(
                    AutoMessage.AlongRoutePoiRequest(
                        requestId = reqId,
                        category = category,
                        routeSamplePoints = flatCoords,
                    ),
                )
                if (!sent) {
                    _state.update { it.copy(isSearchingAlongRoutePoi = false) }
                    return@launch
                }
                val resp = withTimeoutOrNull(12_000L) { deferred.await() }
                if (resp != null && resp.pois.isNotEmpty()) {
                    _state.update {
                        it.copy(
                            isSearchingAlongRoutePoi = false,
                            alongRoutePois = resp.pois,
                            lastActionStatus = "${resp.pois.size} $category trovati lungo la rotta",
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            isSearchingAlongRoutePoi = false,
                            alongRoutePois = emptyList(),
                            lastActionStatus = resp?.error ?: "Nessun $category lungo i prossimi 15 km",
                        )
                    }
                }
            } finally {
                pendingAlongRoutePois.remove(reqId)
            }
        }
    }

    fun addPoiAsWaypoint(poi: AlongRoutePoi) {
        val current = _state.value.activeRoute ?: return
        clearAlongRoutePois()
        val combinedLabel = "${poi.name} → ${current.destinationLabel}"
        _state.update {
            it.copy(
                isRouting = true,
                routePreviewOptions = emptyList(),
                lastActionStatus = "Aggiungo tappa ${poi.name}...",
            )
        }
        calculateRouteTo(
            destLabel = combinedLabel,
            destLat = current.destinationLat,
            destLon = current.destinationLon,
            showPreview = false,
            waypointLat = poi.lat,
            waypointLon = poi.lon,
        )
    }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(appContext)

    fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${appContext.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
    }

    /**
     * Secondary optional external Google Maps launcher (kept only for the discreet "Esterno" button).
     */
    fun openMapsHome(preferSplitScreen: Boolean = true) {
        val active = _state.value.activeRoute
        val launchIntent = if (active != null) {
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("google.navigation:q=${active.destinationLat},${active.destinationLon}&mode=d"),
            ).setPackage(GOOGLE_MAPS_PACKAGE)
        } else {
            appContext.packageManager.getLaunchIntentForPackage(GOOGLE_MAPS_PACKAGE)
                ?: Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")).setPackage(GOOGLE_MAPS_PACKAGE)
        }
        launchExternalMapsIntent(launchIntent, preferSplitScreen, status = "Google Maps esterno aperto")
    }

    fun updateGpsLocation(lat: Double, lon: Double) {
        _state.update { it.copy(currentLat = lat, currentLon = lon) }
        val route = _state.value.activeRoute ?: return
        evaluateRouteProgress(route, lat, lon)
    }

    fun clearSearchResults() {
        searchJob?.cancel()
        _state.update {
            it.copy(
                isSearching = false,
                searchResults = emptyList(),
                searchError = null,
            )
        }
    }

    fun navigateToPlace(place: SavedPlace, preferSplitScreen: Boolean = true) {
        if (place.lat != null && place.lon != null) {
            selectSearchResult(
                SearchResultPlace(
                    name = place.label,
                    subtitle = place.address.orEmpty(),
                    lat = place.lat!!,
                    lon = place.lon!!,
                ),
            )
        } else {
            val query = place.address?.takeIf { it.isNotBlank() } ?: place.label
            searchAddressOrPoi(query)
        }
    }

    fun startNavigation(
        query: String? = null,
        lat: Double? = null,
        lon: Double? = null,
        label: String? = null,
        preferSplitScreen: Boolean = true,
    ) {
        val cleanQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        if (lat != null && lon != null) {
            val displayLabel = label?.trim()?.takeIf { it.isNotEmpty() }
                ?: cleanQuery
                ?: "$lat, $lon"
            selectSearchResult(
                SearchResultPlace(
                    name = displayLabel,
                    subtitle = cleanQuery.orEmpty(),
                    lat = lat,
                    lon = lon,
                ),
            )
        } else if (cleanQuery != null) {
            searchAddressOrPoi(cleanQuery)
        }
    }

    fun searchPoi(
        query: String,
        preferSplitScreen: Boolean = true,
    ) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return
        searchAddressOrPoi(cleanQuery)
    }

    fun searchAddressOrPoi(query: String) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return

        searchJob?.cancel()
        _state.update {
            it.copy(
                isSearching = true,
                searchQuery = cleanQuery,
                searchResults = emptyList(),
                searchError = null,
                lastActionStatus = "Ricerca '$cleanQuery'...",
            )
        }

        searchJob = scope.launch {
            when (val outcome = queryPhoton(cleanQuery)) {
                is SearchOutcome.Error -> {
                    _state.update {
                        it.copy(
                            isSearching = false,
                            searchResults = emptyList(),
                            searchError = outcome.message,
                            lastActionStatus = outcome.message,
                        )
                    }
                }

                is SearchOutcome.Success -> {
                    val results = outcome.places
                    if (results.isEmpty()) {
                        _state.update {
                            it.copy(
                                isSearching = false,
                                searchResults = emptyList(),
                                searchError = "Nessun risultato trovato per \"$cleanQuery\"",
                                lastActionStatus = "Nessun risultato per $cleanQuery",
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                isSearching = false,
                                searchResults = results,
                                searchError = null,
                                lastActionStatus = "${results.size} risultati trovati per $cleanQuery",
                            )
                        }
                    }
                }
            }
        }
    }

    fun selectSearchResult(place: SearchResultPlace) {
        searchJob?.cancel()
        favoritesRepository.recordRecent(
            label = place.name,
            address = place.subtitle.ifBlank { place.name },
            lat = place.lat,
            lon = place.lon,
        )
        _state.update {
            it.copy(
                isSearching = false,
                searchResults = emptyList(),
                searchError = null,
                activeDestinationLabel = place.name,
                isRouting = true,
                lastActionStatus = "Calcolo percorso verso ${place.name}...",
            )
        }
        calculateRouteTo(place.name, place.lat, place.lon, showPreview = true)
    }

    fun stopNavigationAndReturn() {
        searchJob?.cancel()
        routeJob?.cancel()
        offRouteSinceMs = 0L
        wrongWaySinceMs = 0L
        lastRoutePolyIndex = 0
        spokenStepThresholds.clear()
        QuickReturnOverlayService.hide(appContext)
        _state.update {
            it.copy(
                activeDestinationLabel = null,
                activeRoute = null,
                routePreviewOptions = emptyList(),
                selectedPreviewIndex = 0,
                isSearchingAlongRoutePoi = false,
                alongRoutePois = emptyList(),
                alongRoutePoiCategory = null,
                isRouting = false,
                isSearching = false,
                searchResults = emptyList(),
                searchError = null,
                lastActionStatus = "Navigazione terminata",
            )
        }
    }

    private fun calculateRouteTo(
        destLabel: String,
        destLat: Double,
        destLon: Double,
        headingDegrees: Float? = latestBearingDegrees,
        showPreview: Boolean = false,
        waypointLat: Double? = null,
        waypointLon: Double? = null,
    ) {
        routeJob?.cancel()
        routeJob = scope.launch {
            val startLat = _state.value.currentLat ?: DEFAULT_START_LAT
            val startLon = _state.value.currentLon ?: DEFAULT_START_LON
            val avoidTolls = _state.value.avoidTolls
            val routes = queryRouteOptions(
                startLat = startLat,
                startLon = startLon,
                destLat = destLat,
                destLon = destLon,
                destLabel = destLabel,
                headingDegrees = headingDegrees,
                avoidTolls = avoidTolls,
                maxAlternatives = if (showPreview && waypointLat == null) 1 else 0,
                waypointLat = waypointLat,
                waypointLon = waypointLon,
            )
            val primary = routes.firstOrNull()
            if (primary != null) {
                offRouteSinceMs = 0L
                wrongWaySinceMs = 0L
                lastRoutePolyIndex = 0
                spokenStepThresholds.clear()
                _state.update {
                    it.copy(
                        isRouting = false,
                        activeRoute = primary.copy(currentStepIndex = 0),
                        routePreviewOptions = if (showPreview) routes else emptyList(),
                        selectedPreviewIndex = 0,
                        activeDestinationLabel = destLabel,
                        searchError = null,
                        lastActionStatus = if (showPreview) {
                            "Anteprima percorso verso $destLabel"
                        } else {
                            "In navigazione verso $destLabel"
                        },
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        isRouting = false,
                        searchError = "Impossibile calcolare il percorso verso $destLabel (verifica connessione/proxy)",
                        lastActionStatus = "Errore calcolo percorso",
                    )
                }
            }
        }
    }

    private fun evaluateRouteProgress(route: ActiveRoute, lat: Double, lon: Double) {
        val distToDest = haversineMeters(lat, lon, route.destinationLat, route.destinationLon)
        if (distToDest <= ARRIVAL_THRESHOLD_METERS) {
            stopNavigationAndReturn()
            _state.update { it.copy(lastActionStatus = "Arrivato a ${route.destinationLabel}") }
            return
        }

        // Check off-route distance (> 45m sustained for 3s) OR persistent opposite direction (>= 135 deg for 3s).
        val (offRouteMeters, closestPolyIdx, segBearingDeg) = findClosestRoutePointAndBearing(
            lat = lat,
            lon = lon,
            geometry = route.geometry,
            searchStartIdx = (lastRoutePolyIndex - 4).coerceAtLeast(0),
        )
        if (offRouteMeters <= OFF_ROUTE_THRESHOLD_METERS && closestPolyIdx >= lastRoutePolyIndex) {
            lastRoutePolyIndex = closestPolyIdx
        }

        val now = System.currentTimeMillis()
        val isFarOffRoute = offRouteMeters > OFF_ROUTE_THRESHOLD_METERS
        if (isFarOffRoute) {
            if (offRouteSinceMs == 0L) offRouteSinceMs = now
        } else {
            offRouteSinceMs = 0L
        }

        val vehBearing = latestBearingDegrees
        val isWrongWay = !isFarOffRoute &&
            latestSpeedMps >= WRONG_WAY_MIN_SPEED_MPS &&
            vehBearing != null &&
            segBearingDeg != null &&
            angularDiffDegrees(vehBearing.toDouble(), segBearingDeg) >= WRONG_WAY_ANGLE_DEG
        if (isWrongWay) {
            if (wrongWaySinceMs == 0L) wrongWaySinceMs = now
        } else {
            wrongWaySinceMs = 0L
        }

        val sustainedOffRoute = offRouteSinceMs > 0L && (now - offRouteSinceMs) >= OFF_ROUTE_SUSTAINED_MS
        val sustainedWrongWay = wrongWaySinceMs > 0L && (now - wrongWaySinceMs) >= OFF_ROUTE_SUSTAINED_MS
        if ((sustainedOffRoute || sustainedWrongWay) &&
            !_state.value.isRouting &&
            now - lastRerouteMs > REROUTE_COOLDOWN_MS
        ) {
            offRouteSinceMs = 0L
            wrongWaySinceMs = 0L
            lastRoutePolyIndex = 0
            lastRerouteMs = now
            spokenStepThresholds.clear()
            sendNavigationTts("Ricalcolo del percorso", priority = true)
            _state.update { it.copy(isRouting = true, lastActionStatus = "Ricalcolo del percorso...") }
            calculateRouteTo(
                destLabel = route.destinationLabel,
                destLat = route.destinationLat,
                destLon = route.destinationLon,
                headingDegrees = latestBearingDegrees,
            )
            return
        }

        // Advance current maneuver step monotonically (by proximity < 30m OR if car passed the step along the polyline).
        var stepIdx = route.currentStepIndex.coerceIn(0, (route.steps.size - 1).coerceAtLeast(0))
        while (stepIdx < route.steps.size - 1) {
            val step = route.steps[stepIdx]
            val distToManeuver = haversineMeters(lat, lon, step.maneuverLat, step.maneuverLon)
            val stepPolyIdx = findClosestPolylineIndex(step.maneuverLat, step.maneuverLon, route.geometry)
            val passedAlongPolyline = offRouteMeters <= OFF_ROUTE_THRESHOLD_METERS &&
                stepPolyIdx >= 0 &&
                closestPolyIdx > stepPolyIdx + 2 &&
                distToManeuver > STEP_ADVANCE_THRESHOLD_METERS
            if (distToManeuver < STEP_ADVANCE_THRESHOLD_METERS || passedAlongPolyline) {
                stepIdx++
            } else {
                break
            }
        }

        val nextStep = route.steps.getOrNull(stepIdx)
        val distToNext = if (nextStep != null) {
            haversineMeters(lat, lon, nextStep.maneuverLat, nextStep.maneuverLon)
        } else {
            distToDest
        }

        if (nextStep != null) {
            maybeSpeakManeuverCue(stepIdx, nextStep, distToNext)
        }

        val remainingFromFollowingSteps = if (stepIdx + 1 < route.steps.size) {
            route.steps.subList(stepIdx + 1, route.steps.size).sumOf { it.distanceMeters }
        } else {
            0.0
        }
        val remainingDist = (distToNext + remainingFromFollowingSteps).coerceAtLeast(distToDest)
        val remainingDur = if (route.totalDistanceMeters > 1.0) {
            route.totalDurationSeconds * (remainingDist / route.totalDistanceMeters).coerceIn(0.0, 1.5)
        } else {
            route.totalDurationSeconds
        }

        val closestIncident = route.incidents
            .map { inc -> inc to haversineMeters(lat, lon, inc.lat, inc.lon) }
            .filter { (_, d) -> d <= INCIDENT_ALERT_DISTANCE_METERS }
            .minByOrNull { (_, d) -> d }

        val progressFraction = if (route.totalDistanceMeters > 1.0) {
            ((route.totalDistanceMeters - remainingDist) / route.totalDistanceMeters)
                .toFloat()
                .coerceIn(0f, 1f)
        } else {
            0f
        }
        val activeLanes = if (
            distToNext <= LANE_GUIDANCE_MAX_DISTANCE_METERS &&
            nextStep != null &&
            nextStep.lanes.isNotEmpty()
        ) {
            LaneGuidanceState(lanes = nextStep.lanes)
        } else {
            LaneGuidanceState()
        }

        _state.update { current ->
            val currentRoute = current.activeRoute ?: return@update current
            current.copy(
                activeRoute = currentRoute.copy(
                    currentStepIndex = stepIdx,
                    distanceToNextManeuverMeters = distToNext,
                    remainingDistanceMeters = remainingDist,
                    remainingDurationSeconds = remainingDur,
                    nearbyIncident = closestIncident,
                    laneGuidance = activeLanes,
                    routeProgressFraction = progressFraction,
                ),
            )
        }
    }

    private fun buildHttpClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
        val proxyHost = proxyHostProvider().trim()
        if (proxyHost.isNotBlank()) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyHost, NetworkConfig.PROXY_PORT)))
        }
        return builder.build()
    }

    private sealed interface SearchOutcome {
        data class Success(val places: List<SearchResultPlace>) : SearchOutcome
        data class Error(val message: String) : SearchOutcome
    }

    private suspend fun queryPhoton(query: String): SearchOutcome = withContext(Dispatchers.IO) {
        val lat = _state.value.currentLat
        val lon = _state.value.currentLon

        // 1. Primary path: ask :phone over WebSocket (executes directly on 4G/5G with Photon -> Nominatim fallback).
        if (server.connectionState.value.status == ServerStatus.CONNECTED) {
            val reqId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<AutoMessage.SearchResponse>()
            pendingSearches[reqId] = deferred
            try {
                val sent = server.send(
                    AutoMessage.SearchQuery(
                        requestId = reqId,
                        query = query,
                        biasLat = lat,
                        biasLon = lon,
                    ),
                )
                if (sent) {
                    val response = withTimeoutOrNull(14_000L) { deferred.await() }
                    if (response != null) {
                        if (!response.error.isNullOrBlank()) {
                            return@withContext SearchOutcome.Error(response.error!!)
                        }
                        if (response.rawJson.isNotBlank()) {
                            return@withContext SearchOutcome.Success(parsePhotonJson(response.rawJson, query))
                        }
                        return@withContext SearchOutcome.Success(emptyList())
                    }
                    return@withContext SearchOutcome.Error("Timeout ricerca dal telefono (14s)")
                }
            } finally {
                pendingSearches.remove(reqId)
            }
        }

        // 2. Fallback: direct HTTP/proxy call from tablet.
        runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val bias = if (lat != null && lon != null) "&lat=$lat&lon=$lon" else ""
            val url = "https://photon.komoot.io/api/?q=$encoded&limit=6&lang=it$bias"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "AutoDriveApp/1.0")
                .header("Accept-Language", "it")
                .build()
            buildHttpClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@runCatching SearchOutcome.Error("Errore ricerca HTTP ${resp.code}")
                }
                SearchOutcome.Success(parsePhotonJson(resp.body?.string().orEmpty(), query))
            }
        }.getOrElse { err ->
            SearchOutcome.Error("Errore rete ricerca: ${err.message ?: "connessione assente"}")
        }
    }

    private fun parsePhotonJson(body: String, fallbackQuery: String): List<SearchResultPlace> {
        return runCatching {
            val root = JSONObject(body)
            val features = root.optJSONArray("features") ?: return@runCatching emptyList()
            val results = mutableListOf<SearchResultPlace>()
            for (i in 0 until features.length()) {
                val feat = features.optJSONObject(i) ?: continue
                val geom = feat.optJSONObject("geometry") ?: continue
                val coords = geom.optJSONArray("coordinates") ?: continue
                if (coords.length() < 2) continue
                val resLon = coords.optDouble(0, Double.NaN)
                val resLat = coords.optDouble(1, Double.NaN)
                if (resLat.isNaN() || resLon.isNaN()) continue

                val props = feat.optJSONObject("properties") ?: JSONObject()
                val name = props.optString("name").trim()
                val street = props.optString("street").trim()
                val house = props.optString("housenumber").trim()
                val city = props.optString("city").trim()
                    .ifBlank { props.optString("town").trim() }
                    .ifBlank { props.optString("village").trim() }
                val state = props.optString("state").trim()

                val streetFull = listOf(street, house).filter { it.isNotBlank() }.joinToString(" ")
                val title = name.ifBlank { streetFull }.ifBlank { city }.ifBlank { fallbackQuery }
                val subtitleParts = listOf(streetFull, city, state)
                    .filter { it.isNotBlank() && !it.equals(title, ignoreCase = true) }
                    .distinct()
                val subtitle = subtitleParts.joinToString(", ")

                results.add(
                    SearchResultPlace(
                        name = title,
                        subtitle = subtitle,
                        lat = resLat,
                        lon = resLon,
                    ),
                )
            }
            results
        }.getOrDefault(emptyList())
    }

    private suspend fun queryRouteOptions(
        startLat: Double,
        startLon: Double,
        destLat: Double,
        destLon: Double,
        destLabel: String,
        headingDegrees: Float? = null,
        avoidTolls: Boolean = false,
        maxAlternatives: Int = 1,
        waypointLat: Double? = null,
        waypointLon: Double? = null,
    ): List<ActiveRoute> = withContext(Dispatchers.IO) {
        val normalizedHeading = headingDegrees?.takeIf { it.isFinite() }?.let { h ->
            (((h.toInt()) % 360) + 360) % 360
        }
        // 1. Primary path: ask :phone over WebSocket (executes directly on 4G/5G in <1s).
        if (server.connectionState.value.status == ServerStatus.CONNECTED) {
            val reqId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<AutoMessage.RouteResponse>()
            pendingRoutes[reqId] = deferred
            try {
                val sent = server.send(
                    AutoMessage.RouteRequest(
                        requestId = reqId,
                        fromLat = startLat,
                        fromLon = startLon,
                        toLat = destLat,
                        toLon = destLon,
                        headingDegrees = normalizedHeading?.toFloat(),
                        avoidTolls = avoidTolls,
                        maxAlternatives = maxAlternatives,
                        waypointLat = waypointLat,
                        waypointLon = waypointLon,
                    ),
                )
                if (sent) {
                    val response = withTimeoutOrNull(15_000L) { deferred.await() }
                    if (response != null && response.rawJson.isNotBlank()) {
                        val parsed = parseRouteAlternatives(response.rawJson, destLat, destLon, destLabel)
                        val withTraffic = if (response.trafficSegments.isNotEmpty() && parsed.isNotEmpty()) {
                            parsed.mapIndexed { idx, r ->
                                if (idx == 0) r.copy(trafficBarSegments = response.trafficSegments) else r
                            }
                        } else {
                            parsed
                        }
                        return@withContext withTraffic
                    }
                }
            } finally {
                pendingRoutes.remove(reqId)
            }
        }

        // 2. Fallback: direct HTTP/proxy call from tablet.
        runCatching {
            val bearingsParam = if (normalizedHeading != null && waypointLat == null) "&bearings=$normalizedHeading,45;" else ""
            val excludeParam = if (avoidTolls) "&exclude=toll" else ""
            val altParam = if (maxAlternatives > 0 && waypointLat == null) "&alternatives=true" else ""
            val coordsPath = if (waypointLat != null && waypointLon != null) {
                "$startLon,$startLat;$waypointLon,$waypointLat;$destLon,$destLat"
            } else {
                "$startLon,$startLat;$destLon,$destLat"
            }
            val url = "https://router.project-osrm.org/route/v1/driving/$coordsPath" +
                "?overview=full&geometries=geojson&steps=true$bearingsParam$excludeParam$altParam"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "AutoDriveHeadunit/1.0")
                .build()
            buildHttpClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                parseRouteAlternatives(resp.body?.string().orEmpty(), destLat, destLon, destLabel)
            }
        }.getOrDefault(emptyList())
    }

    private fun parseRouteAlternatives(
        body: String,
        destLat: Double,
        destLon: Double,
        destLabel: String,
    ): List<ActiveRoute> {
        val isTomTom = runCatching {
            JSONObject(body).optString("provider") == "tomtom"
        }.getOrDefault(false)
        return if (isTomTom) {
            val count = runCatching {
                JSONObject(body).optJSONObject("routing")?.optJSONArray("routes")?.length() ?: 0
            }.getOrDefault(0).coerceAtMost(2)
            (0 until count).mapNotNull { idx ->
                parseTomTomBundleJson(body, destLat, destLon, destLabel, routeIndex = idx)
            }
        } else {
            val count = runCatching {
                JSONObject(body).optJSONArray("routes")?.length() ?: 0
            }.getOrDefault(0).coerceAtMost(2)
            (0 until count).mapNotNull { idx ->
                parseOsrmJson(body, destLat, destLon, destLabel, routeIndex = idx)
            }
        }
    }

    private fun parseRouteJson(
        body: String,
        destLat: Double,
        destLon: Double,
        destLabel: String,
    ): ActiveRoute? {
        return parseRouteAlternatives(body, destLat, destLon, destLabel).firstOrNull()
    }

    private fun parseTomTomBundleJson(
        body: String,
        destLat: Double,
        destLon: Double,
        destLabel: String,
        routeIndex: Int = 0,
    ): ActiveRoute? {
        return runCatching {
            val bundle = JSONObject(body)
            val routing = bundle.optJSONObject("routing") ?: return@runCatching null
            val routes = routing.optJSONArray("routes") ?: return@runCatching null
            if (routeIndex >= routes.length()) return@runCatching null
            val routeObj = routes.getJSONObject(routeIndex)

            val summary = routeObj.optJSONObject("summary") ?: JSONObject()
            val totalDistance = summary.optDouble("lengthInMeters", 0.0)
            val totalDuration = summary.optDouble("travelTimeInSeconds", 0.0)

            val geometry = mutableListOf<Pair<Double, Double>>()
            val legs = routeObj.optJSONArray("legs")
            if (legs != null) {
                for (legIdx in 0 until legs.length()) {
                    val points = legs.getJSONObject(legIdx).optJSONArray("points") ?: continue
                    for (i in 0 until points.length()) {
                        val pt = points.optJSONObject(i) ?: continue
                        val lat = pt.optDouble("latitude", Double.NaN)
                        val lon = pt.optDouble("longitude", Double.NaN)
                        if (!lat.isNaN() && !lon.isNaN()) {
                            geometry.add(lat to lon)
                        }
                    }
                }
            }

            // Parse traffic, roadworks, speedLimit, and lanes sections.
            val trafficSegments = mutableListOf<TrafficSegment>()
            val rawTrafficBarDelays = mutableListOf<ProtocolTrafficSegment>()
            val speedLimitSegments = mutableListOf<SpeedLimitSegment>()
            val laneSections = mutableListOf<Pair<Pair<Double, Double>, List<LaneInfo>>>()
            val sections = routeObj.optJSONArray("sections")
            if (sections != null && geometry.isNotEmpty()) {
                val maxIdx = (geometry.size - 1).coerceAtLeast(1).toFloat()
                for (i in 0 until sections.length()) {
                    val sec = sections.optJSONObject(i) ?: continue
                    val secType = sec.optString("sectionType", "").uppercase()
                    val startIdx = sec.optInt("startPointIndex", -1).coerceIn(0, geometry.size - 1)
                    val endIdx = sec.optInt("endPointIndex", -1).coerceIn(startIdx, geometry.size - 1)
                    if (endIdx <= startIdx) continue

                    if (secType == "LANES") {
                        val parsedLanes = parseTomTomLanesArray(sec.optJSONArray("lanes"))
                        if (parsedLanes.isNotEmpty()) {
                            laneSections.add(geometry[endIdx] to parsedLanes)
                        }
                        continue
                    }

                    if (secType == "SPEED_LIMIT" || secType == "SPEEDLIMIT") {
                        val maxSpeed = sec.optInt("maxSpeedLimitInKmh", 0)
                            .takeIf { it > 0 }
                            ?: sec.optInt("speedLimitInKmh", 0)
                        if (maxSpeed in 10..200) {
                            speedLimitSegments.add(
                                SpeedLimitSegment(
                                    startPointIndex = startIdx,
                                    endPointIndex = endIdx,
                                    speedLimitKmh = maxSpeed,
                                ),
                            )
                        }
                        continue
                    }

                    if (secType != "TRAFFIC" && secType != "ROADWORKS") continue

                    val magnitude = sec.optInt("magnitudeOfDelay", 1)
                    val simpleCat = sec.optString("simpleCategory", "").uppercase()
                    val severity = if (magnitude >= 3 || simpleCat == "ROAD_CLOSED" || simpleCat == "ACCIDENT") {
                        TrafficSeverity.SEVERE
                    } else {
                        TrafficSeverity.MODERATE
                    }
                    trafficSegments.add(
                        TrafficSegment(
                            coordinates = geometry.subList(startIdx, endIdx + 1).toList(),
                            severity = severity,
                        ),
                    )
                    val barSeverity = when {
                        magnitude >= 3 || simpleCat == "ROAD_CLOSED" || simpleCat == "ACCIDENT" -> 3
                        magnitude == 2 || secType == "ROADWORKS" -> 2
                        magnitude == 1 -> 1
                        else -> 0
                    }
                    if (barSeverity > 0) {
                        rawTrafficBarDelays.add(
                            ProtocolTrafficSegment(
                                startFraction = (startIdx / maxIdx).coerceIn(0f, 1f),
                                endFraction = (endIdx / maxIdx).coerceIn(0f, 1f),
                                severity = barSeverity,
                            ),
                        )
                    }
                }
            }
            val trafficBarSegments = normalizeTrafficBarSegments(rawTrafficBarDelays)

            // Parse guidance instructions into RouteStep list.
            val steps = mutableListOf<RouteStep>()
            val guidance = routeObj.optJSONObject("guidance")
            val instructions = guidance?.optJSONArray("instructions")
            if (instructions != null) {
                for (i in 0 until instructions.length()) {
                    val inst = instructions.optJSONObject(i) ?: continue
                    val pt = inst.optJSONObject("point")
                    val mLat = pt?.optDouble("latitude", destLat) ?: destLat
                    val mLon = pt?.optDouble("longitude", destLon) ?: destLon
                    val message = inst.optString("message", "").trim()
                    val street = inst.optString("street", "").trim()
                    val maneuver = inst.optString("maneuver", "").uppercase()
                    val distOffset = inst.optDouble("routeOffsetInMeters", 0.0)
                    val nextOffset = if (i + 1 < instructions.length()) {
                        instructions.optJSONObject(i + 1)?.optDouble("routeOffsetInMeters", totalDistance)
                            ?: totalDistance
                    } else {
                        totalDistance
                    }
                    val stepDist = (nextOffset - distOffset).coerceAtLeast(0.0)
                    val (mType, mMod) = mapTomTomManeuver(maneuver)
                    val instructionLanes = parseTomTomLanesArray(inst.optJSONArray("lanes"))
                    val matchedLanes = if (instructionLanes.isNotEmpty()) {
                        instructionLanes
                    } else {
                        laneSections.firstOrNull { (endPt, _) ->
                            haversineMeters(mLat, mLon, endPt.first, endPt.second) <= 120.0
                        }?.second ?: emptyList()
                    }

                    steps.add(
                        RouteStep(
                            instruction = message.ifBlank { formatItalianInstruction(mType, mMod, street) },
                            roadName = street.ifBlank { destLabel },
                            maneuverType = mType,
                            maneuverModifier = mMod,
                            distanceMeters = stepDist,
                            durationSeconds = if (totalDistance > 0.0) totalDuration * (stepDist / totalDistance) else 0.0,
                            maneuverLat = mLat,
                            maneuverLon = mLon,
                            lanes = matchedLanes,
                        ),
                    )
                }
            }

            // Parse TomTom Traffic Incidents (road closures, roadworks, accidents, jams).
            val incidents = parseTomTomIncidents(bundle.optJSONObject("incidents"))

            val initialIndex = if (steps.size > 1 && steps[0].maneuverType == "depart") 1 else 0
            val initialDist = steps.getOrNull(0)?.distanceMeters ?: totalDistance
            val initialLanes = steps.getOrNull(initialIndex)?.lanes
                ?.takeIf { initialDist <= LANE_GUIDANCE_MAX_DISTANCE_METERS }
                ?: emptyList()

            ActiveRoute(
                destinationLabel = destLabel,
                destinationLat = destLat,
                destinationLon = destLon,
                geometry = geometry,
                steps = steps,
                totalDistanceMeters = totalDistance,
                totalDurationSeconds = totalDuration,
                remainingDistanceMeters = totalDistance,
                remainingDurationSeconds = totalDuration,
                currentStepIndex = initialIndex,
                distanceToNextManeuverMeters = initialDist,
                trafficSegments = trafficSegments,
                incidents = incidents,
                speedLimitSegments = speedLimitSegments,
                laneGuidance = LaneGuidanceState(initialLanes),
                trafficBarSegments = trafficBarSegments,
                routeProgressFraction = 0f,
            )
        }.getOrNull()
    }

    private fun parseTomTomLanesArray(lanesArr: org.json.JSONArray?): List<LaneInfo> {
        if (lanesArr == null || lanesArr.length() == 0) return emptyList()
        val out = mutableListOf<LaneInfo>()
        for (i in 0 until lanesArr.length()) {
            val laneObj = lanesArr.optJSONObject(i) ?: continue
            val dirsArr = laneObj.optJSONArray("directions")
            val dirs = mutableListOf<String>()
            if (dirsArr != null) {
                for (d in 0 until dirsArr.length()) {
                    val dirStr = dirsArr.optString(d, "").trim().uppercase()
                    if (dirStr.isNotEmpty()) dirs.add(dirStr)
                }
            }
            if (dirs.isEmpty()) dirs.add("STRAIGHT")
            val follow = laneObj.optString("follow", "").trim()
            val recommended = laneObj.optBoolean("recommended", false) ||
                follow.isNotBlank() && !follow.equals("NONE", ignoreCase = true)
            out.add(LaneInfo(directions = dirs, isRecommended = recommended))
        }
        return out
    }

    private fun normalizeTrafficBarSegments(
        rawDelays: List<ProtocolTrafficSegment>,
    ): List<ProtocolTrafficSegment> {
        val defaultGreen = listOf(ProtocolTrafficSegment(0f, 1f, 0))
        if (rawDelays.isEmpty()) return defaultGreen
        val sorted = rawDelays.sortedBy { it.startFraction }
        val result = mutableListOf<ProtocolTrafficSegment>()
        var cursor = 0f
        for (seg in sorted) {
            val s = seg.startFraction.coerceAtLeast(cursor)
            val e = seg.endFraction.coerceAtLeast(s)
            if (s - cursor > 0.002f) {
                result.add(ProtocolTrafficSegment(cursor, s, 0))
            }
            if (e - s > 0.002f) {
                result.add(ProtocolTrafficSegment(s, e, seg.severity))
                cursor = e
            }
        }
        if (1f - cursor > 0.002f) {
            result.add(ProtocolTrafficSegment(cursor, 1f, 0))
        }
        return result.ifEmpty { defaultGreen }
    }

    private fun parseTomTomIncidents(incidentsRoot: JSONObject?): List<TrafficIncident> {
        if (incidentsRoot == null) return emptyList()
        val arr = incidentsRoot.optJSONArray("incidents") ?: return emptyList()
        val out = mutableListOf<TrafficIncident>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val props = item.optJSONObject("properties") ?: JSONObject()
            val geom = item.optJSONObject("geometry") ?: continue
            val geomType = geom.optString("type", "")
            val coords = geom.optJSONArray("coordinates") ?: continue

            val (lat, lon) = when (geomType) {
                "Point" -> {
                    if (coords.length() < 2) continue
                    coords.optDouble(1, Double.NaN) to coords.optDouble(0, Double.NaN)
                }

                "LineString" -> {
                    val firstPt = coords.optJSONArray(0) ?: continue
                    if (firstPt.length() < 2) continue
                    firstPt.optDouble(1, Double.NaN) to firstPt.optDouble(0, Double.NaN)
                }

                else -> continue
            }
            if (lat.isNaN() || lon.isNaN()) continue

            val iconCat = props.optInt("iconCategory", 0)
            val kind = when (iconCat) {
                8 -> IncidentKind.ROAD_CLOSED
                9 -> IncidentKind.ROADWORKS
                1 -> IncidentKind.ACCIDENT
                6 -> IncidentKind.TRAFFIC_JAM
                else -> IncidentKind.OTHER
            }
            val eventsArr = props.optJSONArray("events")
            val eventDesc = eventsArr?.optJSONObject(0)?.optString("description", "").orEmpty().trim()
            val fromStreet = props.optString("from", "").trim()
            val defaultLabel = when (kind) {
                IncidentKind.ROAD_CLOSED -> "Strada chiusa"
                IncidentKind.ROADWORKS -> "Lavori in corso"
                IncidentKind.ACCIDENT -> "Incidente"
                IncidentKind.TRAFFIC_JAM -> "Traffico intenso"
                IncidentKind.OTHER -> "Avviso stradale"
            }
            val description = listOf(eventDesc.ifBlank { defaultLabel }, fromStreet)
                .filter { it.isNotBlank() }
                .joinToString(" — ")

            out.add(TrafficIncident(kind = kind, description = description, lat = lat, lon = lon))
        }
        return out
    }

    private fun mapTomTomManeuver(maneuver: String): Pair<String, String?> {
        return when {
            maneuver.contains("ARRIVE") -> "arrive" to null
            maneuver.contains("DEPART") -> "depart" to null
            maneuver.contains("ROUNDABOUT") -> "roundabout" to null
            maneuver.contains("UTURN") -> "turn" to "uturn"
            maneuver.contains("SHARP_LEFT") -> "turn" to "sharp left"
            maneuver.contains("SLIGHT_LEFT") || maneuver.contains("KEEP_LEFT") -> "turn" to "slight left"
            maneuver.contains("LEFT") -> "turn" to "left"
            maneuver.contains("SHARP_RIGHT") -> "turn" to "sharp right"
            maneuver.contains("SLIGHT_RIGHT") || maneuver.contains("KEEP_RIGHT") -> "turn" to "slight right"
            maneuver.contains("RIGHT") -> "turn" to "right"
            else -> "continue" to "straight"
        }
    }

    private fun parseOsrmJson(
        body: String,
        destLat: Double,
        destLon: Double,
        destLabel: String,
        routeIndex: Int = 0,
    ): ActiveRoute? {
        return runCatching {
            val root = JSONObject(body)
            val routes = root.optJSONArray("routes") ?: return@runCatching null
            if (routeIndex >= routes.length()) return@runCatching null
            val routeObj = routes.getJSONObject(routeIndex)

            val totalDistance = routeObj.optDouble("distance", 0.0)
            val totalDuration = routeObj.optDouble("duration", 0.0)

            val geomCoords = routeObj.optJSONObject("geometry")?.optJSONArray("coordinates")
            val geometry = mutableListOf<Pair<Double, Double>>()
            if (geomCoords != null) {
                for (i in 0 until geomCoords.length()) {
                    val pt = geomCoords.optJSONArray(i) ?: continue
                    if (pt.length() >= 2) {
                        geometry.add(pt.getDouble(1) to pt.getDouble(0))
                    }
                }
            }

            val steps = mutableListOf<RouteStep>()
            val legs = routeObj.optJSONArray("legs")
            if (legs != null && legs.length() > 0) {
                val stepsArr = legs.getJSONObject(0).optJSONArray("steps")
                if (stepsArr != null) {
                    for (i in 0 until stepsArr.length()) {
                        val stepObj = stepsArr.optJSONObject(i) ?: continue
                        val maneuver = stepObj.optJSONObject("maneuver") ?: JSONObject()
                        val mType = maneuver.optString("type", "continue")
                        val mMod = maneuver.optString("modifier", "").takeIf { it.isNotBlank() }
                        val mLoc = maneuver.optJSONArray("location")
                        val mLon = mLoc?.optDouble(0, destLon) ?: destLon
                        val mLat = mLoc?.optDouble(1, destLat) ?: destLat
                        val roadName = stepObj.optString("name", "").trim()
                        val stepDist = stepObj.optDouble("distance", 0.0)
                        val stepDur = stepObj.optDouble("duration", 0.0)

                        steps.add(
                            RouteStep(
                                instruction = formatItalianInstruction(mType, mMod, roadName),
                                roadName = roadName.ifBlank { destLabel },
                                maneuverType = mType,
                                maneuverModifier = mMod,
                                distanceMeters = stepDist,
                                durationSeconds = stepDur,
                                maneuverLat = mLat,
                                maneuverLon = mLon,
                            ),
                        )
                    }
                }
            }

            val initialIndex = if (steps.size > 1 && steps[0].maneuverType == "depart") 1 else 0
            val initialDistToManeuver = steps.getOrNull(0)?.distanceMeters ?: totalDistance

            ActiveRoute(
                destinationLabel = destLabel,
                destinationLat = destLat,
                destinationLon = destLon,
                geometry = geometry,
                steps = steps,
                totalDistanceMeters = totalDistance,
                totalDurationSeconds = totalDuration,
                remainingDistanceMeters = totalDistance,
                remainingDurationSeconds = totalDuration,
                currentStepIndex = initialIndex,
                distanceToNextManeuverMeters = initialDistToManeuver,
            )
        }.getOrNull()
    }

    private fun formatItalianInstruction(type: String, modifier: String?, roadName: String): String {
        val dir = when (modifier) {
            "left" -> "a sinistra"
            "sharp left" -> "decisamente a sinistra"
            "slight left" -> "leggermente a sinistra"
            "right" -> "a destra"
            "sharp right" -> "decisamente a destra"
            "slight right" -> "leggermente a destra"
            "uturn" -> "inversione a U"
            "straight" -> "dritto"
            else -> ""
        }
        val base = when (type) {
            "depart" -> "Parti"
            "arrive" -> "Arrivo a destinazione"
            "roundabout", "rotary" -> "Alla rotonda prendi l'uscita"
            "merge" -> "Immettiti"
            "on ramp", "off ramp" -> "Prendi lo svincolo"
            "fork" -> if (dir.isNotBlank()) "Mantieni la $dir" else "Segui il bivio"
            "turn", "end of road", "new name", "continue" -> when {
                modifier == "uturn" -> "Fai inversione a U"
                dir.isNotBlank() && modifier != "straight" -> "Svolta $dir"
                else -> "Prosegui dritto"
            }
            else -> if (dir.isNotBlank()) "Svolta $dir" else "Prosegui"
        }
        return if (roadName.isNotBlank() && type != "arrive") "$base su $roadName" else base
    }

    private fun handleIncomingNavCommand(command: AutoMessage.NavCommand) {
        when (command.action) {
            NavAction.START_NAVIGATION -> {
                startNavigation(
                    query = command.query,
                    lat = command.lat,
                    lon = command.lon,
                    label = command.label,
                )
            }

            NavAction.SEARCH -> {
                val query = command.query?.takeIf { it.isNotBlank() }
                    ?: command.label?.takeIf { it.isNotBlank() }
                    ?: return
                searchPoi(query = query)
            }

            NavAction.STOP_NAVIGATION -> {
                stopNavigationAndReturn()
            }
        }
    }

    private fun launchExternalMapsIntent(
        intent: Intent,
        preferSplitScreen: Boolean,
        status: String,
    ) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (preferSplitScreen) {
            intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        }

        val launched = runCatching {
            appContext.startActivity(intent)
            true
        }.getOrElse {
            runCatching {
                intent.setPackage(null)
                appContext.startActivity(intent)
                true
            }.getOrDefault(false)
        }

        if (launched) {
            QuickReturnOverlayService.show(appContext)
            _state.update {
                it.copy(
                    lastActionStatus = status,
                    overlayPermissionGranted = canDrawOverlays(),
                )
            }
        } else {
            _state.update {
                it.copy(lastActionStatus = "Google Maps non installato su questo tablet")
            }
        }
    }

    private fun sampleAheadCorridor(
        geometry: List<Pair<Double, Double>>,
        curLat: Double,
        curLon: Double,
        maxAheadMeters: Double,
    ): List<Pair<Double, Double>> {
        if (geometry.isEmpty()) return emptyList()
        var closestIdx = 0
        var bestDist = Double.MAX_VALUE
        for (i in geometry.indices) {
            val d = haversineMeters(curLat, curLon, geometry[i].first, geometry[i].second)
            if (d < bestDist) {
                bestDist = d
                closestIdx = i
            }
        }
        val sampled = mutableListOf(geometry[closestIdx])
        var accum = 0.0
        var lastAdded = geometry[closestIdx]
        for (i in (closestIdx + 1) until geometry.size) {
            val prev = geometry[i - 1]
            val cur = geometry[i]
            accum += haversineMeters(prev.first, prev.second, cur.first, cur.second)
            if (haversineMeters(lastAdded.first, lastAdded.second, cur.first, cur.second) >= 750.0) {
                sampled.add(cur)
                lastAdded = cur
            }
            if (accum >= maxAheadMeters) break
        }
        if (sampled.size == 1 && geometry.size > closestIdx + 1) {
            sampled.add(geometry.last())
        }
        return sampled
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val out = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, out)
        return out[0].toDouble()
    }

    private fun resolveRouteSpeedLimit(route: ActiveRoute?, lat: Double, lon: Double): Int? {
        if (route == null || route.speedLimitSegments.isEmpty() || route.geometry.isEmpty()) return null
        val latScale = 111_320.0
        val lonScale = 111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        var closestIdx = 0
        var bestDist = Double.MAX_VALUE
        for (i in route.geometry.indices) {
            val (pLat, pLon) = route.geometry[i]
            val d = hypot((pLon - lon) * lonScale, (pLat - lat) * latScale)
            if (d < bestDist) {
                bestDist = d
                closestIdx = i
            }
        }
        if (bestDist > 45.0) return null
        return route.speedLimitSegments.firstOrNull { seg ->
            closestIdx in seg.startPointIndex..seg.endPointIndex
        }?.speedLimitKmh
    }

    private fun minDistanceToPolylineMeters(
        lat: Double,
        lon: Double,
        polyline: List<Pair<Double, Double>>,
    ): Double {
        if (polyline.isEmpty()) return 0.0
        if (polyline.size == 1) return haversineMeters(lat, lon, polyline[0].first, polyline[0].second)

        val latScale = 111_320.0
        val lonScale = 111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        var best = Double.MAX_VALUE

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
            if (dist < best) best = dist
        }
        return best
    }

    private fun handleIncomingSpeedCameraAlert(alert: AutoMessage.SpeedCameraAlert) {
        speedCameraClearJob?.cancel()
        if (alert.distanceMeters <= 0 || alert.type.isBlank()) {
            _state.update { it.copy(activeSpeedCameraAlert = null) }
            return
        }

        _state.update { it.copy(activeSpeedCameraAlert = alert) }

        val now = System.currentTimeMillis()
        val key = alert.type.uppercase()
        val lastSpoken = lastSpeedCameraTtsByType[key] ?: 0L
        if (now - lastSpoken >= SPEED_CAMERA_TTS_COOLDOWN_MS) {
            lastSpeedCameraTtsByType[key] = now
            val spokenKind = if (key == "TUTOR") "tutor" else "autovelox"
            val spokenDist = ((alert.distanceMeters + 25) / 50) * 50
            val limitSuffix = alert.maxSpeedKmh?.let { ", limite $it chilometri orari" }.orEmpty()
            sendNavigationTts(
                text = "Attenzione, $spokenKind tra ${spokenDist.coerceAtLeast(50)} metri$limitSuffix",
                priority = true,
            )
        }

        speedCameraClearJob = scope.launch {
            delay(SPEED_CAMERA_BANNER_TIMEOUT_MS)
            _state.update { it.copy(activeSpeedCameraAlert = null) }
        }
    }

    private fun maybeSpeakManeuverCue(stepIdx: Int, step: RouteStep, distMeters: Double) {
        if (_state.value.voiceGuidanceMuted) return
        val spokenManeuver = formatSpokenManeuver(step)
        if (spokenManeuver.isBlank()) return

        when {
            distMeters <= 40.0 -> {
                if (spokenStepThresholds.add("$stepIdx:40")) {
                    sendNavigationTts("$spokenManeuver ora", priority = true)
                }
            }

            distMeters in 55.0..170.0 -> {
                if (spokenStepThresholds.add("$stepIdx:150")) {
                    val rounded = (((distMeters + 25.0) / 50.0).toInt() * 50).coerceIn(100, 200)
                    sendNavigationTts("Tra $rounded metri $spokenManeuver", priority = false)
                }
            }

            distMeters in 220.0..520.0 -> {
                if (spokenStepThresholds.add("$stepIdx:500")) {
                    val rounded = (((distMeters + 50.0) / 100.0).toInt() * 100).coerceIn(300, 500)
                    sendNavigationTts("Tra $rounded metri $spokenManeuver", priority = false)
                }
            }
        }
    }

    private fun formatSpokenManeuver(step: RouteStep): String {
        val base = step.instruction.trim()
        val road = step.roadName.trim()
        if (base.isBlank()) return road
        return if (road.isNotBlank() && !base.contains(road, ignoreCase = true)) {
            "$base su $road"
        } else {
            base
        }
    }

    private fun sendNavigationTts(text: String, priority: Boolean) {
        if (_state.value.voiceGuidanceMuted) return
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (server.connectionState.value.status != ServerStatus.CONNECTED) return
        scope.launch {
            server.send(AutoMessage.SpeakTts(text = clean, priority = priority))
        }
    }

    private fun findClosestRoutePointAndBearing(
        lat: Double,
        lon: Double,
        geometry: List<Pair<Double, Double>>,
        searchStartIdx: Int,
    ): Triple<Double, Int, Double?> {
        if (geometry.size < 2) return Triple(Double.MAX_VALUE, 0, null)
        val latScale = 111_320.0
        val lonScale = 111_320.0 * kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.01)

        var bestDist = Double.MAX_VALUE
        var bestIdx = 0
        var bestBearing: Double? = null

        val start = searchStartIdx.coerceIn(0, geometry.lastIndex - 1)
        for (pass in 0..1) {
            val fromIdx = if (pass == 0) start else 0
            val toIdx = if (pass == 0) geometry.lastIndex - 1 else start
            for (i in fromIdx..toIdx) {
                val (aLat, aLon) = geometry[i]
                val (bLat, bLon) = geometry[i + 1]
                val ax = (aLon - lon) * lonScale
                val ay = (aLat - lat) * latScale
                val bx = (bLon - lon) * lonScale
                val by = (bLat - lat) * latScale
                val dx = bx - ax
                val dy = by - ay
                val lenSq = dx * dx + dy * dy
                val t = if (lenSq > 1e-4) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
                val dist = kotlin.math.hypot(ax + t * dx, ay + t * dy)
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = if (t > 0.5) i + 1 else i
                    bestBearing = if (lenSq > 1e-4) {
                        ((Math.toDegrees(kotlin.math.atan2(dx, dy)) + 360.0) % 360.0)
                    } else null
                }
            }
            if (bestDist <= OFF_ROUTE_THRESHOLD_METERS) break
        }
        return Triple(bestDist, bestIdx, bestBearing)
    }

    private fun findClosestPolylineIndex(
        lat: Double,
        lon: Double,
        geometry: List<Pair<Double, Double>>,
    ): Int {
        if (geometry.isEmpty()) return -1
        var bestIdx = 0
        var bestDist = Double.MAX_VALUE
        val latScale = 111_320.0
        val lonScale = 111_320.0 * kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        for (i in geometry.indices) {
            val (pLat, pLon) = geometry[i]
            val d = kotlin.math.hypot((pLon - lon) * lonScale, (pLat - lat) * latScale)
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun angularDiffDegrees(a: Double, b: Double): Double {
        val diff = kotlin.math.abs(a - b) % 360.0
        return if (diff > 180.0) 360.0 - diff else diff
    }

    companion object {
        const val GOOGLE_MAPS_PACKAGE: String = "com.google.android.apps.maps"
        private const val DEFAULT_START_LAT: Double = 45.4642
        private const val DEFAULT_START_LON: Double = 9.1900
        private const val OFF_ROUTE_THRESHOLD_METERS: Double = 45.0
        private const val OFF_ROUTE_SUSTAINED_MS: Long = 3_000L
        private const val WRONG_WAY_ANGLE_DEG: Double = 135.0
        private const val WRONG_WAY_MIN_SPEED_MPS: Float = 3.0f
        private const val STEP_ADVANCE_THRESHOLD_METERS: Double = 30.0
        private const val ARRIVAL_THRESHOLD_METERS: Double = 35.0
        private const val INCIDENT_ALERT_DISTANCE_METERS: Double = 500.0
        private const val LANE_GUIDANCE_MAX_DISTANCE_METERS: Double = 600.0
        private const val REROUTE_COOLDOWN_MS: Long = 9_000L
        private const val SPEED_CAMERA_TTS_COOLDOWN_MS: Long = 60_000L
        private const val SPEED_CAMERA_BANNER_TIMEOUT_MS: Long = 5_000L
        private const val SPEED_UI_THROTTLE_MS: Long = 160L
    }
}

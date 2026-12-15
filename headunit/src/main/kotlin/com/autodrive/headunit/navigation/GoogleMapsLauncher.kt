package com.autodrive.headunit.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.NavAction
import com.autodrive.protocol.SavedPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NavigationUiState(
    val activeDestinationLabel: String? = null,
    val lastActionStatus: String = "Google Maps nativo pronto",
    val overlayPermissionGranted: Boolean = false,
)

class GoogleMapsLauncher(
    context: Context,
    private val server: AutoDriveServer,
    private val favoritesRepository: FavoritesRepository,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var returnActivityClass: Class<*>? = null

    private val _state = MutableStateFlow(
        NavigationUiState(overlayPermissionGranted = canDrawOverlays()),
    )
    val state: StateFlow<NavigationUiState> = _state.asStateFlow()

    init {
        scope.launch {
            server.incomingMessages.collect { message ->
                if (message is AutoMessage.NavCommand) {
                    handleIncomingNavCommand(message)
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

    fun openMapsHome(preferSplitScreen: Boolean = true) {
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(GOOGLE_MAPS_PACKAGE)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")).setPackage(GOOGLE_MAPS_PACKAGE)
        launchMapsIntent(launchIntent, preferSplitScreen, status = "Google Maps aperto")
    }

    fun navigateToPlace(place: SavedPlace, preferSplitScreen: Boolean = true) {
        startNavigation(
            query = place.address?.takeIf { it.isNotBlank() } ?: place.label,
            lat = place.lat,
            lon = place.lon,
            label = place.label,
            preferSplitScreen = preferSplitScreen,
        )
    }

    fun startNavigation(
        query: String? = null,
        lat: Double? = null,
        lon: Double? = null,
        label: String? = null,
        preferSplitScreen: Boolean = true,
    ) {
        val cleanQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        val uri = when {
            lat != null && lon != null -> {
                Uri.parse("google.navigation:q=$lat,$lon&mode=d")
            }

            cleanQuery != null -> {
                Uri.parse("google.navigation:q=${Uri.encode(cleanQuery)}&mode=d")
            }

            else -> {
                Uri.parse("geo:0,0")
            }
        }

        val displayLabel = label?.trim()?.takeIf { it.isNotEmpty() }
            ?: cleanQuery
            ?: if (lat != null && lon != null) "$lat, $lon" else "Google Maps"

        favoritesRepository.recordRecent(
            label = displayLabel,
            address = cleanQuery,
            lat = lat,
            lon = lon,
        )

        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(GOOGLE_MAPS_PACKAGE)
        _state.update { it.copy(activeDestinationLabel = displayLabel) }
        launchMapsIntent(
            intent = intent,
            preferSplitScreen = preferSplitScreen,
            status = "Navigazione avviata verso $displayLabel",
        )
    }

    fun searchPoi(
        query: String,
        preferSplitScreen: Boolean = true,
    ) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return

        val uri = Uri.parse("geo:0,0?q=${Uri.encode(cleanQuery)}")
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(GOOGLE_MAPS_PACKAGE)
        _state.update { it.copy(activeDestinationLabel = cleanQuery) }
        launchMapsIntent(
            intent = intent,
            preferSplitScreen = preferSplitScreen,
            status = "Ricerca POI: $cleanQuery",
        )
    }

    fun stopNavigationAndReturn() {
        QuickReturnOverlayService.hide(appContext)
        _state.update {
            it.copy(
                activeDestinationLabel = null,
                lastActionStatus = "Ritornato ad AutoDrive",
            )
        }
        val targetClass = returnActivityClass ?: return
        val returnIntent = Intent(appContext, targetClass).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        runCatching { appContext.startActivity(returnIntent) }
    }

    private fun handleIncomingNavCommand(command: AutoMessage.NavCommand) {
        when (command.action) {
            NavAction.START_NAVIGATION -> {
                startNavigation(
                    query = command.query,
                    lat = command.lat,
                    lon = command.lon,
                    label = command.label,
                    preferSplitScreen = true,
                )
            }

            NavAction.SEARCH -> {
                val query = command.query?.takeIf { it.isNotBlank() }
                    ?: command.label?.takeIf { it.isNotBlank() }
                    ?: return
                searchPoi(query = query, preferSplitScreen = true)
            }

            NavAction.STOP_NAVIGATION -> {
                stopNavigationAndReturn()
            }
        }
    }

    private fun launchMapsIntent(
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
            // Fallback without package restriction if Maps variant differs.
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

    companion object {
        const val GOOGLE_MAPS_PACKAGE: String = "com.google.android.apps.maps"
    }
}

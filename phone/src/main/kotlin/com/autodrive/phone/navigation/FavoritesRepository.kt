package com.autodrive.phone.navigation

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.NavAction
import com.autodrive.protocol.PlaceCategory
import com.autodrive.protocol.ProtocolJson
import com.autodrive.protocol.SavedPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

private val Context.phoneFavoritesStore: DataStore<Preferences> by preferencesDataStore(
    name = "phone_favorites",
)

class FavoritesRepository(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listSerializer = ListSerializer(SavedPlace.serializer())

    private val _places = MutableStateFlow<List<SavedPlace>>(emptyList())
    val places: StateFlow<List<SavedPlace>> = _places.asStateFlow()

    init {
        scope.launch {
            val loaded = readFromStore()
            _places.value = normalizePlaces(loaded)
        }
        observeIncomingSync()
        observeWsConnectForSync()
    }

    fun saveHome(address: String, lat: Double? = null, lon: Double? = null) {
        upsertPlace(
            SavedPlace(
                id = HOME_ID,
                label = "Casa",
                address = address.trim(),
                lat = lat,
                lon = lon,
                category = PlaceCategory.HOME,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    fun saveWork(address: String, lat: Double? = null, lon: Double? = null) {
        upsertPlace(
            SavedPlace(
                id = WORK_ID,
                label = "Lavoro",
                address = address.trim(),
                lat = lat,
                lon = lon,
                category = PlaceCategory.WORK,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    fun saveFavorite(
        label: String,
        address: String,
        lat: Double? = null,
        lon: Double? = null,
    ) {
        val cleanLabel = label.trim().ifBlank { address.trim() }
        if (cleanLabel.isBlank()) return
        upsertPlace(
            SavedPlace(
                id = "fav-${UUID.randomUUID()}",
                label = cleanLabel,
                address = address.trim().ifBlank { cleanLabel },
                lat = lat,
                lon = lon,
                category = PlaceCategory.FAVORITE,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    fun sendDestinationToCar(
        query: String? = null,
        lat: Double? = null,
        lon: Double? = null,
        label: String? = null,
    ) {
        val cleanQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() } ?: cleanQuery
        if (cleanQuery == null && (lat == null || lon == null)) return

        recordRecent(
            label = cleanLabel ?: "$lat, $lon",
            address = cleanQuery,
            lat = lat,
            lon = lon,
        )

        scope.launch {
            connector.send(
                AutoMessage.NavCommand(
                    action = NavAction.START_NAVIGATION,
                    query = cleanQuery,
                    lat = lat,
                    lon = lon,
                    label = cleanLabel,
                ),
            )
        }
    }

    fun recordRecent(
        label: String,
        address: String? = null,
        lat: Double? = null,
        lon: Double? = null,
    ) {
        val cleanLabel = label.trim().ifBlank { address?.trim().orEmpty() }
        if (cleanLabel.isBlank() && (lat == null || lon == null)) return
        val key = (address?.trim()?.lowercase() ?: cleanLabel.lowercase())
            .ifBlank { "${lat}_${lon}" }
        upsertPlace(
            SavedPlace(
                id = "recent-$key",
                label = cleanLabel.ifBlank { "$lat, $lon" },
                address = address?.trim()?.ifBlank { null },
                lat = lat,
                lon = lon,
                category = PlaceCategory.RECENT,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    fun deletePlace(id: String) {
        scope.launch {
            val updated = _places.value.filterNot { it.id == id }
            persistAndSync(updated)
        }
    }

    suspend fun replacePlaces(imported: List<SavedPlace>) {
        val normalized = normalizePlaces(imported)
        persistAndSync(normalized)
    }

    private fun upsertPlace(place: SavedPlace) {
        scope.launch {
            val current = _places.value.filterNot {
                it.id == place.id ||
                    (place.category == PlaceCategory.HOME && it.category == PlaceCategory.HOME) ||
                    (place.category == PlaceCategory.WORK && it.category == PlaceCategory.WORK)
            }
            val updated = normalizePlaces(current + place)
            persistAndSync(updated)
        }
    }

    private suspend fun persistAndSync(updated: List<SavedPlace>) {
        _places.value = updated
        writeToStore(updated)
        connector.send(AutoMessage.NavFavoritesSync(favorites = updated))
    }

    private fun observeIncomingSync() {
        scope.launch {
            connector.incomingMessages.collect { message ->
                if (message is AutoMessage.NavFavoritesSync) {
                    val merged = mergePlaces(_places.value, message.favorites)
                    if (merged != _places.value) {
                        _places.value = merged
                        writeToStore(merged)
                    }
                }
            }
        }
    }

    private fun observeWsConnectForSync() {
        scope.launch {
            connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        connector.send(AutoMessage.NavFavoritesSync(favorites = _places.value))
                    }
                }
        }
    }

    private suspend fun readFromStore(): List<SavedPlace> {
        val raw = appContext.phoneFavoritesStore.data.first()[KEY_FAVORITES_JSON].orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            ProtocolJson.json.decodeFromString(listSerializer, raw)
        }.getOrDefault(emptyList())
    }

    private suspend fun writeToStore(places: List<SavedPlace>) {
        val encoded = ProtocolJson.json.encodeToString(listSerializer, places)
        appContext.phoneFavoritesStore.edit { prefs ->
            prefs[KEY_FAVORITES_JSON] = encoded
        }
    }

    private fun mergePlaces(
        local: List<SavedPlace>,
        remote: List<SavedPlace>,
    ): List<SavedPlace> {
        val byId = LinkedHashMap<String, SavedPlace>()
        for (item in local) {
            byId[item.id] = item
        }
        for (item in remote) {
            val existing = byId[item.id]
            if (existing == null || item.updatedAtMs >= existing.updatedAtMs) {
                byId[item.id] = item
            }
        }
        return normalizePlaces(byId.values.toList())
    }

    private fun normalizePlaces(raw: List<SavedPlace>): List<SavedPlace> {
        val home = raw.filter { it.category == PlaceCategory.HOME }
            .maxByOrNull { it.updatedAtMs }
        val work = raw.filter { it.category == PlaceCategory.WORK }
            .maxByOrNull { it.updatedAtMs }
        val favorites = raw
            .filter { it.category == PlaceCategory.FAVORITE || it.category == PlaceCategory.CUSTOM }
            .sortedByDescending { it.updatedAtMs }
        val recents = raw
            .filter { it.category == PlaceCategory.RECENT }
            .sortedByDescending { it.updatedAtMs }
            .take(MAX_RECENTS)

        return buildList {
            if (home != null) add(home)
            if (work != null) add(work)
            addAll(favorites)
            addAll(recents)
        }
    }

    companion object {
        private const val HOME_ID = "home"
        private const val WORK_ID = "work"
        private const val MAX_RECENTS = 10
        private val KEY_FAVORITES_JSON = stringPreferencesKey("favorites_json")
    }
}

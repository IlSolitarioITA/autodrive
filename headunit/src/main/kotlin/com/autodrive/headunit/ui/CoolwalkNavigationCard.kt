package com.autodrive.headunit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autodrive.headunit.navigation.NavigationUiState
import com.autodrive.protocol.PlaceCategory
import com.autodrive.protocol.SavedPlace

private enum class PlaceDialogMode {
    HOME,
    WORK,
    FAVORITE,
}

@Composable
fun CoolwalkNavigationCard(
    navState: NavigationUiState,
    places: List<SavedPlace>,
    expanded: Boolean,
    onNavigateQuery: (String) -> Unit,
    onSearchPoi: (String) -> Unit,
    onNavigatePlace: (SavedPlace) -> Unit,
    onSaveHome: (String) -> Unit,
    onSaveWork: (String) -> Unit,
    onSaveFavorite: (label: String, address: String) -> Unit,
    onOpenMapsHome: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onExpandToggle: () -> Unit,
    onSwapSplitFocus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var searchQuery by remember { mutableStateOf("") }
    var dialogMode by remember { mutableStateOf<PlaceDialogMode?>(null) }

    val homePlace = remember(places) { places.firstOrNull { it.category == PlaceCategory.HOME } }
    val workPlace = remember(places) { places.firstOrNull { it.category == PlaceCategory.WORK } }
    val listPlaces = remember(places) {
        places.filter { it.category != PlaceCategory.HOME && it.category != PlaceCategory.WORK }
    }

    Surface(
        modifier = modifier.clip(RoundedCornerShape(28.dp)),
        shape = RoundedCornerShape(28.dp),
        color = Color(0xFF101926),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF14283D), Color(0xFF0C141F)),
                    ),
                )
                .padding(18.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF34A853).copy(alpha = 0.22f),
                            modifier = Modifier.size(38.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = CoolwalkIcons.Navigation,
                                    contentDescription = null,
                                    tint = Color(0xFF4ADE80),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Column {
                            Text(
                                text = "Navigazione Maps",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            Text(
                                text = navState.lastActionStatus,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.70f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!expanded) {
                            OutlinedButton(onClick = onSwapSplitFocus) {
                                Text("Split")
                            }
                        }
                        OutlinedButton(onClick = onExpandToggle) {
                            Text(if (expanded) "Riduci" else "Espandi")
                        }
                    }
                }

                // Destination search bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Cerca destinazione o indirizzo...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            if (searchQuery.isNotBlank()) {
                                onNavigateQuery(searchQuery)
                                searchQuery = ""
                            }
                        },
                        enabled = searchQuery.isNotBlank(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Vai")
                    }
                }

                // Quick Home & Work buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = {
                            if (homePlace != null) {
                                onNavigatePlace(homePlace)
                            } else {
                                dialogMode = PlaceDialogMode.HOME
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Color(0xFF1F3552),
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(
                            text = if (homePlace != null) "Casa" else "Imposta Casa",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            if (workPlace != null) {
                                onNavigatePlace(workPlace)
                            } else {
                                dialogMode = PlaceDialogMode.WORK
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Color(0xFF1F3552),
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(
                            text = if (workPlace != null) "Lavoro" else "Imposta Lavoro",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    OutlinedButton(
                        onClick = { dialogMode = PlaceDialogMode.FAVORITE },
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text("+ Preferito")
                    }
                }

                // Quick POI shortcuts
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (poi in listOf("Benzinaio", "Parcheggio", "Bar")) {
                        FilledTonalButton(
                            onClick = { onSearchPoi(poi) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color.White.copy(alpha = 0.08f),
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(poi, maxLines = 1)
                        }
                    }
                }

                // Synced Favorites & Recents list
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (listPlaces.isEmpty()) {
                        item {
                            Text(
                                text = "Nessun preferito o recente salvato. Aggiungi una meta o inviala dal telefono.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.60f),
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    } else {
                        items(listPlaces, key = { it.id }) { place ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .clickable { onNavigatePlace(place) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = place.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = place.address?.takeIf { it != place.label }
                                    if (!sub.isNullOrBlank()) {
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White.copy(alpha = 0.65f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Text(
                                    text = if (place.category == PlaceCategory.RECENT) "Recente" else "Preferito",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF8AB4F8),
                                )
                            }
                        }
                    }
                }

                // Bottom actions: Open Maps + Floating Overlay permission
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onOpenMapsHome,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text("Apri Google Maps")
                    }
                    OutlinedButton(
                        onClick = onRequestOverlayPermission,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(if (navState.overlayPermissionGranted) "Bolla OK" else "Attiva Bolla")
                    }
                }
            }
        }
    }

    dialogMode?.let { mode ->
        SavePlaceDialog(
            mode = mode,
            onDismiss = { dialogMode = null },
            onSave = { label, address ->
                when (mode) {
                    PlaceDialogMode.HOME -> onSaveHome(address)
                    PlaceDialogMode.WORK -> onSaveWork(address)
                    PlaceDialogMode.FAVORITE -> onSaveFavorite(label, address)
                }
                dialogMode = null
            },
        )
    }
}

@Composable
private fun SavePlaceDialog(
    mode: PlaceDialogMode,
    onDismiss: () -> Unit,
    onSave: (label: String, address: String) -> Unit,
) {
    var label by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }

    val title = when (mode) {
        PlaceDialogMode.HOME -> "Imposta indirizzo Casa"
        PlaceDialogMode.WORK -> "Imposta indirizzo Lavoro"
        PlaceDialogMode.FAVORITE -> "Aggiungi Preferito"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mode == PlaceDialogMode.FAVORITE) {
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

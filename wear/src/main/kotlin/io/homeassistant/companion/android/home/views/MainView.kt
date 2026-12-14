package io.homeassistant.companion.android.home.views

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Animation
import io.github.timoptr.mdiicons.generated.Cog
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay
import io.homeassistant.companion.android.common.util.STATE_UNKNOWN
import io.homeassistant.companion.android.home.MainViewModel
import io.homeassistant.companion.android.theme.WearAppTheme
import io.homeassistant.companion.android.theme.getFilledTonalButtonColors
import io.homeassistant.companion.android.theme.getPrimaryButtonColors
import io.homeassistant.companion.android.theme.wearColorScheme
import io.homeassistant.companion.android.util.getIcon
import io.homeassistant.companion.android.util.onEntityClickedFeedback
import io.homeassistant.companion.android.views.ExpandableListHeader
import io.homeassistant.companion.android.views.ListHeader
import io.homeassistant.companion.android.views.ThemeLazyColumn

@Composable
fun MainView(
    uiState: MainViewModel.MainViewUiState,
    entityClassification: MainViewModel.EntityClassification,
    onEntityClicked: (String, String) -> Unit,
    onEntityLongClicked: (String) -> Unit,
    onRetryLoadEntitiesClicked: () -> Unit,
    onSettingsClicked: () -> Unit,
    onNavigationClicked: (
        entityIdLists: Map<String, List<String>>,
        listOrder: List<String>,
        filter: (EntityDisplay) -> Boolean,
    ) -> Unit,
    isHapticEnabled: Boolean,
    isToastEnabled: Boolean,
) {
    var expandedFavorites: Boolean by rememberSaveable { mutableStateOf(true) }

    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current

    val favoriteEntityIds = uiState.favoriteEntityIds
    val entitiesWithCategory = entityClassification.entitiesWithCategory
    val entitiesHidden = entityClassification.entitiesHidden
    val hasAreasToShow = entityClassification.hasAreasToShow
    val hasMoreEntitiesToShow = entityClassification.hasMoreEntitiesToShow

    WearAppTheme {
        ThemeLazyColumn {
            if (favoriteEntityIds.isNotEmpty()) {
                item {
                    ExpandableListHeader(
                        string = stringResource(commonR.string.favorites),
                        expanded = expandedFavorites,
                        onExpandChanged = { expandedFavorites = it },
                    )
                }
                if (expandedFavorites) {
                    items(favoriteEntityIds.size) { index ->
                        val favoriteEntityID = favoriteEntityIds[index].split(",")[0]
                        if (uiState.displayItems.isEmpty()) {
                            // when we don't have the state of the entity, create a Chip from cache as we don't have the state yet
                            val cached = uiState.favoriteCaches.find { it.id == favoriteEntityID }
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth(),
                                icon = {
                                    Image(
                                        imageVector = getIcon(
                                            cached?.icon,
                                            favoriteEntityID.split(".")[0],
                                        ).rememberImageVector(),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(wearColorScheme.onSurface),
                                    )
                                },
                                label = {
                                    Text(
                                        text = cached?.name ?: favoriteEntityID,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                onClick = {
                                    onEntityClicked(favoriteEntityID, STATE_UNKNOWN)
                                    onEntityClickedFeedback(
                                        isToastEnabled,
                                        isHapticEnabled,
                                        context,
                                        favoriteEntityID,
                                        haptic,
                                    )
                                },
                                colors = getFilledTonalButtonColors(),
                            )
                        } else {
                            uiState.displayItems[favoriteEntityID]?.let {
                                EntityUi(
                                    it,
                                    onEntityClicked,
                                    isHapticEnabled,
                                    isToastEnabled,
                                ) { entityId -> onEntityLongClicked(entityId) }
                            }
                        }
                    }
                }
            }

            if (!uiState.isFavoritesOnly) {
                when (uiState.loadingState) {
                    MainViewModel.LoadingState.LOADING -> {
                        if (favoriteEntityIds.isEmpty()) {
                            // Add a Spacer to prevent settings being pushed to the screen center
                            item { Spacer(modifier = Modifier.fillMaxWidth()) }
                        }
                        item {
                            val minHeight =
                                if (favoriteEntityIds.isEmpty()) {
                                    LocalConfiguration.current.screenHeightDp - 64
                                } else {
                                    0
                                }
                            Column(
                                modifier = Modifier
                                    .heightIn(min = minHeight.dp)
                                    .fillMaxSize()
                                    .padding(vertical = if (favoriteEntityIds.isEmpty()) 0.dp else 32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                ListHeader(id = commonR.string.loading)
                                CircularProgressIndicator()
                            }
                        }
                    }
                    MainViewModel.LoadingState.ERROR -> {
                        if (favoriteEntityIds.isEmpty()) {
                            // Add a Spacer to prevent text being cut off by screen edges
                            item { Spacer(modifier = Modifier.fillMaxWidth()) }
                        }
                        item {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                ListHeader(id = commonR.string.error_loading_entities)
                                Button(
                                    label = {
                                        Text(
                                            text = stringResource(commonR.string.retry),
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    },
                                    onClick = onRetryLoadEntitiesClicked,
                                    colors = ButtonDefaults.buttonColors(),
                                )
                                Spacer(modifier = Modifier.height(32.dp))
                            }
                        }
                    }
                    MainViewModel.LoadingState.READY -> {
                        if (uiState.displayItems.isEmpty()) {
                            item {
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        text = stringResource(commonR.string.no_supported_entities),
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 32.dp),
                                    )
                                    Text(
                                        text = stringResource(commonR.string.no_supported_entities_summary),
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 8.dp),
                                    )
                                }
                            }
                        }

                        if (hasAreasToShow) {
                            item {
                                ListHeader(id = commonR.string.areas)
                            }
                            for (area in uiState.areas) {
                                val areaEntityIds = uiState.entitiesByArea[area]
                                val entitiesToShow = areaEntityIds?.filter { entityId ->
                                    entityId !in entitiesWithCategory &&
                                        entityId !in entitiesHidden
                                }
                                if (!entitiesToShow.isNullOrEmpty()) {
                                    item {
                                        Button(
                                            modifier = Modifier.fillMaxWidth(),
                                            label = { Text(area) },
                                            onClick = {
                                                onNavigationClicked(
                                                    mapOf(area to areaEntityIds),
                                                    listOf(area),
                                                ) {
                                                    it.entityId !in entitiesWithCategory &&
                                                        it.entityId !in entitiesHidden
                                                }
                                            },
                                            colors = getPrimaryButtonColors(),
                                        )
                                    }
                                }
                            }
                        }

                        if (hasMoreEntitiesToShow) {
                            item {
                                ListHeader(id = commonR.string.more_entities)
                            }
                        }

                        // Buttons for each domain with filtered entities
                        for (domain in uiState.entitiesByDomainFilteredOrder) {
                            val domainEntityIds = uiState.entitiesByDomainFiltered[domain]
                            val domainName = uiState.domainNames[domain]
                            if (domainEntityIds != null && domainName != null) {
                                item {
                                    Button(
                                        modifier = Modifier.fillMaxWidth(),
                                        icon = {
                                            getIcon(
                                                "",
                                                domain,
                                            ).let {
                                                Image(imageVector = it.rememberImageVector(), contentDescription = null)
                                            }
                                        },
                                        label = { Text(domainName) },
                                        onClick = {
                                            onNavigationClicked(
                                                mapOf(domainName to domainEntityIds),
                                                listOf(domainName),
                                            ) { true }
                                        },
                                        colors = getPrimaryButtonColors(),
                                    )
                                }
                            }
                        }

                        item {
                            Spacer(modifier = Modifier.height(32.dp))
                        }
                        // All entities regardless of area
                        if (uiState.displayItems.isNotEmpty()) {
                            item {
                                Button(
                                    modifier = Modifier
                                        .fillMaxWidth(),
                                    icon = {
                                        Image(
                                            imageVector = Mdi.Animation.rememberImageVector(),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(Color.White),
                                        )
                                    },
                                    label = {
                                        Text(text = stringResource(commonR.string.all_entities))
                                    },
                                    onClick = {
                                        onNavigationClicked(
                                            uiState.entitiesByDomain.mapKeys { (key, _) ->
                                                uiState.domainNames[key] ?: key
                                            },
                                            uiState.entitiesByDomain.keys.map { key ->
                                                uiState.domainNames[key] ?: key
                                            }.sorted(),
                                        ) { true }
                                    },
                                    colors = getFilledTonalButtonColors(),
                                )
                            }
                        }
                    }
                }
            }

            if (uiState.isFavoritesOnly) {
                item {
                    Spacer(Modifier.padding(32.dp))
                }
            }

            // Settings
            item {
                Button(
                    modifier = Modifier
                        .fillMaxWidth(),
                    icon = {
                        Image(
                            imageVector = Mdi.Cog.rememberImageVector(),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(Color.White),
                        )
                    },
                    label = { Text(stringResource(commonR.string.settings)) },
                    onClick = onSettingsClicked,
                    colors = getFilledTonalButtonColors(),
                )
            }
        }
    }
}

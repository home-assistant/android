package io.homeassistant.companion.android.settings.vehicle.views

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Close
import io.github.timoptr.mdiicons.generated.DragHorizontalVariant
import io.github.timoptr.mdiicons.generated.Lightbulb
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.ButtonVariant
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.composable.HADropdownMenu
import io.homeassistant.companion.android.common.compose.composable.HAIconButton
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.common.compose.theme.MaxButtonWidth
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.prefs.AutoFavorite
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.settings.vehicle.ManageAndroidAutoViewModel
import io.homeassistant.companion.android.util.compose.entity.EntityPicker
import io.homeassistant.companion.android.util.plus
import io.homeassistant.companion.android.util.safeBottomPaddingValues
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Displays the screen to choose and order the vehicle favorites, backed by [ManageAndroidAutoViewModel]. */
@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun AndroidAutoFavoritesScreen(
    androidAutoViewModel: ManageAndroidAutoViewModel,
    serversList: List<Server>,
    defaultServer: Int,
    modifier: Modifier = Modifier,
) {
    var selectedServer by remember(defaultServer) { mutableIntStateOf(defaultServer) }
    val servers = remember(serversList) {
        serversList.map { HADropdownItem(key = it.id, label = it.friendlyName) }
    }

    val favoriteEntities = androidAutoViewModel.favoritesList.toList()
    val displayState = androidAutoViewModel.displayEntities
    val favorites = remember(favoriteEntities, displayState, selectedServer) {
        val loadedState = displayState as? EntityDisplayState.Loaded
        favoriteEntities
            .filter { it.serverId == selectedServer }
            .mapNotNull { favorite -> loadedState?.entity(favorite.entityId)?.let { FavoriteItem(favorite, it) } }
    }
    // The picker shows the entities not already in the favorites
    var pickerDisplayState by remember {
        mutableStateOf<EntityDisplayState<EntityDisplayWithContext>>(EntityDisplayState.Loading)
    }
    LaunchedEffect(favoriteEntities.size, displayState, selectedServer) {
        pickerDisplayState = androidAutoViewModel.getAvailableEntities(selectedServer)
    }

    AndroidAutoFavoritesContent(
        isLoading = androidAutoViewModel.isLoading,
        servers = servers,
        selectedServerId = selectedServer,
        availableEntities = pickerDisplayState,
        favorites = favorites,
        onServerSelected = {
            androidAutoViewModel.loadEntities(it)
            selectedServer = it
        },
        onAddFavorite = { androidAutoViewModel.onEntitySelected(true, it, selectedServer) },
        onRemoveFavorite = { androidAutoViewModel.onEntitySelected(false, it, selectedServer) },
        onMoveFavorite = { from, to ->
            androidAutoViewModel.onMove(from, to)
            androidAutoViewModel.saveFavorites()
        },
        modifier = modifier,
    )
}

/** A [favorite] of the selected server with the [entity] to display for it. */
internal data class FavoriteItem(val favorite: AutoFavorite, val entity: EntityDisplayWithContext)

@Composable
internal fun AndroidAutoFavoritesContent(
    isLoading: Boolean,
    servers: List<HADropdownItem<Int>>,
    selectedServerId: Int,
    availableEntities: EntityDisplayState<EntityDisplayWithContext>,
    favorites: List<FavoriteItem>,
    onServerSelected: (Int) -> Unit,
    onAddFavorite: (entityId: String) -> Unit,
    onRemoveFavorite: (entityId: String) -> Unit,
    onMoveFavorite: (from: LazyListItemInfo, to: LazyListItemInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lazyListState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(lazyListState) { from, to -> onMoveFavorite(from, to) }

    LazyColumn(
        state = lazyListState,
        contentPadding = PaddingValues(vertical = HADimens.SPACE4) + safeBottomPaddingValues(applyHorizontal = false),
        modifier = modifier,
    ) {
        item {
            Text(
                text = stringResource(commonR.string.aa_set_favorites),
                style = HATextStyle.Body,
                textAlign = TextAlign.Start,
                modifier = Modifier.padding(horizontal = HADimens.SPACE4).padding(bottom = HADimens.SPACE4),
            )
        }

        if (isLoading) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = HADimens.SPACE4),
                    contentAlignment = Alignment.Center,
                ) {
                    HALoading()
                }
            }
        } else {
            if (servers.size > 1) {
                item {
                    ServerSelector(
                        servers = servers,
                        selectedServerId = selectedServerId,
                        onServerSelected = onServerSelected,
                    )
                }
            }

            item {
                EntityPicker(
                    displayState = availableEntities,
                    selectedEntityId = null,
                    onSelectionChanged = { entityId -> entityId?.let(onAddFavorite) },
                    addButtonText = stringResource(commonR.string.add_favorite),
                    modifier = Modifier.padding(horizontal = HADimens.SPACE4).padding(bottom = HADimens.SPACE4),
                )
            }

            items(items = favorites, key = { it.favorite }) { item ->
                ReorderableItem(state = reorderState, key = item.favorite) { isDragging ->
                    FavoriteRow(
                        entity = item.entity,
                        isDragging = isDragging,
                        onRemove = { onRemoveFavorite(item.entity.entityId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerSelector(
    servers: List<HADropdownItem<Int>>,
    selectedServerId: Int,
    onServerSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    HADropdownMenu(
        items = servers,
        selectedKey = selectedServerId,
        onItemSelected = onServerSelected,
        label = stringResource(commonR.string.server_select),
        modifier = modifier
            .padding(horizontal = HADimens.SPACE4)
            .padding(bottom = HADimens.SPACE4)
            .widthIn(max = MaxButtonWidth)
            .fillMaxWidth(),
    )
}

@Composable
private fun ReorderableCollectionItemScope.FavoriteRow(
    entity: EntityDisplayWithContext,
    isDragging: Boolean,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = LocalHAColorScheme.current
    val elevation by animateDpAsState(targetValue = if (isDragging) HADimens.SPACE2 else HADimens.SPACE0)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
        modifier = modifier
            .shadow(elevation)
            .background(colorScheme.colorSurfaceDefault)
            .fillMaxWidth()
            .heightIn(min = HADimens.SPACE18)
            .longPressDraggableHandle()
            .padding(horizontal = HADimens.SPACE4),
    ) {
        Image(
            imageVector = entity.icon.rememberImageVector(),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colorScheme.colorTextSecondary),
            modifier = Modifier.size(HADimens.SPACE6),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entity.name,
                style = HATextStyle.Body,
                color = colorScheme.colorTextPrimary,
                textAlign = TextAlign.Start,
            )
            Text(
                text = entity.subtitle() ?: entity.entityId,
                style = HATextStyle.BodyMedium,
                textAlign = TextAlign.Start,
            )
        }
        HAIconButton(
            icon = Mdi.Close.rememberImageVector(),
            onClick = onRemove,
            contentDescription = stringResource(commonR.string.delete),
            variant = ButtonVariant.NEUTRAL,
        )
        Image(
            imageVector = Mdi.DragHorizontalVariant.rememberImageVector(),
            contentDescription = stringResource(commonR.string.hold_to_reorder),
            colorFilter = ColorFilter.tint(colorScheme.colorTextSecondary),
            modifier = Modifier.size(HADimens.SPACE6),
        )
    }
}

@Preview
@Composable
private fun AndroidAutoFavoritesContentPreview() {
    val entity = EntityDisplayWithContext(
        item = EntityDisplayWithoutContext(entityId = "light.kitchen", name = "Kitchen light", icon = Mdi.Lightbulb),
        areaName = "Kitchen",
    )
    HAThemeForPreview {
        AndroidAutoFavoritesContent(
            isLoading = false,
            servers = listOf(HADropdownItem(key = 1, label = "Home"), HADropdownItem(key = 2, label = "Office")),
            selectedServerId = 1,
            availableEntities = EntityDisplayState.Loaded(emptyList()),
            favorites = listOf(FavoriteItem(AutoFavorite(serverId = 1, entityId = entity.entityId), entity)),
            onServerSelected = {},
            onAddFavorite = {},
            onRemoveFavorite = {},
            onMoveFavorite = { _, _ -> },
        )
    }
}

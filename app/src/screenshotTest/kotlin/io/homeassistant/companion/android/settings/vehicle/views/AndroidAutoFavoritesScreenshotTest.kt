package io.homeassistant.companion.android.settings.vehicle.views

import androidx.compose.runtime.Composable
import com.android.tools.screenshot.PreviewTest
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.MdiIcon
import io.github.timoptr.mdiicons.generated.Lightbulb
import io.github.timoptr.mdiicons.generated.Lock
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.prefs.AutoFavorite
import io.homeassistant.companion.android.settings.vehicle.FavoriteItem
import io.homeassistant.companion.android.util.compose.HAPreviews

class AndroidAutoFavoritesScreenshotTest {

    @PreviewTest
    @HAPreviews
    @Composable
    fun `AndroidAutoFavorites loading`() {
        Content(isLoading = true)
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `AndroidAutoFavorites with favorites`() {
        Content(
            servers = listOf(HADropdownItem(key = 1, label = "Home"), HADropdownItem(key = 2, label = "Office")),
            favorites = listOf(
                favorite(
                    entityId = "light.kitchen",
                    name = "Ceiling light",
                    icon = Mdi.Lightbulb,
                    areaName = "Kitchen",
                ),
                favorite(
                    entityId = "lock.front_door",
                    name = "Front door",
                    icon = Mdi.Lock,
                    areaName = null,
                ),
            ),
        )
    }

    @Composable
    private fun Content(
        isLoading: Boolean = false,
        servers: List<HADropdownItem<Int>> = emptyList(),
        favorites: List<FavoriteItem> = emptyList(),
    ) {
        HAThemeForPreview {
            AndroidAutoFavoritesContent(
                isLoading = isLoading,
                servers = servers,
                selectedServerId = 1,
                availableEntities = EntityDisplayState.Loaded(emptyList()),
                favorites = favorites,
                onServerSelected = {},
                onAddFavorite = {},
                onRemoveFavorite = {},
                onMoveFavorite = { _, _ -> },
            )
        }
    }

    private fun favorite(entityId: String, name: String, icon: MdiIcon, areaName: String?) = FavoriteItem(
        favorite = AutoFavorite(serverId = 1, entityId = entityId),
        entity = EntityDisplayWithContext(
            item = EntityDisplayWithoutContext(entityId = entityId, name = name, icon = icon),
            areaName = areaName,
        ),
    )
}

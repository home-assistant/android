package io.homeassistant.companion.android.widgets.grid.config

import androidx.compose.runtime.Stable
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.widgets.configure.WidgetConfigureState
import io.homeassistant.companion.android.widgets.configure.defaultWidgetBackgroundType
import io.homeassistant.companion.android.widgets.configure.dynamicColorAvailable

@Stable
internal data class GridWidgetConfigureState(
    override val selectedServerId: Int = ServerManager.SERVER_ID_ACTIVE,
    override val serversDropdownItems: List<HADropdownItem<Int>> = emptyList(),
    val entityDisplayState: EntityDisplayState<EntityDisplayWithContext> = EntityDisplayState.Loading,
    val label: String = "",
    val items: List<GridItem> = emptyList(),
    val selectedBackgroundType: WidgetBackgroundType = defaultWidgetBackgroundType(),
    val textColorHex: String? = null,
    val dynamicColorAvailable: Boolean = dynamicColorAvailable(),
    override val isUpdateWidget: Boolean = false,
) : WidgetConfigureState<GridWidgetConfigureState> {
    /** Looks up a display item by [entityId] once entities have finished loading. */
    fun entity(entityId: String): EntityDisplay? = (entityDisplayState as? EntityDisplayState.Loaded)?.entity(entityId)

    override val isActionEnabled: Boolean = items.isNotEmpty() &&
        (entityDisplayState as? EntityDisplayState.Loaded)?.let { loaded ->
            items.all { loaded.entity(it.entityId) != null }
        } == true

    override fun withServersDropdownItems(items: List<HADropdownItem<Int>>) = copy(serversDropdownItems = items)

    override fun withSelectedServerId(serverId: Int) = copy(selectedServerId = serverId)

    override fun withBackgroundType(backgroundType: WidgetBackgroundType) =
        copy(selectedBackgroundType = backgroundType)

    /** Resets the state that only makes sense for the previously selected server. */
    override fun changeServer(serverId: Int): GridWidgetConfigureState = copy(
        selectedServerId = serverId,
        items = emptyList(),
        entityDisplayState = EntityDisplayState.Loading,
    )
}

package io.homeassistant.companion.android.widgets.camera

import androidx.compose.runtime.Stable
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import io.homeassistant.companion.android.widgets.configure.WidgetConfigureState

@Stable
internal data class CameraWidgetConfigureState(
    override val selectedServerId: Int = ServerManager.SERVER_ID_ACTIVE,
    override val serversDropdownItems: List<HADropdownItem<Int>> = emptyList(),
    val entityDisplayState: EntityDisplayState<EntityDisplayWithContext> = EntityDisplayState.Loading,
    val selectedEntityId: String? = null,
    val selectedTapAction: WidgetTapAction = WidgetTapAction.REFRESH,
    override val isUpdateWidget: Boolean = false,
) : WidgetConfigureState<CameraWidgetConfigureState> {
    val selectedEntity: EntityDisplay? = selectedEntityId
        ?.let { (entityDisplayState as? EntityDisplayState.Loaded<*>)?.entity(it) }

    val showConfiguration = selectedEntityId != null

    override val isActionEnabled = selectedEntity != null

    override fun withServersDropdownItems(items: List<HADropdownItem<Int>>) = copy(serversDropdownItems = items)

    override fun withSelectedServerId(serverId: Int) = copy(selectedServerId = serverId)

    // Not used in this widget but still required by the interface
    override fun withBackgroundType(backgroundType: WidgetBackgroundType) = this

    /** Resets the state that only makes sense for the previously selected server. */
    override fun changeServer(serverId: Int): CameraWidgetConfigureState = copy(
        selectedServerId = serverId,
        selectedEntityId = null,
        entityDisplayState = EntityDisplayState.Loading,
    )
}

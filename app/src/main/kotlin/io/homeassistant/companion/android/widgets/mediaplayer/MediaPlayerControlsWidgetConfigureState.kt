package io.homeassistant.companion.android.widgets.mediaplayer

import androidx.compose.runtime.Stable
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.widgets.configure.WidgetConfigureState
import io.homeassistant.companion.android.widgets.configure.defaultWidgetBackgroundType
import io.homeassistant.companion.android.widgets.configure.dynamicColorAvailable

/**
 * Complete UI state for the Media Player Controls widget configuration screen.
 *
 * [availableEntities] are the media players that can still be added (the picker options, already
 * filtered to exclude the selection) and [selectedEntities] are the chosen players with their
 * resolved display information. Both are precomputed here so the UI never filters or resolves
 * names itself. Until the entities are loaded (or when they fail to load) the selection cannot be
 * resolved, so it is exposed as [unresolvedSelectedEntityIds] instead of being hidden.
 */
@Stable
internal data class MediaPlayerControlsWidgetConfigureState(
    override val selectedServerId: Int = ServerManager.SERVER_ID_ACTIVE,
    override val serversDropdownItems: List<HADropdownItem<Int>> = emptyList(),
    val selectedEntityIds: List<String> = emptyList(),
    val entityDisplayState: EntityDisplayState<EntityDisplayWithContext> = EntityDisplayState.Loading,
    val label: String = "",
    val showVolume: Boolean = true,
    val showSkip: Boolean = true,
    val showSeek: Boolean = true,
    val showSource: Boolean = true,
    val selectedBackgroundType: WidgetBackgroundType = defaultWidgetBackgroundType(),
    val dynamicColorAvailable: Boolean = dynamicColorAvailable(),
    override val isUpdateWidget: Boolean = false,
) : WidgetConfigureState<MediaPlayerControlsWidgetConfigureState> {
    val showConfiguration = selectedEntityIds.isNotEmpty()

    val selectedEntities = (entityDisplayState as? EntityDisplayState.Loaded)?.let { state ->
        selectedEntityIds.mapNotNull { state.entity(it) }
    } ?: emptyList()

    /**
     * The selected ids that cannot be resolved because the entities are still loading or failed to
     * load. Empty once the entities are loaded, where ids missing from the server are stale and dropped.
     */
    val unresolvedSelectedEntityIds = if (entityDisplayState is EntityDisplayState.Loaded) {
        emptyList()
    } else {
        selectedEntityIds
    }

    val isEntityLoadingError = entityDisplayState is EntityDisplayState.Error

    val availableEntities = if (entityDisplayState is EntityDisplayState.Loaded) {
        entityDisplayState.copy(entitiesById = entityDisplayState.entitiesById - selectedEntityIds.toSet())
    } else {
        entityDisplayState
    }

    override val isActionEnabled = selectedEntities.isNotEmpty()

    override fun withServersDropdownItems(items: List<HADropdownItem<Int>>) = copy(serversDropdownItems = items)

    override fun withSelectedServerId(serverId: Int) = copy(selectedServerId = serverId)

    override fun withBackgroundType(backgroundType: WidgetBackgroundType) =
        copy(selectedBackgroundType = backgroundType)

    override fun changeServer(serverId: Int): MediaPlayerControlsWidgetConfigureState = copy(
        selectedServerId = serverId,
        selectedEntityIds = emptyList(),
        entityDisplayState = EntityDisplayState.Loading,
    )
}

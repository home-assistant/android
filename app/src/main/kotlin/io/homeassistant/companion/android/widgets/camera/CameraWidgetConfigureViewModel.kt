package io.homeassistant.companion.android.widgets.camera

import android.content.Context
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.CAMERA_DOMAIN
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.IMAGE_DOMAIN
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.widget.CameraWidgetDao
import io.homeassistant.companion.android.database.widget.CameraWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import io.homeassistant.companion.android.widgets.configure.BaseEntityWidgetConfigureViewModel
import timber.log.Timber

@HiltViewModel(assistedFactory = CameraWidgetConfigureViewModel.Factory::class)
internal class CameraWidgetConfigureViewModel @AssistedInject constructor(
    cameraWidgetDao: CameraWidgetDao,
    serverManager: ServerManager,
    entitiesForDisplayManager: EntitiesForDisplayManager,
    @Assisted widgetId: Int,
    @Assisted preselectedEntityId: String?,
) : BaseEntityWidgetConfigureViewModel<CameraWidgetConfigureState, CameraWidgetEntity>(
    serverManager = serverManager,
    widgetId = widgetId,
    dao = cameraWidgetDao,
    entitiesForDisplayManager = entitiesForDisplayManager,
    initialState = CameraWidgetConfigureState(
        selectedEntityId = preselectedEntityId,
    ),
    entityFilter = EntityFilter(domains = setOf(CAMERA_DOMAIN, IMAGE_DOMAIN)),
) {

    fun onEntitySelected(entityId: String?) {
        updateState { it.copy(selectedEntityId = entityId) }
    }

    fun onTapActionSelected(action: WidgetTapAction) {
        updateState { it.copy(selectedTapAction = action) }
    }

    override val widgetProviderClass: Class<*> = CameraWidget::class.java

    override fun withEntityDisplayState(
        state: CameraWidgetConfigureState,
        displayState: EntityDisplayState<EntityDisplayWithContext>,
    ) = state.copy(entityDisplayState = displayState)

    override fun restoreState(state: CameraWidgetConfigureState, widget: CameraWidgetEntity) = state.copy(
        selectedServerId = widget.serverId,
        selectedEntityId = widget.entityId,
        selectedTapAction = widget.tapAction,
        isUpdateWidget = true,
    )

    override suspend fun buildPendingEntity(context: Context): CameraWidgetEntity? {
        val current = currentState()
        // The entity must still exist on a known server, and the configuration must be complete.
        val entity = current.selectedEntity?.takeIf {
            current.isActionEnabled && serverManager.getServer(current.selectedServerId) != null
        }

        return if (entity == null) {
            Timber.e("Cannot build the widget, the current configuration is invalid")
            null
        } else {
            CameraWidgetEntity(
                id = widgetId,
                serverId = current.selectedServerId,
                entityId = entity.entityId,
                tapAction = current.selectedTapAction,
            )
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(widgetId: Int, preselectedEntityId: String?): CameraWidgetConfigureViewModel
    }
}

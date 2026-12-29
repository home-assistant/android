package io.homeassistant.companion.android.widgets.grid.config

import android.annotation.SuppressLint
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.widget.GridWidgetDao
import io.homeassistant.companion.android.database.widget.GridWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.widgets.configure.BaseEntityWidgetConfigureViewModel
import io.homeassistant.companion.android.widgets.configure.WidgetTextColor
import io.homeassistant.companion.android.widgets.grid.GridGlanceAppWidget
import io.homeassistant.companion.android.widgets.grid.GridWidget
import io.homeassistant.companion.android.widgets.grid.asDbEntity
import kotlinx.coroutines.launch
import timber.log.Timber

@HiltViewModel(assistedFactory = GridConfigurationViewModel.Factory::class)
internal class GridConfigurationViewModel @AssistedInject constructor(
    gridWidgetDao: GridWidgetDao,
    serverManager: ServerManager,
    entitiesForDisplayManager: EntitiesForDisplayManager,
    @Assisted widgetId: Int,
) : BaseEntityWidgetConfigureViewModel<GridWidgetConfigureState, GridWidgetEntity>(
    serverManager = serverManager,
    widgetId = widgetId,
    dao = gridWidgetDao,
    entitiesForDisplayManager = entitiesForDisplayManager,
    initialState = GridWidgetConfigureState(),
) {
    override val widgetProviderClass: Class<*> = GridWidget::class.java

    // Assigns unique IDs so duplicate entities keep distinct Compose keys during reordering.
    private var nextItemId = 0

    fun onLabelChanged(label: String) {
        updateState { it.copy(label = label) }
    }

    fun onTextColorSelected(colorHex: String) {
        updateState { it.copy(textColorHex = colorHex) }
    }

    fun onItemAdded(entityId: String) {
        val entity = currentState().entity(entityId)
        if (entity == null) {
            Timber.w("Cannot add item, entity $entityId not found")
            return
        }
        updateState { state ->
            if (state.items.any { it.entityId == entityId }) {
                Timber.w("Cannot add item, entity $entityId is already in the grid")
                return@updateState state
            }
            state.copy(items = state.items + entity.asGridItem(id = nextItemId++))
        }
    }

    fun onItemEdited(selectedIndex: Int, entityId: String) {
        val entity = currentState().entity(entityId)
        if (entity == null) {
            Timber.w("Cannot edit item, entity $entityId not found")
            return
        }
        updateState { state ->
            if (selectedIndex !in state.items.indices) return@updateState state
            if (state.items.indices.any { index ->
                    index != selectedIndex && state.items[index].entityId == entityId
                }
            ) {
                Timber.w("Cannot edit item, entity $entityId is already in the grid")
                return@updateState state
            }
            state.copy(
                items = state.items.mapIndexed { index, item ->
                    if (index == selectedIndex) entity.asGridItem(id = item.id) else item
                },
            )
        }
    }

    fun onItemMoved(fromIndex: Int, toIndex: Int) {
        updateState { state ->
            if (fromIndex !in state.items.indices || toIndex !in state.items.indices || fromIndex == toIndex) {
                return@updateState state
            }
            val updatedItems = state.items.toMutableList()
            updatedItems.add(toIndex, updatedItems.removeAt(fromIndex))
            state.copy(items = updatedItems)
        }
    }

    fun onItemDeleted(selectedIndex: Int) {
        updateState { state ->
            if (selectedIndex !in state.items.indices) return@updateState state
            state.copy(items = state.items.filterIndexed { index, _ -> index != selectedIndex })
        }
    }

    override fun withEntityDisplayState(
        state: GridWidgetConfigureState,
        displayState: EntityDisplayState<EntityDisplayWithContext>,
    ) = state.copy(entityDisplayState = displayState)

    override fun restoreState(state: GridWidgetConfigureState, widget: GridWidgetEntity) = state.copy(
        selectedServerId = widget.serverId,
        label = widget.label.orEmpty(),
        selectedBackgroundType = widget.backgroundType,
        textColorHex = widget.textColor,
        items = widget.items.map { item ->
            GridItem(
                label = item.label,
                icon = item.iconName,
                entityId = item.entityId,
                id = nextItemId++,
            )
        },
        isUpdateWidget = true,
    )

    override suspend fun buildPendingEntity(context: Context): GridWidgetEntity? {
        val current = currentState()
        val isValid = current.isActionEnabled && serverManager.getServer(current.selectedServerId) != null

        return if (!isValid) {
            Timber.e("Cannot build the widget, the current configuration is invalid")
            null
        } else {
            GridWidgetEntity(
                id = widgetId,
                serverId = current.selectedServerId,
                label = current.label.ifBlank { null },
                items = current.items.map { it.asDbEntity(widgetId) },
                backgroundType = current.selectedBackgroundType,
                textColor = if (current.selectedBackgroundType == WidgetBackgroundType.TRANSPARENT) {
                    WidgetTextColor.fromHex(context, current.textColorHex).resolve(context)
                } else {
                    null
                },
            )
        }
    }

    // Grid widgets are Glance widgets, so pin and update go through the Glance APIs.
    @SuppressLint("NewApi") // Guarded by requestWidgetCreation before this is reached.
    override suspend fun requestPin(context: Context, widget: GridWidgetEntity): Boolean {
        return GlanceAppWidgetManager(context).requestPinGlanceAppWidget(
            receiver = GridWidget::class.java,
            successCallback = widgetCreatedBroadcast(context, widget),
        )
    }

    override fun updateWidget(context: Context) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            val glanceId = GlanceAppWidgetManager(appContext).getGlanceIdBy(widgetId)
            GridGlanceAppWidget().update(appContext, glanceId)
        }
    }

    private fun EntityDisplay.asGridItem(id: Int) = GridItem(
        entityId = entityId,
        label = name,
        icon = icon.name,
        id = id,
    )

    @AssistedFactory
    interface Factory {
        fun create(widgetId: Int): GridConfigurationViewModel
    }
}

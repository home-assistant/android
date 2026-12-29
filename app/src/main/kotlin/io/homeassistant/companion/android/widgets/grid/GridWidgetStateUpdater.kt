package io.homeassistant.companion.android.widgets.grid

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.data.integration.EntityChange
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.friendlyState
import io.homeassistant.companion.android.common.data.integration.isActive
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.widget.GridWidgetDao
import io.homeassistant.companion.android.database.widget.GridWidgetEntity
import javax.inject.Inject
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import timber.log.Timber

internal class GridWidgetStateUpdater @Inject constructor(
    private val gridWidgetDao: GridWidgetDao,
    private val serverManager: ServerManager,
    @param:ApplicationContext private val context: Context,
) {
    fun stateFlow(widgetId: Int): Flow<GridWidgetState> = gridWidgetDao.getFlow(widgetId)
        .withEntityState()
        .distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun Flow<GridWidgetEntity>.withEntityState(): Flow<GridStateWithData> = transformLatest { widgetEntity ->
        // Use transformLatest to cancel previous entity fetches if widgetEntity changes quickly
        var currentUiState = widgetEntity.toUiState()
        emit(currentUiState)

        val entityIds = widgetEntity.items.map(GridWidgetEntity.Item::entityId)
        val entityUpdates = getAndObserveEntities(widgetEntity.serverId, entityIds)

        entityUpdates.collect { change ->
            val updatedItems = when (change) {
                is EntityChange.StateChanged -> {
                    val newState = change.entity.friendlyState(context, appendUnitOfMeasurement = true)
                    val newIsActive = change.entity.isActive()
                    currentUiState.items.map { item ->
                        if (item.id == change.entity.entityId) {
                            item.copy(state = newState, isActive = newIsActive)
                        } else {
                            item
                        }
                    }
                }
                is EntityChange.Removed -> {
                    currentUiState.items.map { item ->
                        if (item.id == change.entityId) {
                            item.copy(state = null, isActive = false)
                        } else {
                            item
                        }
                    }
                }
            }.toImmutableList()

            if (updatedItems != currentUiState.items) {
                currentUiState = currentUiState.copy(items = updatedItems)
                emit(currentUiState)
            }
        }
    }

    private fun getAndObserveEntities(serverId: Int, entityIds: List<String>): Flow<EntityChange> = flow {
        if (entityIds.isEmpty()) return@flow

        val entityFilter = EntityFilter(entityIds = entityIds.toSet())
        val currentEntities = flow {
            val entities = try {
                serverManager.integrationRepository(serverId)
                    .getEntities(entityFilter)
                    .orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Unable to fetch initial grid widget states for serverId=$serverId")
                emptyList()
            }
            emitAll(entities.asFlow().map(EntityChange::StateChanged))
        }
        val entityUpdateFlow = serverManager.integrationRepository(serverId)
            .getEntityChanges(entityFilter)

        emitAll(entityUpdateFlow.onStart { emitAll(currentEntities) })
    }
}

private fun GridWidgetEntity.toUiState() = GridStateWithData(
    serverId = serverId,
    label = label,
    items = items.map(GridWidgetEntity.Item::toUiState).toImmutableList(),
    backgroundType = backgroundType,
    textColor = textColor,
)

private fun GridWidgetEntity.Item.toUiState() = GridButtonData(
    id = entityId,
    label = label,
    icon = iconName,
)

package io.homeassistant.companion.android.widgets.grid

import android.content.Context
import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.EntityChange
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.widget.GridWidgetDao
import io.homeassistant.companion.android.database.widget.GridWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GridWidgetStateUpdaterTest {

    private val dao = mockk<GridWidgetDao>()
    private val serverManager = mockk<ServerManager>()
    private val integrationRepository = mockk<IntegrationRepository>()
    private val context = mockk<Context>(relaxed = true)
    private val updater = GridWidgetStateUpdater(dao, serverManager, context)

    @Test
    fun `Given widget in DAO when subscribing to stateFlow then emits initial state`() = runTest {
        val widgetId = 42
        val serverId = 1
        val item1 = GridWidgetEntity.Item(1, "switch.test", "Switch", "mdi:switch")
        val entity = GridWidgetEntity(
            id = widgetId,
            serverId = serverId,
            label = "Label",
            items = listOf(item1),
            backgroundType = WidgetBackgroundType.TRANSPARENT,
            textColor = "#ffffffff",
        )

        coEvery { dao.getFlow(widgetId) } returns flowOf(entity)
        coEvery { serverManager.integrationRepository(serverId) } returns integrationRepository
        coEvery {
            integrationRepository.getEntities(EntityFilter(entityIds = setOf("switch.test")))
        } returns emptyList()
        coEvery {
            integrationRepository.getEntityChanges(EntityFilter(entityIds = setOf("switch.test")))
        } returns emptyFlow()

        updater.stateFlow(widgetId).test {
            val state = awaitItem() as GridStateWithData
            assertEquals("Label", state.label)
            assertEquals(WidgetBackgroundType.TRANSPARENT, state.backgroundType)
            assertEquals("#ffffffff", state.textColor)
            assertEquals(1, state.items.size)
            assertEquals("switch.test", state.items[0].id)
            assertEquals("Switch", state.items[0].label)
            awaitComplete()
        }
    }

    @Test
    fun `Given widget in DAO with entity updates when subscribing to stateFlow then emits updated state`() = runTest {
        val widgetId = 42
        val serverId = 1
        val item1 = GridWidgetEntity.Item(1, "switch.test", "Switch", "mdi:switch")
        val entity = GridWidgetEntity(widgetId, serverId, "Label", listOf(item1))

        coEvery { dao.getFlow(widgetId) } returns flowOf(entity)
        coEvery { serverManager.integrationRepository(serverId) } returns integrationRepository
        coEvery {
            integrationRepository.getEntities(EntityFilter(entityIds = setOf("switch.test")))
        } returns emptyList()

        val updatedEntity = Entity(
            entityId = "switch.test",
            state = "on",
            attributes = mapOf<String, Any>(),
            lastChanged = LocalDateTime.now(),
            lastUpdated = LocalDateTime.now(),
        )

        coEvery {
            integrationRepository.getEntityChanges(EntityFilter(entityIds = setOf("switch.test")))
        } returns flowOf(EntityChange.StateChanged(updatedEntity))

        updater.stateFlow(widgetId).test {
            awaitItem() // Ignore initial

            val updatedState = awaitItem() as GridStateWithData
            assertEquals("switch.test", updatedState.items[0].id)
            assertEquals("Switch", updatedState.items[0].label)
            assertTrue(updatedState.items[0].isActive)
            awaitComplete()
        }
    }

    @Test
    fun `Given unchanged or removed entity updates when observing stateFlow then duplicates are skipped and removals clear state`() = runTest {
        val widgetId = 42
        val serverId = 1
        val item1 = GridWidgetEntity.Item(1, "switch.test", "Switch", "mdi:switch")
        val item2 = GridWidgetEntity.Item(1, "switch.test", "Switch Copy", "mdi:switch")
        val entity = GridWidgetEntity(widgetId, serverId, "Label", listOf(item1, item2))
        val onEntity = createEntity("switch.test", "on")
        val unrelatedEntity = createEntity("light.other", "on")

        coEvery { dao.getFlow(widgetId) } returns flowOf(entity)
        coEvery { serverManager.integrationRepository(serverId) } returns integrationRepository
        coEvery {
            integrationRepository.getEntities(EntityFilter(entityIds = setOf("switch.test")))
        } returns listOf(onEntity)
        coEvery {
            integrationRepository.getEntityChanges(EntityFilter(entityIds = setOf("switch.test")))
        } returns flowOf(
            EntityChange.StateChanged(onEntity),
            EntityChange.StateChanged(unrelatedEntity),
            EntityChange.Removed("switch.test"),
        )

        updater.stateFlow(widgetId).test {
            awaitItem() // Initial state before getEntities result

            val updatedState = awaitItem() as GridStateWithData
            assertTrue(updatedState.items.all { it.id == "switch.test" && it.isActive })

            val clearedState = awaitItem() as GridStateWithData
            assertTrue(clearedState.items.all { it.id == "switch.test" && it.state == null && !it.isActive })
            awaitComplete()
        }

        coVerify(exactly = 1) {
            integrationRepository.getEntities(EntityFilter(entityIds = setOf("switch.test")))
        }
        coVerify(exactly = 1) {
            integrationRepository.getEntityChanges(EntityFilter(entityIds = setOf("switch.test")))
        }
    }

    @Test
    fun `Given widget entity updated multiple times when observing stateFlow then previous collection is cancelled`() = runTest {
        val widgetId = 42
        val serverId = 1
        val firstWidget = GridWidgetEntity(
            widgetId,
            serverId,
            "First",
            listOf(GridWidgetEntity.Item(1, "switch.one", "One", "mdi:switch")),
        )
        val secondWidget = GridWidgetEntity(
            widgetId,
            serverId,
            "Second",
            listOf(GridWidgetEntity.Item(1, "switch.two", "Two", "mdi:switch")),
        )

        val widgetFlow = MutableSharedFlow<GridWidgetEntity>()
        val firstChanges = MutableSharedFlow<EntityChange>()
        val secondChanges = MutableSharedFlow<EntityChange>()
        var firstCancelled = false

        coEvery { dao.getFlow(widgetId) } returns widgetFlow
        coEvery { serverManager.integrationRepository(serverId) } returns integrationRepository
        coEvery { integrationRepository.getEntities(any()) } returns emptyList()
        coEvery {
            integrationRepository.getEntityChanges(EntityFilter(entityIds = setOf("switch.one")))
        } returns firstChanges.onCompletion { cause -> if (cause != null) firstCancelled = true }
        coEvery {
            integrationRepository.getEntityChanges(EntityFilter(entityIds = setOf("switch.two")))
        } returns secondChanges

        updater.stateFlow(widgetId).test {
            widgetFlow.emit(firstWidget)
            assertEquals("First", (awaitItem() as GridStateWithData).label)

            widgetFlow.emit(secondWidget)
            assertEquals("Second", (awaitItem() as GridStateWithData).label)
            assertTrue(firstCancelled)

            firstChanges.emit(EntityChange.StateChanged(createEntity("switch.one", "on")))
            expectNoEvents()

            secondChanges.emit(EntityChange.StateChanged(createEntity("switch.two", "on")))
            val updated = awaitItem() as GridStateWithData
            assertEquals("switch.two", updated.items[0].id)
            assertTrue(updated.items[0].isActive)

            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 1) {
            integrationRepository.getEntities(EntityFilter(entityIds = setOf("switch.one")))
        }
        coVerify(exactly = 1) {
            integrationRepository.getEntities(EntityFilter(entityIds = setOf("switch.two")))
        }
        coVerify(exactly = 1) {
            integrationRepository.getEntityChanges(EntityFilter(entityIds = setOf("switch.one")))
        }
        coVerify(exactly = 1) {
            integrationRepository.getEntityChanges(EntityFilter(entityIds = setOf("switch.two")))
        }
    }

    @Test
    fun `Given snapshot fetch fails when observing stateFlow then recovers and still emits live updates`() = runTest {
        val widgetId = 42
        val serverId = 1
        val item1 = GridWidgetEntity.Item(1, "switch.test", "Switch", "mdi:switch")
        val entity = GridWidgetEntity(widgetId, serverId, "Label", listOf(item1))
        val failure = IllegalStateException("network error")
        val liveEntity = createEntity("switch.test", "on")

        coEvery { dao.getFlow(widgetId) } returns flowOf(entity)
        coEvery { serverManager.integrationRepository(serverId) } returns integrationRepository
        coEvery {
            integrationRepository.getEntities(EntityFilter(entityIds = setOf("switch.test")))
        } throws failure
        coEvery {
            integrationRepository.getEntityChanges(EntityFilter(entityIds = setOf("switch.test")))
        } returns flowOf(EntityChange.StateChanged(liveEntity))

        updater.stateFlow(widgetId).test {
            assertEquals("Label", (awaitItem() as GridStateWithData).label)

            val updated = awaitItem() as GridStateWithData
            assertEquals("switch.test", updated.items[0].id)
            assertTrue(updated.items[0].isActive)
            awaitComplete()
        }
    }

    @Test
    fun `Given widget with no items when observing stateFlow then no repository calls are made`() = runTest {
        val widgetId = 42
        val serverId = 1
        val entity = GridWidgetEntity(widgetId, serverId, "Empty", emptyList())

        coEvery { dao.getFlow(widgetId) } returns flowOf(entity)

        updater.stateFlow(widgetId).test {
            val state = awaitItem() as GridStateWithData
            assertEquals("Empty", state.label)
            assertTrue(state.items.isEmpty())
            awaitComplete()
        }

        coVerify(exactly = 0) { serverManager.integrationRepository(any()) }
    }

    private fun createEntity(entityId: String, state: String) = Entity(
        entityId = entityId,
        state = state,
        attributes = emptyMap(),
        lastChanged = LocalDateTime.now(),
        lastUpdated = LocalDateTime.now(),
    )
}

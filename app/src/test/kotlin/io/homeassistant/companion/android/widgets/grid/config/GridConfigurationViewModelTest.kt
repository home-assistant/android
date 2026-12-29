package io.homeassistant.companion.android.widgets.grid.config

import android.content.Context
import app.cash.turbine.test
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.CeilingFan
import io.github.timoptr.mdiicons.generated.CeilingLight
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.widget.GridWidgetDao
import io.homeassistant.companion.android.database.widget.GridWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class GridConfigurationViewModelTest {

    private val dao = mockk<GridWidgetDao>(relaxUnitFun = true)
    private val serverManager = mockk<ServerManager>()
    private val entitiesForDisplayManager = mockk<EntitiesForDisplayManager>()
    private val widgetContext = mockk<Context>(relaxed = true)

    private val widgetId = 42
    private val serverId = 1
    private val server = mockk<Server> {
        every { id } returns serverId
        every { friendlyName } returns "Home"
    }
    private val light = EntityDisplayWithContext(
        EntityDisplayWithoutContext(
            entityId = "light.living_room",
            name = "Living room light",
            icon = Mdi.CeilingLight,
        ),
    )
    private val fan = EntityDisplayWithContext(
        EntityDisplayWithoutContext(
            entityId = "fan.bedroom",
            name = "Bedroom fan",
            icon = Mdi.CeilingFan,
        ),
    )
    private val switch = EntityDisplayWithContext(
        EntityDisplayWithoutContext(
            entityId = "switch.kitchen",
            name = "Kitchen switch",
            icon = Mdi.CeilingLight,
        ),
    )

    @BeforeEach
    fun setUp() {
        every { serverManager.serversFlow } returns flowOf(listOf(server))
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.getServer() } returns server
        coEvery { serverManager.getServer(serverId) } returns server
        coEvery { dao.get(any()) } returns null
        every {
            entitiesForDisplayManager.snapshotInContext(any(), any())
        } returns flowOf(EntityDisplayState.Loaded(listOf(light, fan, switch)))
    }

    @Test
    fun `Given an existing widget when created then persisted configuration is restored with unique ids`() = runTest {
        coEvery { dao.get(widgetId) } returns GridWidgetEntity(
            id = widgetId,
            serverId = serverId,
            label = "My Grid",
            items = listOf(
                GridWidgetEntity.Item(widgetId, light.entityId, light.name, light.icon.name),
                GridWidgetEntity.Item(widgetId, light.entityId, light.name, light.icon.name),
            ),
            backgroundType = WidgetBackgroundType.TRANSPARENT,
            textColor = "#ffffffff",
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.isUpdateWidget)
        assertEquals(commonR.string.update_widget, state.actionButtonLabel)
        assertEquals(serverId, state.selectedServerId)
        assertEquals("My Grid", state.label)
        assertEquals(WidgetBackgroundType.TRANSPARENT, state.selectedBackgroundType)
        assertEquals("#ffffffff", state.textColorHex)
        assertEquals(2, state.items.size)
        assertEquals(2, state.items.map { it.id }.toSet().size)
        assertTrue(state.isActionEnabled)
    }

    @Test
    fun `Given no items when created then action button is disabled`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        assertTrue(viewModel.state.value.items.isEmpty())
        assertFalse(viewModel.state.value.isActionEnabled)
    }

    @Test
    fun `Given an entity already in the grid when added again then it is ignored`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onItemAdded(light.entityId)
        viewModel.onItemAdded(light.entityId)

        val items = viewModel.state.value.items
        assertEquals(1, items.size)
        assertEquals(listOf(light.entityId), items.map { it.entityId })
        assertTrue(viewModel.state.value.isActionEnabled)
    }

    @Test
    fun `Given an unknown entity when added or edited then items are unchanged`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onItemAdded("light.unknown")
        assertTrue(viewModel.state.value.items.isEmpty())

        viewModel.onItemAdded(light.entityId)
        val originalItems = viewModel.state.value.items
        viewModel.onItemEdited(0, "light.unknown")
        assertEquals(originalItems, viewModel.state.value.items)
    }

    @Test
    fun `Given multiple items when one is edited then unused entity updates while duplicate is ignored`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onItemAdded(light.entityId)
        viewModel.onItemAdded(fan.entityId)
        val firstId = viewModel.state.value.items[0].id
        val secondId = viewModel.state.value.items[1].id

        viewModel.onItemEdited(selectedIndex = 1, entityId = light.entityId)
        assertEquals(listOf(light.entityId, fan.entityId), viewModel.state.value.items.map { it.entityId })

        viewModel.onItemEdited(selectedIndex = 1, entityId = switch.entityId)

        val items = viewModel.state.value.items
        assertEquals(listOf(light.entityId, switch.entityId), items.map { it.entityId })
        assertEquals(firstId, items[0].id)
        assertEquals(secondId, items[1].id)
        assertEquals(switch.name, items[1].label)
        assertEquals(switch.icon.name, items[1].icon)
    }

    @Test
    fun `Given multiple items when moved then exact index is moved`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onItemAdded(light.entityId)
        viewModel.onItemAdded(fan.entityId)
        viewModel.onItemAdded(switch.entityId)
        val [first, second, third] = viewModel.state.value.items

        viewModel.onItemMoved(fromIndex = 2, toIndex = 0)
        assertEquals(listOf(third, first, second), viewModel.state.value.items)

        viewModel.onItemMoved(fromIndex = 0, toIndex = 0)
        assertEquals(listOf(third, first, second), viewModel.state.value.items)

        viewModel.onItemMoved(fromIndex = -1, toIndex = 1)
        viewModel.onItemMoved(fromIndex = 0, toIndex = 5)
        assertEquals(listOf(third, first, second), viewModel.state.value.items)
    }

    @Test
    fun `Given multiple items when one is deleted then only that index is removed`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onItemAdded(light.entityId)
        viewModel.onItemAdded(fan.entityId)
        viewModel.onItemAdded(switch.entityId)
        val [_, second, third] = viewModel.state.value.items

        viewModel.onItemDeleted(0)
        assertEquals(listOf(second, third), viewModel.state.value.items)

        viewModel.onItemDeleted(5)
        assertEquals(listOf(second, third), viewModel.state.value.items)
    }

    @Test
    fun `Given a server change when items were added then items are cleared and new server entities are loaded`() = runTest {
        val secondServerId = serverId + 1
        every {
            entitiesForDisplayManager.snapshotInContext(secondServerId, any())
        } returns flowOf(EntityDisplayState.Loaded(listOf(fan)))

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onItemAdded(light.entityId)

        viewModel.onServerSelected(secondServerId)

        assertEquals(secondServerId, viewModel.state.value.selectedServerId)
        assertTrue(viewModel.state.value.items.isEmpty())
        assertFalse(viewModel.state.value.isActionEnabled)

        advanceUntilIdle()
        val loaded = viewModel.state.value.entityDisplayState as EntityDisplayState.Loaded
        assertEquals(listOf(fan.entityId), loaded.entities.map { it.entityId })
    }

    @Test
    fun `Given valid configuration when saved then widget entity is persisted`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onLabelChanged("Home controls")
        viewModel.onItemAdded(light.entityId)
        viewModel.onItemAdded(fan.entityId)
        viewModel.onBackgroundTypeSelected(WidgetBackgroundType.DYNAMICCOLOR)

        assertTrue(viewModel.updateWidgetConfiguration(widgetContext))

        coVerify {
            dao.add(
                GridWidgetEntity(
                    id = widgetId,
                    serverId = serverId,
                    label = "Home controls",
                    items = listOf(
                        GridWidgetEntity.Item(widgetId, light.entityId, light.name, light.icon.name),
                        GridWidgetEntity.Item(widgetId, fan.entityId, fan.name, fan.icon.name),
                    ),
                    backgroundType = WidgetBackgroundType.DYNAMICCOLOR,
                    textColor = null,
                ),
            )
        }
    }

    @Test
    fun `Given blank label when saved then label is stored as null`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onLabelChanged("   ")
        viewModel.onItemAdded(light.entityId)

        assertTrue(viewModel.updateWidgetConfiguration(widgetContext))

        coVerify { dao.add(match { it.label == null }) }
    }

    @Test
    fun `Given empty items when saved then an error is emitted and nothing is persisted`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.errors.test {
            assertFalse(viewModel.updateWidgetConfiguration(widgetContext))
            assertEquals(commonR.string.widget_update_error, awaitItem())
        }
        coVerify(exactly = 0) { dao.add(any()) }
    }

    @Test
    fun `Given missing server when saved then an error is emitted and nothing is persisted`() = runTest {
        coEvery { serverManager.getServer(serverId) } returns null
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onItemAdded(light.entityId)

        viewModel.errors.test {
            assertFalse(viewModel.updateWidgetConfiguration(widgetContext))
            assertEquals(commonR.string.widget_update_error, awaitItem())
        }
        coVerify(exactly = 0) { dao.add(any()) }
    }

    @Test
    fun `Given restored item missing from server when saved then action is disabled and error is emitted`() = runTest {
        coEvery { dao.get(widgetId) } returns GridWidgetEntity(
            id = widgetId,
            serverId = serverId,
            label = "Old",
            items = listOf(
                GridWidgetEntity.Item(widgetId, "light.removed", "Removed", "mdi:lightbulb"),
            ),
        )
        val viewModel = createViewModel()
        advanceUntilIdle()

        assertFalse(viewModel.state.value.isActionEnabled)
        viewModel.errors.test {
            assertFalse(viewModel.updateWidgetConfiguration(widgetContext))
            assertEquals(commonR.string.widget_update_error, awaitItem())
        }
        coVerify(exactly = 0) { dao.add(any()) }
    }

    private fun createViewModel() = GridConfigurationViewModel(
        gridWidgetDao = dao,
        serverManager = serverManager,
        entitiesForDisplayManager = entitiesForDisplayManager,
        widgetId = widgetId,
    )
}

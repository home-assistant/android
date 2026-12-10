package io.homeassistant.companion.android.home

import android.app.Application
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.sensors.SensorRepository
import io.homeassistant.companion.android.database.wear.CameraTileDao
import io.homeassistant.companion.android.database.wear.FavoriteCachesDao
import io.homeassistant.companion.android.database.wear.FavoritesDao
import io.homeassistant.companion.android.database.wear.ThermostatTileDao
import io.homeassistant.companion.android.database.wear.TodoListTile
import io.homeassistant.companion.android.database.wear.TodoListTileDao
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(MainDispatcherJUnit5Extension::class)
class MainViewModelTest {

    private val entitiesForDisplayManager: EntitiesForDisplayManager = mockk()
    private val favoritesDao: FavoritesDao = mockk {
        every { getAllFavoritesFlow() } returns flowOf(emptyList())
    }
    private val favoriteCachesDao: FavoriteCachesDao = mockk {
        coEvery { getAll() } returns emptyList()
    }
    private val sensorRepository: SensorRepository = mockk {
        every { getAllFlow() } returns flowOf(emptyList())
    }
    private val cameraTileDao: CameraTileDao = mockk {
        every { getAllFlow() } returns flowOf(emptyList())
    }
    private val thermostatTileDao: ThermostatTileDao = mockk {
        every { getAllFlow() } returns flowOf(emptyList())
    }

    private val todoListTileDao: TodoListTileDao = mockk {
        every { getAllFlow() } returns flowOf(emptyList())
    }

    private fun createViewModel() = MainViewModel(
        entitiesForDisplayManager = entitiesForDisplayManager,
        favoritesDao = favoritesDao,
        favoriteCachesDao = favoriteCachesDao,
        sensorRepository = sensorRepository,
        cameraTileDao = cameraTileDao,
        thermostatTileDao = thermostatTileDao,
        todoListTileDao = todoListTileDao,
        managers = emptySet(),
        application = mockk<Application>(relaxed = true),
    )

    private fun fakeItem(entityId: String) = EntityDisplayWithContext(
        EntityDisplayWithoutContext(entityId = entityId, name = entityId, icon = mockk()),
    )

    /** Makes the manager emit the given entities selected by the filter of the caller, as the real one does. */
    private fun givenServerEntities(vararg entityIds: String) {
        every { entitiesForDisplayManager.observeInContext(ServerManager.SERVER_ID_ACTIVE, any()) } answers {
            val filter = secondArg<EntityFilter>()
            val items = entityIds.filter { filter.matches(it) }.map { fakeItem(it) }
            flowOf(EntityDisplayState.Loaded(items))
        }
    }

    @Test
    fun `Given camera, climate and light entities when observing entities then camera and climate are only offered to the tiles`() = runTest {
        givenServerEntities("camera.door", "climate.living", "light.kitchen", "sensor.temperature")
        val viewModel = createViewModel()

        viewModel.observeEntities()

        val uiState = viewModel.mainViewUiState.value
        assertEquals(listOf("camera.door"), uiState.cameraItems.map { it.entityId })
        assertEquals(listOf("climate.living"), uiState.climateItems.map { it.entityId })
        assertEquals(setOf("light.kitchen"), uiState.displayItems.keys)
        assertEquals(setOf("light"), uiState.allDisplayItemsByDomain.keys)
    }

    @Test
    fun `Given a tile that was never configured when setting its list then it is created with that list`() = runTest {
        coEvery { todoListTileDao.get(7) } returns null
        coEvery { todoListTileDao.add(any()) } returns Unit
        val viewModel = createViewModel()

        viewModel.setTodoListTileEntity(7, "todo.shopping")
        advanceUntilIdle()

        coVerify { todoListTileDao.add(TodoListTile(id = 7, entityId = "todo.shopping")) }
    }

    @Test
    fun `Given a configured tile when setting its list then the refresh interval is kept`() = runTest {
        coEvery { todoListTileDao.get(7) } returns TodoListTile(id = 7, entityId = "todo.old", refreshInterval = 60L)
        coEvery { todoListTileDao.add(any()) } returns Unit
        val viewModel = createViewModel()

        viewModel.setTodoListTileEntity(7, "todo.shopping")
        advanceUntilIdle()

        coVerify { todoListTileDao.add(TodoListTile(id = 7, entityId = "todo.shopping", refreshInterval = 60L)) }
    }

    @Test
    fun `Given a configured tile when setting its refresh interval then the list is kept`() = runTest {
        coEvery { todoListTileDao.get(7) } returns TodoListTile(id = 7, entityId = "todo.shopping", refreshInterval = 60L)
        coEvery { todoListTileDao.add(any()) } returns Unit
        val viewModel = createViewModel()

        viewModel.setTodoListTileRefreshInterval(7, 600L)
        advanceUntilIdle()

        coVerify { todoListTileDao.add(TodoListTile(id = 7, entityId = "todo.shopping", refreshInterval = 600L)) }
    }

    @Test
    fun `Given a tile when saving its list then the tile is told only once the list is stored`() = runTest {
        val steps = mutableListOf<String>()
        coEvery { todoListTileDao.get(7) } returns null
        coEvery { todoListTileDao.add(any()) } coAnswers { steps += "stored" }
        val viewModel = createViewModel()

        viewModel.setTodoListTileEntity(7, "todo.shopping") { steps += "told" }
        advanceUntilIdle()

        assertEquals(listOf("stored", "told"), steps)
    }

    @Test
    fun `Given a configured tile when hiding its list name then the rest of the configuration is kept`() = runTest {
        coEvery { todoListTileDao.get(7) } returns TodoListTile(id = 7, entityId = "todo.shopping", refreshInterval = 60L)
        coEvery { todoListTileDao.add(any()) } returns Unit
        val viewModel = createViewModel()

        viewModel.setTodoListTileShowName(7, false)
        advanceUntilIdle()

        coVerify {
            todoListTileDao.add(
                TodoListTile(id = 7, entityId = "todo.shopping", refreshInterval = 60L, showListName = false),
            )
        }
    }
}

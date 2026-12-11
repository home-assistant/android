package io.homeassistant.companion.android.widgets.camera

import android.content.Context
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.CAMERA_DOMAIN
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.IMAGE_DOMAIN
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.widget.CameraWidgetDao
import io.homeassistant.companion.android.database.widget.CameraWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.LocalDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.extension.ExtendWith

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class CameraWidgetConfigureViewModelTest {

    private val dao = mockk<CameraWidgetDao>(relaxUnitFun = true)
    private val serverManager = mockk<ServerManager>()
    private val widgetContext = mockk<Context>(relaxed = true)
    private val entitiesForDisplayManager = mockk<EntitiesForDisplayManager>()

    private val widgetId = 42
    private val serverId = 1
    private val server = mockk<Server> {
        every { id } returns serverId
        every { friendlyName } returns "Home"
    }
    private val cameraEntity = createEntity("camera.front_door")
    private val imageEntity = createEntity("image.garden_snapshot")

    @BeforeEach
    fun setUp() {
        every { serverManager.serversFlow } returns flowOf(listOf(server))
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.getServer() } returns server
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { dao.get(any()) } returns null
        every { entitiesForDisplayManager.snapshotInContext(any(), any()) } returns flowOf(
            displayStateOf(
                cameraEntity.toDisplayItem("Front Door"),
                imageEntity.toDisplayItem("Garden Snapshot"),
            ),
        )
    }

    @Test
    fun `Given an existing widget when created then persisted configuration is restored`() = runTest {
        coEvery { dao.get(widgetId) } returns CameraWidgetEntity(
            id = widgetId,
            serverId = serverId,
            entityId = cameraEntity.entityId,
            tapAction = WidgetTapAction.OPEN,
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.isUpdateWidget)
        assertEquals(serverId, state.selectedServerId)
        assertEquals(cameraEntity.entityId, state.selectedEntityId)
        assertEquals(WidgetTapAction.OPEN, state.selectedTapAction)
        assertEquals(commonR.string.update_widget, state.actionButtonLabel)
        assertTrue(state.isActionEnabled)
    }

    @Test
    fun `Given a new widget when created then entities are filtered to camera and image domains`() = runTest {
        createViewModel()
        advanceUntilIdle()

        verify {
            entitiesForDisplayManager.snapshotInContext(
                serverId,
                EntityFilter(domains = setOf(CAMERA_DOMAIN, IMAGE_DOMAIN)),
            )
        }
    }

    @Test
    fun `Given a preselected entity when created then selection starts populated`() = runTest {
        val viewModel = createViewModel(preselectedEntityId = imageEntity.entityId)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(imageEntity.entityId, state.selectedEntityId)
        assertEquals(WidgetTapAction.REFRESH, state.selectedTapAction)
        assertFalse(state.isUpdateWidget)
        assertTrue(state.isActionEnabled)
    }

    @Test
    fun `Given valid selections when configuration is saved then widget data is persisted`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onEntitySelected(cameraEntity.entityId)
        viewModel.onTapActionSelected(WidgetTapAction.OPEN)
        advanceUntilIdle()

        assertTrue(viewModel.updateWidgetConfiguration(widgetContext))

        coVerify {
            dao.add(
                CameraWidgetEntity(
                    id = widgetId,
                    serverId = serverId,
                    entityId = cameraEntity.entityId,
                    tapAction = WidgetTapAction.OPEN,
                ),
            )
        }
    }

    @Test
    fun `Given no entity selected when configuration is saved then it fails without persisting`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        assertFalse(viewModel.state.value.isActionEnabled)
        assertFalse(viewModel.updateWidgetConfiguration(widgetContext))

        coVerify(exactly = 0) { dao.add(any()) }
    }

    @Test
    fun `Given an entity missing from the server when configuration is saved then it fails`() = runTest {
        val viewModel = createViewModel(preselectedEntityId = "camera.deleted")
        advanceUntilIdle()

        assertFalse(viewModel.state.value.isActionEnabled)
        assertFalse(viewModel.updateWidgetConfiguration(widgetContext))

        coVerify(exactly = 0) { dao.add(any()) }
    }

    @Test
    fun `Given a preselected entity while entities are loading or failed then action is disabled`() = runTest {
        every { entitiesForDisplayManager.snapshotInContext(any(), any()) } returns flowOf(EntityDisplayState.Loading)
        val loadingViewModel = createViewModel(preselectedEntityId = cameraEntity.entityId)
        advanceUntilIdle()

        assertFalse(loadingViewModel.state.value.isActionEnabled)

        every { entitiesForDisplayManager.snapshotInContext(any(), any()) } returns flowOf(EntityDisplayState.Error)
        val errorViewModel = createViewModel(preselectedEntityId = cameraEntity.entityId)
        advanceUntilIdle()

        assertFalse(errorViewModel.state.value.isActionEnabled)
    }

    @Test
    fun `Given a server change when an entity was selected then selection is cleared and entities reload`() = runTest {
        val newServerId = serverId + 1
        val viewModel = createViewModel(preselectedEntityId = cameraEntity.entityId)
        advanceUntilIdle()

        viewModel.onServerSelected(newServerId)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(newServerId, state.selectedServerId)
        assertNull(state.selectedEntityId)
        assertFalse(state.isActionEnabled)
        verify {
            entitiesForDisplayManager.snapshotInContext(
                newServerId,
                EntityFilter(domains = setOf(CAMERA_DOMAIN, IMAGE_DOMAIN)),
            )
        }
    }

    private fun createViewModel(preselectedEntityId: String? = null) = CameraWidgetConfigureViewModel(
        cameraWidgetDao = dao,
        serverManager = serverManager,
        entitiesForDisplayManager = entitiesForDisplayManager,
        widgetId = widgetId,
        preselectedEntityId = preselectedEntityId,
    )

    private fun createEntity(entityId: String) = Entity(
        entityId = entityId,
        state = "idle",
        attributes = emptyMap(),
        lastChanged = LocalDateTime.MIN,
        lastUpdated = LocalDateTime.MIN,
    )

    private fun displayStateOf(vararg items: EntityDisplayWithContext) = EntityDisplayState.Loaded(items.toList())

    private fun Entity.toDisplayItem(name: String) = EntityDisplayWithContext(EntityDisplayWithoutContext(this, name = name))
}

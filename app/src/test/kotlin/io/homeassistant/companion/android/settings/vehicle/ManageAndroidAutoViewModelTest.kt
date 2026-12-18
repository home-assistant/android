package io.homeassistant.companion.android.settings.vehicle

import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Lightbulb
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.prefs.AutoFavorite
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

private const val SERVER_ID = 1
private const val OTHER_SERVER_ID = 2

@OptIn(ExperimentalCoroutinesApi::class)
class ManageAndroidAutoViewModelTest {

    @RegisterExtension
    val mainDispatcherExtension = MainDispatcherJUnit5Extension()

    private val testDispatcher get() = mainDispatcherExtension.testDispatcher
    private val kitchen = entity("light.kitchen")
    private val bedroom = entity("light.bedroom")

    @Test
    fun `Given a favorite when getting available entities then it is left out`() = runTest(testDispatcher) {
        val viewModel = createViewModel(favorites = listOf(AutoFavorite(SERVER_ID, kitchen.entityId)))

        assertEquals(EntityDisplayState.Loaded(listOf(bedroom)), viewModel.getAvailableEntities(SERVER_ID))
    }

    @Test
    fun `Given a favorite of another server when getting available entities then it is kept`() = runTest(testDispatcher) {
        val viewModel = createViewModel(favorites = listOf(AutoFavorite(OTHER_SERVER_ID, kitchen.entityId)))

        assertEquals(EntityDisplayState.Loaded(listOf(kitchen, bedroom)), viewModel.getAvailableEntities(SERVER_ID))
    }

    @Test
    fun `Given entities failed to load when getting available entities then the error is returned`() = runTest(testDispatcher) {
        val viewModel = createViewModel(state = EntityDisplayState.Error)

        assertEquals(EntityDisplayState.Error, viewModel.getAvailableEntities(SERVER_ID))
    }

    private fun TestScope.createViewModel(
        favorites: List<AutoFavorite> = emptyList(),
        state: EntityDisplayState<EntityDisplayWithContext> = EntityDisplayState.Loaded(listOf(kitchen, bedroom)),
    ): ManageAndroidAutoViewModel {
        val server = mockk<Server> { every { id } returns SERVER_ID }
        val serverManager = mockk<ServerManager> {
            coEvery { servers() } returns listOf(server)
            coEvery { getServer(any<Int>()) } returns server
        }
        val entitiesForDisplayManager = mockk<EntitiesForDisplayManager> {
            every { snapshotInContext(any(), any()) } returns flowOf(state)
        }
        val prefsRepository = mockk<PrefsRepository> { coEvery { getAutoFavorites() } returns favorites }

        return ManageAndroidAutoViewModel(
            serverManager = serverManager,
            entitiesForDisplayManager = entitiesForDisplayManager,
            prefsRepository = prefsRepository,
            backgroundDispatcher = testDispatcher,
            application = mockk(),
        ).also { advanceUntilIdle() }
    }

    private fun entity(entityId: String) = EntityDisplayWithContext(
        item = EntityDisplayWithoutContext(entityId = entityId, name = entityId, icon = Mdi.Lightbulb),
    )
}

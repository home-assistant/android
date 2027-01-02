package io.homeassistant.companion.android.settings.vehicle

import androidx.compose.foundation.lazy.LazyListItemInfo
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
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
    fun `Given a favorite when refreshing then it is shown and left out of the available entities`() = runTest(testDispatcher) {
        val favorite = AutoFavorite(SERVER_ID, kitchen.entityId)
        val viewModel = createViewModel(favorites = listOf(favorite))

        viewModel.refreshFavorites(SERVER_ID)

        assertEquals(listOf(FavoriteItem(favorite, kitchen)), viewModel.favoriteItems)
        assertEquals(EntityDisplayState.Loaded(listOf(bedroom)), viewModel.availableEntities)
    }

    @Test
    fun `Given a favorite of another server when refreshing then it is not shown and kept available`() = runTest(testDispatcher) {
        val viewModel = createViewModel(favorites = listOf(AutoFavorite(OTHER_SERVER_ID, kitchen.entityId)))

        viewModel.refreshFavorites(SERVER_ID)

        assertEquals(emptyList<FavoriteItem>(), viewModel.favoriteItems)
        assertEquals(EntityDisplayState.Loaded(listOf(kitchen, bedroom)), viewModel.availableEntities)
    }

    @Test
    fun `Given a favorite of an entity not loaded when refreshing then it is not shown`() = runTest(testDispatcher) {
        val favorite = AutoFavorite(SERVER_ID, kitchen.entityId)
        val viewModel = createViewModel(
            favorites = listOf(AutoFavorite(SERVER_ID, "light.removed"), favorite),
        )

        viewModel.refreshFavorites(SERVER_ID)

        assertEquals(listOf(FavoriteItem(favorite, kitchen)), viewModel.favoriteItems)
    }

    @Test
    fun `Given entities failed to load when refreshing then the error is returned and no favorite is shown`() = runTest(testDispatcher) {
        val viewModel = createViewModel(
            favorites = listOf(AutoFavorite(SERVER_ID, kitchen.entityId)),
            state = EntityDisplayState.Error,
        )

        viewModel.refreshFavorites(SERVER_ID)

        assertEquals(emptyList<FavoriteItem>(), viewModel.favoriteItems)
        assertEquals(EntityDisplayState.Error, viewModel.availableEntities)
    }

    @Test
    fun `Given shown favorites when one is moved then the shown favorites are reordered right away`() = runTest(testDispatcher) {
        val first = AutoFavorite(SERVER_ID, kitchen.entityId)
        val second = AutoFavorite(SERVER_ID, bedroom.entityId)
        val viewModel = createViewModel(favorites = listOf(first, second))
        viewModel.refreshFavorites(SERVER_ID)

        viewModel.onMove(listItem(first), listItem(second))

        assertEquals(listOf(second, first), viewModel.favoritesList.toList())
        assertEquals(listOf(FavoriteItem(second, bedroom), FavoriteItem(first, kitchen)), viewModel.favoriteItems)
    }

    @Test
    fun `Given a move during a refresh when the refresh finishes then the new order is kept`() = runTest(testDispatcher) {
        val first = AutoFavorite(SERVER_ID, kitchen.entityId)
        val second = AutoFavorite(SERVER_ID, bedroom.entityId)
        // A background dispatcher of its own, so the refresh waits on it while the move happens
        val viewModel = createViewModel(
            favorites = listOf(first, second),
            backgroundDispatcher = StandardTestDispatcher(testScheduler),
        )
        viewModel.refreshFavorites(SERVER_ID)

        // The refresh starts first and waits on the background dispatcher, then the move runs
        launch { viewModel.refreshFavorites(SERVER_ID) }
        launch { viewModel.onMove(listItem(first), listItem(second)) }
        advanceUntilIdle()

        assertEquals(listOf(FavoriteItem(second, bedroom), FavoriteItem(first, kitchen)), viewModel.favoriteItems)
    }

    @Test
    fun `Given a removed favorite when its row is dragged before a refresh then nothing moves`() = runTest(testDispatcher) {
        val first = AutoFavorite(SERVER_ID, kitchen.entityId)
        val removed = AutoFavorite(SERVER_ID, bedroom.entityId)
        val viewModel = createViewModel(favorites = listOf(first, removed))
        viewModel.refreshFavorites(SERVER_ID)

        viewModel.onEntitySelected(false, removed.entityId, removed.serverId)
        assertEquals(listOf(FavoriteItem(first, kitchen)), viewModel.favoriteItems)
        viewModel.onMove(listItem(removed), listItem(first))

        assertEquals(listOf(first), viewModel.favoritesList.toList())
        assertEquals(listOf(FavoriteItem(first, kitchen)), viewModel.favoriteItems)
    }

    @Test
    fun `Given a refresh when it finishes then its server is the refreshed one`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        assertNull(viewModel.refreshedServerId)

        viewModel.refreshFavorites(OTHER_SERVER_ID)

        assertEquals(OTHER_SERVER_ID, viewModel.refreshedServerId)
    }

    private fun listItem(favorite: AutoFavorite) = mockk<LazyListItemInfo> { every { key } returns favorite }

    private fun TestScope.createViewModel(
        favorites: List<AutoFavorite> = emptyList(),
        state: EntityDisplayState<EntityDisplayWithContext> = EntityDisplayState.Loaded(listOf(kitchen, bedroom)),
        backgroundDispatcher: CoroutineDispatcher = testDispatcher,
    ): ManageAndroidAutoViewModel {
        val server = mockk<Server> { every { id } returns SERVER_ID }
        val serverManager = mockk<ServerManager> {
            coEvery { servers() } returns listOf(server)
            coEvery { getServer(any<Int>()) } returns server
        }
        val entitiesForDisplayManager = mockk<EntitiesForDisplayManager> {
            every { snapshotInContext(any(), any()) } returns flowOf(state)
        }
        val prefsRepository = mockk<PrefsRepository> {
            coEvery { getAutoFavorites() } returns favorites
            coJustRun { setAutoFavorites(any()) }
        }

        return ManageAndroidAutoViewModel(
            serverManager = serverManager,
            entitiesForDisplayManager = entitiesForDisplayManager,
            prefsRepository = prefsRepository,
            backgroundDispatcher = backgroundDispatcher,
            application = mockk(),
        ).also { advanceUntilIdle() }
    }

    private fun entity(entityId: String) = EntityDisplayWithContext(
        item = EntityDisplayWithoutContext(entityId = entityId, name = entityId, icon = Mdi.Lightbulb),
    )
}

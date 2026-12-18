package io.homeassistant.companion.android.settings.vehicle.views

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Lightbulb
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.prefs.AutoFavorite
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.settings.vehicle.ManageAndroidAutoViewModel
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit4Rule
import io.homeassistant.companion.android.testing.unit.stringResource
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val SERVER_ID = 1

/** Tests [AndroidAutoFavoritesScreen] together with a real [ManageAndroidAutoViewModel]. */
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, qualifiers = "w411dp-h914dp")
@HiltAndroidTest
class AndroidAutoFavoritesScreenViewModelTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val mainDispatcherRule = MainDispatcherJUnit4Rule()

    @get:Rule(order = 2)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private var savedFavorites = listOf("light.a", "light.b", "light.c").map { AutoFavorite(SERVER_ID, it) }

    @Test
    fun `Given favorites when the first one is dragged to the end then the new order is saved`() {
        showScreen()

        dragRow("light.a", rows = 2.2f)

        assertEquals(listOf("light.b", "light.c", "light.a"), savedIds())
        assertShownOrder("light.b", "light.c", "light.a")
    }

    @Test
    fun `Given favorites when the last one is dragged to the start then the new order is saved`() {
        showScreen()

        dragRow("light.c", rows = -2.2f)

        assertEquals(listOf("light.c", "light.a", "light.b"), savedIds())
        assertShownOrder("light.c", "light.a", "light.b")
    }

    @Test
    fun `Given favorites when long pressed without moving then the order is kept`() {
        showScreen()

        composeTestRule.onNodeWithText("light.a name").performTouchInput { longClick() }
        settle()

        assertEquals(listOf("light.a", "light.b", "light.c"), savedIds())
    }

    @Test
    fun `Given favorites when one is deleted and added again then it is saved last`() {
        showScreen()

        composeTestRule.apply {
            onAllNodesWithContentDescription(stringResource(commonR.string.delete)).onFirst().performClick()
            settle()
            assertEquals(listOf("light.b", "light.c"), savedIds())
            onNodeWithText("light.a name").assertDoesNotExist()

            onNodeWithText(stringResource(commonR.string.add_favorite)).performClick()
            settle()
            onNodeWithText("light.a name").performClick()
            settle()
            assertEquals(listOf("light.b", "light.c", "light.a"), savedIds())
        }
    }

    private fun savedIds() = savedFavorites.map { it.entityId }

    private fun settle() {
        repeat(3) {
            mainDispatcherRule.testDispatcher.scheduler.advanceUntilIdle()
            composeTestRule.waitForIdle()
        }
    }

    private fun top(id: String) = composeTestRule.onNodeWithText("$id name").fetchSemanticsNode().positionInRoot.y

    private fun assertShownOrder(vararg ids: String) {
        assertEquals(ids.toList(), ids.sortedBy { top(it) })
    }

    private fun dragRow(id: String, rows: Float) {
        val distance = (top("light.b") - top("light.a")) * rows
        composeTestRule.onNodeWithText("$id name").performTouchInput { down(center) }
        composeTestRule.mainClock.advanceTimeBy(LONG_PRESS_MILLIS)
        repeat(DRAG_STEPS) {
            composeTestRule.onNodeWithText("$id name").performTouchInput {
                moveBy(Offset(0f, distance / DRAG_STEPS), delayMillis = 50)
            }
            composeTestRule.waitForIdle()
        }
        composeTestRule.onNodeWithText("$id name").performTouchInput { up() }
        settle()
    }

    private fun showScreen() {
        val server = mockk<Server> {
            every { id } returns SERVER_ID
            every { friendlyName } returns "Home"
        }
        val entities = listOf("light.a", "light.b", "light.c", "light.d").map {
            EntityDisplayWithContext(
                item = EntityDisplayWithoutContext(entityId = it, name = "$it name", icon = Mdi.Lightbulb),
            )
        }
        val viewModel = ManageAndroidAutoViewModel(
            serverManager = mockk<ServerManager> {
                coEvery { servers() } returns listOf(server)
                coEvery { getServer(any<Int>()) } returns server
            },
            entitiesForDisplayManager = mockk<EntitiesForDisplayManager> {
                every { snapshotInContext(any(), any()) } returns flowOf(EntityDisplayState.Loaded(entities))
            },
            prefsRepository = mockk<PrefsRepository> {
                coEvery { getAutoFavorites() } returns savedFavorites
                coEvery { setAutoFavorites(any()) } answers { savedFavorites = firstArg() }
            },
            backgroundDispatcher = mainDispatcherRule.testDispatcher,
            application = mockk(),
        )
        composeTestRule.setContent {
            HATheme {
                AndroidAutoFavoritesScreen(viewModel, viewModel.servers, viewModel.defaultServerId)
            }
        }
        settle()
    }

    private companion object {
        const val DRAG_STEPS = 12
        const val LONG_PRESS_MILLIS = 1_000L
    }
}

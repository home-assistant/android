package io.homeassistant.companion.android.settings.vehicle.views

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Lightbulb
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.prefs.AutoFavorite
import io.homeassistant.companion.android.settings.vehicle.FavoriteItem
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit4Rule
import io.homeassistant.companion.android.testing.unit.stringResource
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class AndroidAutoFavoritesScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val mainDispatcherRule = MainDispatcherJUnit4Rule()

    @get:Rule(order = 2)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    @Test
    fun `Given loading when displayed then no favorite can be added`() {
        composeTestRule.apply {
            testScreen(isLoading = true, servers = twoServers) {
                onNodeWithText(stringResource(commonR.string.aa_set_favorites)).assertIsDisplayed()
                onNodeWithText(stringResource(commonR.string.add_favorite)).assertDoesNotExist()
                onNodeWithText(stringResource(commonR.string.server_select), substring = true).assertDoesNotExist()
                onNodeWithText(KITCHEN_NAME).assertDoesNotExist()
            }
        }
    }

    @Test
    fun `Given a single server when displayed then the server selector is hidden`() {
        composeTestRule.apply {
            testScreen {
                onNodeWithText(stringResource(commonR.string.server_select), substring = true).assertDoesNotExist()
            }
        }
    }

    @Test
    fun `Given several servers when another one is selected then onServerSelected is invoked with its id`() {
        composeTestRule.apply {
            testScreen(servers = twoServers) {
                onNodeWithText(stringResource(commonR.string.server_select), substring = true).performClick()
                waitForIdle()
                onNode(hasText(OFFICE_SERVER_NAME) and hasClickAction()).performClick()

                assertEquals(OFFICE_SERVER_ID, selectedServerId)
            }
        }
    }

    @Test
    fun `Given a favorite with context when displayed then its name and subtitle are shown`() {
        composeTestRule.apply {
            testScreen {
                onNodeWithText(KITCHEN_NAME).assertIsDisplayed()
                onNodeWithText(KITCHEN_AREA).assertIsDisplayed()
                onNodeWithContentDescription(stringResource(commonR.string.hold_to_reorder)).assertIsDisplayed()
            }
        }
    }

    @Test
    fun `Given a favorite without context when displayed then its entity id is the subtitle`() {
        composeTestRule.apply {
            testScreen(favorites = listOf(favorite(bedroom))) {
                onNodeWithText(BEDROOM_NAME).assertIsDisplayed()
                onNodeWithText(bedroom.entityId).assertIsDisplayed()
            }
        }
    }

    @Test
    fun `Given a favorite when delete is clicked then onRemoveFavorite is invoked with it`() {
        composeTestRule.apply {
            testScreen {
                onNodeWithContentDescription(stringResource(commonR.string.delete)).performClick()

                assertEquals(AutoFavorite(HOME_SERVER_ID, kitchen.entityId), removedFavorite)
            }
        }
    }

    @Test
    fun `Given the picker when an entity is selected then onAddFavorite is invoked with its id`() {
        composeTestRule.apply {
            testScreen {
                onNodeWithText(stringResource(commonR.string.add_favorite)).performClick()
                waitForIdle()
                onNodeWithText(BEDROOM_NAME).performClick()
                waitForIdle()

                assertEquals(bedroom.entityId, addedEntityId)
            }
        }
    }

    private class TestHelper {
        var selectedServerId: Int? = null
        var addedEntityId: String? = null
        var removedFavorite: AutoFavorite? = null
    }

    private fun AndroidComposeTestRule<*, *>.testScreen(
        isLoading: Boolean = false,
        servers: List<HADropdownItem<Int>> = listOf(homeServer),
        favorites: List<FavoriteItem> = listOf(favorite(kitchen)),
        dsl: TestHelper.() -> Unit,
    ) {
        TestHelper().apply {
            setContent {
                HATheme {
                    AndroidAutoFavoritesContent(
                        isLoading = isLoading,
                        servers = servers,
                        selectedServerId = HOME_SERVER_ID,
                        availableEntities = EntityDisplayState.Loaded(listOf(bedroom)),
                        favorites = favorites,
                        onServerSelected = { selectedServerId = it },
                        onAddFavorite = { addedEntityId = it },
                        onRemoveFavorite = { removedFavorite = it },
                        onMoveFavorite = { _, _ -> },
                    )
                }
            }
            dsl()
        }
    }

    private companion object {
        const val HOME_SERVER_ID = 1
        const val OFFICE_SERVER_ID = 2
        const val OFFICE_SERVER_NAME = "Office"
        const val KITCHEN_NAME = "Ceiling light"
        const val KITCHEN_AREA = "Kitchen"
        const val BEDROOM_NAME = "Bedside lamp"

        val homeServer = HADropdownItem(key = HOME_SERVER_ID, label = "Home")
        val twoServers = listOf(homeServer, HADropdownItem(key = OFFICE_SERVER_ID, label = OFFICE_SERVER_NAME))

        val kitchen = EntityDisplayWithContext(
            item = EntityDisplayWithoutContext(
                entityId = "light.kitchen",
                name = KITCHEN_NAME,
                icon = Mdi.Lightbulb,
            ),
            areaName = KITCHEN_AREA,
        )
        val bedroom = EntityDisplayWithContext(
            item = EntityDisplayWithoutContext(
                entityId = "light.bedroom",
                name = BEDROOM_NAME,
                icon = Mdi.Lightbulb,
            ),
        )

        fun favorite(entity: EntityDisplayWithContext) = FavoriteItem(
            favorite = AutoFavorite(serverId = HOME_SERVER_ID, entityId = entity.entityId),
            entity = entity,
        )
    }
}

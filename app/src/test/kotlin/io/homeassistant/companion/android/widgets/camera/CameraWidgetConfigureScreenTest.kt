package io.homeassistant.companion.android.widgets.camera

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import java.time.LocalDateTime
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class CameraWidgetConfigureScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    @Test
    fun `Given no entity selected when displayed then the add action is disabled`() {
        composeTestRule.apply {
            testScreen(newWidgetState) {
                onNodeWithText(activity.getString(commonR.string.add_widget))
                    .performScrollTo()
                    .assertIsNotEnabled()
            }
        }
    }

    @Test
    fun `Given no entity selected when displayed then the tap action is hidden`() {
        composeTestRule.apply {
            testScreen(newWidgetState) {
                onNodeWithText(activity.getString(commonR.string.widget_tap_action_label))
                    .assertDoesNotExist()
            }
        }
    }

    @Test
    fun `Given an entity selected when displayed then the tap action is shown`() {
        composeTestRule.apply {
            testScreen(configuredState) {
                onNodeWithText(activity.getString(commonR.string.widget_tap_action_label))
                    .performScrollTo()
                    .assertIsDisplayed()
            }
        }
    }

    @Test
    fun `Given a configured widget when displayed then the update action is enabled and clickable`() {
        composeTestRule.apply {
            testScreen(configuredState) {
                onNodeWithText(activity.getString(commonR.string.update_widget))
                    .performScrollTo()
                    .assertIsEnabled()
                    .performClick()
                assertTrue(actionClicked)
            }
        }
    }

    @Test
    fun `Given tap action dropdown when open is selected then onTapActionSelected is triggered`() {
        composeTestRule.apply {
            testScreen(configuredState) {
                onNodeWithText(activity.getString(commonR.string.refresh))
                    .performScrollTo()
                    .performClick()
                onNodeWithText(activity.getString(commonR.string.widget_tap_action_open))
                    .performClick()
                assertEquals(WidgetTapAction.OPEN, tapAction)
            }
        }
    }

    @Test
    fun `Given multiple servers when another server is selected then onServerSelected is triggered`() {
        val multiServerState = newWidgetState.copy(
            serversDropdownItems = listOf(
                HADropdownItem(key = 1, label = "Home"),
                HADropdownItem(key = 2, label = "Cabin"),
            ),
        )
        composeTestRule.apply {
            testScreen(multiServerState) {
                onNodeWithText("Home")
                    .performScrollTo()
                    .performClick()
                onNodeWithText("Cabin")
                    .performClick()
                assertEquals(2, serverSelected)
            }
        }
    }

    private class TestHelper {
        var serverSelected: Int? = null
        var entitySelected: String? = null
        var tapAction: WidgetTapAction? = null
        var actionClicked = false
        var navigated = false
    }

    private fun AndroidComposeTestRule<*, *>.testScreen(
        state: CameraWidgetConfigureState,
        canNavigateBack: Boolean = false,
        dsl: TestHelper.() -> Unit,
    ) {
        TestHelper().apply {
            setContent {
                HATheme {
                    CameraWidgetConfigureContent(
                        state = state,
                        snackbarHostState = remember { SnackbarHostState() },
                        canNavigateBack = canNavigateBack,
                        onNavigate = { navigated = true },
                        onServerSelected = { serverSelected = it },
                        onEntitySelected = { entitySelected = it },
                        onTapActionSelected = { tapAction = it },
                        onActionClick = { actionClicked = true },
                    )
                }
            }
            dsl()
        }
    }

    private companion object {
        val ENTITY = Entity(
            entityId = "camera.front_door",
            state = "idle",
            attributes = mapOf("friendly_name" to "Front Door"),
            lastChanged = LocalDateTime.MIN,
            lastUpdated = LocalDateTime.MIN,
        )

        val newWidgetState = CameraWidgetConfigureState(
            serversDropdownItems = listOf(HADropdownItem(key = 1, label = "Home")),
            selectedServerId = 1,
            entityDisplayState = EntityDisplayState.Loaded(
                listOf(EntityDisplayWithContext(EntityDisplayWithoutContext(ENTITY))),
            ),
        )

        val configuredState = newWidgetState.copy(
            selectedEntityId = ENTITY.entityId,
            selectedTapAction = WidgetTapAction.REFRESH,
            isUpdateWidget = true,
        )
    }
}

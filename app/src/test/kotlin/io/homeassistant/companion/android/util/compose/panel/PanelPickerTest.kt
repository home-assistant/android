package io.homeassistant.companion.android.util.compose.panel

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.LightningBolt
import io.github.timoptr.mdiicons.generated.ViewDashboard
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.testing.unit.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Longer than the debounce of the search field. */
private const val SEARCH_DEBOUNCE_MILLIS = 500L

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class PanelPickerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val loaded = PanelDisplayState.Loaded(
        listOf(
            PanelDisplay(urlPath = "home", title = "Overview", icon = Mdi.ViewDashboard),
            PanelDisplay(urlPath = "energy", title = "Energy", icon = Mdi.LightningBolt),
        ),
    )

    private var selectedUrlPath by mutableStateOf<String?>(null)
    private var retryCount = 0

    @Test
    fun `Given no selection when a panel is picked then it is selected and the list closes`() {
        setContent(loaded)

        onText(commonR.string.panel_picker_add_panel).performClick()
        composeTestRule.onNodeWithText("Overview").assertIsDisplayed()
        composeTestRule.onNodeWithText("Energy").performClick()
        composeTestRule.waitForIdle()

        assertEquals("energy", selectedUrlPath)
        composeTestRule.onNodeWithText("Energy").assertIsDisplayed()
        composeTestRule.onNodeWithText("Overview").assertDoesNotExist()
        onText(commonR.string.panel_picker_add_panel).assertDoesNotExist()
    }

    @Test
    fun `Given a selection when it is cleared then the add button is shown`() {
        selectedUrlPath = "energy"
        setContent(loaded)

        composeTestRule.onNodeWithContentDescription(string(commonR.string.search_clear_selection)).performClick()

        assertNull(selectedUrlPath)
        onText(commonR.string.panel_picker_add_panel).assertIsDisplayed()
    }

    @Test
    fun `Given a selection when the chip is clicked then the list opens and closes`() {
        selectedUrlPath = "energy"
        setContent(loaded)

        // The chip comes first, the opened list contains the selected panel too
        composeTestRule.onAllNodesWithText("Energy").onFirst().performClick()
        composeTestRule.onNodeWithText("Overview").assertIsDisplayed()

        composeTestRule.onAllNodesWithText("Energy").onFirst().performClick()
        composeTestRule.onNodeWithText("Overview").assertDoesNotExist()
    }

    @Test
    fun `Given a selection missing from the loaded panels when rendered then the add button is shown`() {
        selectedUrlPath = "deleted"
        setContent(loaded)

        onText(commonR.string.panel_picker_add_panel).assertIsDisplayed()
        composeTestRule.onNodeWithText("deleted").assertDoesNotExist()
    }

    @Test
    fun `Given panels when searching then only the matching ones are listed`() {
        setContent(loaded, isExpanded = true)

        search("over")

        composeTestRule.onNodeWithText("Overview").assertIsDisplayed()
        composeTestRule.onNodeWithText("Energy").assertDoesNotExist()
    }

    @Test
    fun `Given panels when searching without match then the no result message is shown`() {
        setContent(loaded, isExpanded = true)

        search("nonexistent")

        composeTestRule.onNodeWithText(
            composeTestRule.activity.getString(commonR.string.panel_picker_no_panel_found_for, "nonexistent"),
        ).assertIsDisplayed()
    }

    @Test
    fun `Given no panels when expanded then the empty message is shown`() {
        setContent(PanelDisplayState.Loaded(emptyList()), isExpanded = true)

        onText(commonR.string.panel_picker_no_panel_found).assertIsDisplayed()
    }

    @Test
    fun `Given panels loading when expanded then a loading indicator and the selected path are shown`() {
        selectedUrlPath = "energy"
        setContent(PanelDisplayState.Loading, isExpanded = true)

        composeTestRule.onNodeWithText("energy").assertIsDisplayed()
        composeTestRule.onNodeWithTag(PANEL_PICKER_LOADING_TEST_TAG).assertIsDisplayed()
    }

    @Test
    fun `Given panels failed to load when expanded then the failure is shown and can be retried`() {
        selectedUrlPath = "energy"
        setContent(PanelDisplayState.Error, isExpanded = true)

        composeTestRule.onNodeWithText("energy").assertIsDisplayed()
        onText(commonR.string.panel_picker_loading_failed).assertIsDisplayed()
        onText(commonR.string.retry).performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, retryCount)
    }

    @Test
    fun `Given no retry callback when the panels failed to load then retry is not offered`() {
        setContent(PanelDisplayState.Error, isExpanded = true, onRetry = null)

        onText(commonR.string.panel_picker_loading_failed).assertIsDisplayed()
        onText(commonR.string.retry).assertDoesNotExist()
    }

    /** Forces a tablet size: phones use a bottom sheet, which lives in its own composition root. */
    private fun setContent(
        displayState: PanelDisplayState,
        isExpanded: Boolean = false,
        onRetry: (() -> Unit)? = { retryCount++ },
    ) {
        composeTestRule.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(1280.dp, 800.dp))) {
                HAThemeForPreview {
                    PanelPicker(
                        displayState = displayState,
                        selectedUrlPath = selectedUrlPath,
                        onSelectionChanged = { selectedUrlPath = it },
                        onRetry = onRetry,
                        state = rememberPanelPickerState(isExpanded = isExpanded),
                    )
                }
            }
        }
    }

    private fun search(query: String) {
        onText(commonR.string.search).performTextInput(query)
        composeTestRule.mainClock.advanceTimeBy(SEARCH_DEBOUNCE_MILLIS)
        composeTestRule.waitForIdle()
    }

    private fun string(@StringRes id: Int) = composeTestRule.stringResource(id)

    private fun onText(@StringRes id: Int) = composeTestRule.onNodeWithText(string(id))
}

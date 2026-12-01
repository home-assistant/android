package io.homeassistant.companion.android.modes

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.modes.HomeAssistantModeViewModel.UiState
import io.homeassistant.companion.android.testing.unit.stringResource
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val MESSAGE = "The change failed"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class HomeAssistantModeScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val toggles = mutableListOf<Boolean>()
    private val snackbarHostState = SnackbarHostState()

    private fun show(uiState: UiState, enabled: Boolean = true) {
        composeTestRule.setContent {
            HATheme {
                HomeAssistantModeScreen(
                    uiState = uiState,
                    enabled = enabled,
                    snackbarHostState = snackbarHostState,
                    onToggle = { toggles += it },
                )
            }
        }
    }

    private fun content(checked: Boolean, updating: Boolean = false) = UiState.Content(
        checked = checked,
        summary = commonR.string.home_assistant_mode_summary,
        updating = updating,
    )

    private fun modeSwitch() = composeTestRule.onNodeWithText(
        composeTestRule.stringResource(commonR.string.home_assistant_mode_title),
        substring = true,
    )

    @Test
    fun `Given the mode not read yet when the screen is shown then the switch is not`() {
        show(UiState.Loading)

        modeSwitch().assertDoesNotExist()
    }

    @Test
    fun `Given the mode not added when the switch is used then adding is requested`() {
        show(content(checked = false))

        modeSwitch().assertIsOff().assertIsEnabled().performClick()

        assertEquals(listOf(true), toggles)
    }

    @Test
    fun `Given the switch when accessibility services read it then its label and state are one switch`() {
        show(content(checked = true))

        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(1)
        modeSwitch().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
    }

    @Test
    fun `Given the mode added when the switch is used then removing is requested`() {
        show(content(checked = true))

        modeSwitch().assertIsOn().performClick()

        assertEquals(listOf(false), toggles)
    }

    @Test
    fun `Given a change being made when the switch is used then nothing is requested`() {
        show(content(checked = false, updating = true))

        modeSwitch().assertIsNotEnabled().performClick()

        assertEquals(emptyList<Boolean>(), toggles)
    }

    @Test
    fun `Given the settings locked when the switch is used then nothing is requested`() {
        show(content(checked = true), enabled = false)

        modeSwitch().assertIsNotEnabled().performClick()

        assertEquals(emptyList<Boolean>(), toggles)
    }

    @Test
    fun `Given no access when the screen is shown then the switch says that turning it on grants it`() {
        show(UiState.Content(checked = false, summary = commonR.string.home_assistant_mode_summary_no_access))

        composeTestRule.onNodeWithText(
            composeTestRule.stringResource(commonR.string.home_assistant_mode_summary_no_access),
            substring = true,
        ).assertExists()
    }

    @Test
    fun `Given a failed change when its message is sent then it is shown`() {
        show(content(checked = false))

        composeTestRule.runOnUiThread {
            composeTestRule.activity.lifecycleScope.launch { snackbarHostState.showSnackbar(MESSAGE) }
        }

        composeTestRule.onNodeWithText(MESSAGE).assertExists()
    }
}

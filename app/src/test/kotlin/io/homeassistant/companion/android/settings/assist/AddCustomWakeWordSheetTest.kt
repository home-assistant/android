package io.homeassistant.companion.android.settings.assist

import androidx.annotation.StringRes
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.net.toUri
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordImportResult
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.testing.unit.stringResource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class AddCustomWakeWordSheetTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val configUri = "content://picked/hey_test.json".toUri()

    private var pickConfigCount = 0
    private var pickModelCount = 0

    @Test
    fun `Given an empty sheet then only the json file can be picked`() {
        setContent(AddCustomWakeWordUiState())

        configButton().assertIsEnabled()
        modelButton().assertIsNotEnabled()
        composeTestRule.onNodeWithTag(ADD_CUSTOM_WAKE_WORD_LOADING_TAG).assertDoesNotExist()
        composeTestRule.onNodeWithTag(ADD_CUSTOM_WAKE_WORD_ERROR_TAG).assertDoesNotExist()

        configButton().performClick()
        assertEquals(1, pickConfigCount)
    }

    @Test
    fun `Given the json file picked then the tflite file can be picked and the json button reports it`() {
        setContent(AddCustomWakeWordUiState(configFileUri = configUri))

        configButton().assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                string(commonR.string.assist_wake_word_add_file_picked),
            ),
        )
        modelButton().assertIsEnabled().performClick()

        assertEquals(1, pickModelCount)
    }

    @Test
    fun `Given an import running then every action is disabled and the loading is shown`() {
        setContent(AddCustomWakeWordUiState(configFileUri = configUri, isImporting = true))

        configButton().assertIsNotEnabled()
        modelButton().assertIsNotEnabled()
        composeTestRule.onNodeWithTag(ADD_CUSTOM_WAKE_WORD_LOADING_TAG).assertExists()
    }

    @Test
    fun `Given a failed import then the error is shown and announced`() {
        setContent(AddCustomWakeWordUiState(error = CustomWakeWordImportResult.IncompatibleModel))

        composeTestRule.onNodeWithTag(ADD_CUSTOM_WAKE_WORD_ERROR_TAG)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeTestRule.onNodeWithText(string(commonR.string.assist_wake_word_import_error_model)).assertExists()
        configButton().assertIsEnabled()
    }

    private fun configButton() = composeTestRule.onNodeWithText(string(commonR.string.assist_wake_word_add_pick_config))

    private fun modelButton() = composeTestRule.onNodeWithText(string(commonR.string.assist_wake_word_add_pick_model))

    private fun string(@StringRes id: Int): String = composeTestRule.stringResource(id)

    private fun setContent(state: AddCustomWakeWordUiState) {
        composeTestRule.setContent {
            HAThemeForPreview {
                AddCustomWakeWordContent(
                    state = state,
                    onPickConfigFile = { pickConfigCount++ },
                    onPickModelFile = { pickModelCount++ },
                )
            }
        }
    }
}

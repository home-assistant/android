package io.homeassistant.companion.android.settings.assist

import androidx.annotation.StringRes
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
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

    private val link = "https://example.com/hey_test.json"
    private val configUri = "content://picked/hey_test.json".toUri()

    private var typedLink: String? = null
    private var addFromLinkCount = 0
    private var pickConfigCount = 0
    private var pickModelCount = 0

    @Test
    fun `Given an empty sheet then only the json file can be picked`() {
        setContent(AddCustomWakeWordUiState())

        addButton().assertIsNotEnabled()
        configButton().assertIsEnabled()
        modelButton().assertIsNotEnabled()
        composeTestRule.onNodeWithTag(ADD_CUSTOM_WAKE_WORD_LOADING_TAG).assertDoesNotExist()
        composeTestRule.onNodeWithTag(ADD_CUSTOM_WAKE_WORD_ERROR_TAG).assertDoesNotExist()

        configButton().performClick()
        assertEquals(1, pickConfigCount)
    }

    @Test
    fun `Given an empty sheet when a link is typed then onLinkChange is invoked`() {
        setContent(AddCustomWakeWordUiState())

        composeTestRule.onNode(hasSetTextAction()).performTextInput(link)

        assertEquals(link, typedLink)
    }

    @Test
    fun `Given a link when Add or the keyboard action is used then onAddFromLink is invoked`() {
        setContent(AddCustomWakeWordUiState(link = link))

        addButton().assertIsEnabled().performClick()
        composeTestRule.onNode(hasSetTextAction()).performImeAction()

        assertEquals(2, addFromLinkCount)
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
        setContent(AddCustomWakeWordUiState(link = link, configFileUri = configUri, isImporting = true))

        addButton().assertIsNotEnabled()
        configButton().assertIsNotEnabled()
        modelButton().assertIsNotEnabled()
        composeTestRule.onNodeWithText(link).assertIsNotEnabled()
        composeTestRule.onNodeWithTag(ADD_CUSTOM_WAKE_WORD_LOADING_TAG).assertExists()
    }

    @Test
    fun `Given a failed import then the error is shown and announced`() {
        setContent(AddCustomWakeWordUiState(link = link, error = CustomWakeWordImportResult.DownloadFailed))

        composeTestRule.onNodeWithTag(ADD_CUSTOM_WAKE_WORD_ERROR_TAG)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeTestRule.onNodeWithText(string(commonR.string.assist_wake_word_import_error_download)).assertExists()
        addButton().assertIsEnabled()
    }

    private fun addButton() = composeTestRule.onNodeWithText(string(commonR.string.assist_wake_word_add_from_link))

    private fun configButton() = composeTestRule.onNodeWithText(string(commonR.string.assist_wake_word_add_pick_config))

    private fun modelButton() = composeTestRule.onNodeWithText(string(commonR.string.assist_wake_word_add_pick_model))

    private fun string(@StringRes id: Int): String = composeTestRule.stringResource(id)

    private fun setContent(state: AddCustomWakeWordUiState) {
        composeTestRule.setContent {
            HAThemeForPreview {
                AddCustomWakeWordContent(
                    state = state,
                    onLinkChange = { typedLink = it },
                    onAddFromLink = { addFromLinkCount++ },
                    onPickConfigFile = { pickConfigCount++ },
                    onPickModelFile = { pickModelCount++ },
                )
            }
        }
    }
}

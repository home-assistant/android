package io.homeassistant.companion.android.nfc.views

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.nfc.NfcState
import io.homeassistant.companion.android.testing.unit.stringResource
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val TAG_IDENTIFIER = "51f64799-2f18-4c6f-be65-48abcd5ea683"
private const val NEW_TAG_IDENTIFIER = "front-door"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class NfcWriteScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private var settingsOpened = false
    private val submittedIdentifiers = mutableListOf<String>()

    private fun setScreen(nfcState: NfcState, isIdentifierEditable: Boolean = false) {
        composeTestRule.setContent {
            NfcWriteScreen(
                nfcState = nfcState,
                identifier = TAG_IDENTIFIER,
                onOpenNfcSettings = { settingsOpened = true },
                onSetIdentifier = if (isIdentifierEditable) ({ submittedIdentifiers += it }) else null,
            )
        }
    }

    @Test
    fun `Given NFC enabled and fixed identifier then instructions are displayed without change action`() {
        setScreen(NfcState.Enabled)
        composeTestRule.apply {
            onNodeWithText(activity.getString(commonR.string.nfc_write_tag_instructions, TAG_IDENTIFIER))
                .assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).assertDoesNotExist()
            onNodeWithText(stringResource(commonR.string.settings)).assertDoesNotExist()
        }
    }

    @Test
    fun `Given editable identifier when saving a new identifier then onSetIdentifier is invoked and dialog closes`() {
        setScreen(NfcState.Enabled, isIdentifierEditable = true)
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).performClick()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_enter_identifier)).assertIsDisplayed()

            onNode(hasSetTextAction()).performTextInput(NEW_TAG_IDENTIFIER)
            onNodeWithText(stringResource(commonR.string.save)).performClick()

            assertEquals(listOf(NEW_TAG_IDENTIFIER), submittedIdentifiers)
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_enter_identifier)).assertDoesNotExist()
        }
    }

    @Test
    fun `Given editable identifier when cancelling the dialog then onSetIdentifier is not invoked`() {
        setScreen(NfcState.Enabled, isIdentifierEditable = true)
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).performClick()
            onNode(hasSetTextAction()).performTextInput(NEW_TAG_IDENTIFIER)
            onNodeWithText(stringResource(commonR.string.cancel)).performClick()

            assertTrue(submittedIdentifiers.isEmpty())
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_enter_identifier)).assertDoesNotExist()
        }
    }

    @Test
    fun `Given NFC disabled when clicking settings then onOpenNfcSettings is invoked`() {
        setScreen(NfcState.Disabled, isIdentifierEditable = true)
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_turnon)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).assertDoesNotExist()

            onNodeWithText(stringResource(commonR.string.settings)).performClick()

            assertTrue(settingsOpened)
        }
    }

    @Test
    fun `Given NFC unavailable then unavailable message is displayed without any action`() {
        setScreen(NfcState.Unavailable, isIdentifierEditable = true)
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_unavailable)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.settings)).assertDoesNotExist()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).assertDoesNotExist()
        }
    }
}

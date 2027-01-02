package io.homeassistant.companion.android.nfc.views

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val READ = "read"
private const val WRITE = "write"
private const val SETTINGS = "settings"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class NfcWelcomeScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val clicks = mutableListOf<String>()

    private fun setScreen(nfcState: NfcState) {
        composeTestRule.setContent {
            NfcWelcomeScreen(
                nfcState = nfcState,
                onReadClicked = { clicks += READ },
                onWriteClicked = { clicks += WRITE },
                onOpenNfcSettings = { clicks += SETTINGS },
            )
        }
    }

    @Test
    fun `Given NFC enabled when clicking read and write then matching callbacks are invoked`() {
        setScreen(NfcState.Enabled)
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_welcome_message)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_welcome_turnon)).assertDoesNotExist()
            onNodeWithText(stringResource(commonR.string.nfc_unavailable)).assertDoesNotExist()

            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).assertIsEnabled().performClick()
            onNodeWithText(stringResource(commonR.string.nfc_btn_write_tag)).assertIsEnabled().performClick()

            assertEquals(listOf(READ, WRITE), clicks)
        }
    }

    @Test
    fun `Given NFC disabled when clicking settings then actions are disabled and onOpenNfcSettings is invoked`() {
        setScreen(NfcState.Disabled)
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).assertIsNotEnabled()
            onNodeWithText(stringResource(commonR.string.nfc_btn_write_tag)).assertIsNotEnabled()
            onNodeWithText(stringResource(commonR.string.nfc_welcome_turnon)).assertIsDisplayed()

            onNodeWithText(stringResource(commonR.string.settings)).performClick()

            assertEquals(listOf(SETTINGS), clicks)
        }
    }

    @Test
    fun `Given NFC unavailable then actions are disabled and no settings shortcut is offered`() {
        setScreen(NfcState.Unavailable)
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).assertIsNotEnabled()
            onNodeWithText(stringResource(commonR.string.nfc_btn_write_tag)).assertIsNotEnabled()
            onNodeWithText(stringResource(commonR.string.nfc_unavailable)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.settings)).assertDoesNotExist()
        }
    }
}

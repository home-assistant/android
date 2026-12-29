package io.homeassistant.companion.android.nfc.views

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.testing.unit.stringResource
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val TAG_IDENTIFIER = "51f64799-2f18-4c6f-be65-48abcd5ea683"
private const val TAG_TRIGGER_EXAMPLE = "- platform: tag\n  tag_id: $TAG_IDENTIFIER"
private const val DUPLICATE = "duplicate"
private const val FIRE_EVENT = "fire_event"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class NfcEditScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val clicks = mutableListOf<String>()
    private val sharedExamples = mutableListOf<String>()

    private fun setScreen(showDeviceSample: Boolean) {
        composeTestRule.setContent {
            NfcEditScreen(
                identifier = TAG_IDENTIFIER,
                showDeviceSample = showDeviceSample,
                onDuplicateClicked = { clicks += DUPLICATE },
                onFireEventClicked = { clicks += FIRE_EVENT },
                onShareExample = { sharedExamples += it },
            )
        }
    }

    @Test
    fun `Given a tag when clicking duplicate and fire event then matching callbacks are invoked`() {
        setScreen(showDeviceSample = false)
        composeTestRule.apply {
            onNodeWithText(TAG_IDENTIFIER).assertIsDisplayed()

            onNodeWithText(stringResource(commonR.string.nfc_btn_create_duplicate)).performClick()
            onNodeWithText(stringResource(commonR.string.nfc_btn_fire_event)).performClick()

            assertEquals(listOf(DUPLICATE, FIRE_EVENT), clicks)
        }
    }

    @Test
    fun `Given no device sample when sharing then only the tag trigger example is offered and shared`() {
        setScreen(showDeviceSample = false)
        composeTestRule.apply {
            onNodeWithText(TAG_TRIGGER_EXAMPLE).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_trigger_device)).assertDoesNotExist()

            val shareButtons = onAllNodesWithContentDescription(stringResource(commonR.string.nfc_btn_share))
            shareButtons.assertCountEquals(1)
            shareButtons[0].performClick()

            assertEquals(listOf(TAG_TRIGGER_EXAMPLE), sharedExamples)
        }
    }

    @Test
    fun `Given device sample when sharing the device example then it includes the device id`() {
        setScreen(showDeviceSample = true)
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_trigger_any)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_trigger_device)).assertIsDisplayed()

            val shareButtons = onAllNodesWithContentDescription(stringResource(commonR.string.nfc_btn_share))
            shareButtons.assertCountEquals(2)
            shareButtons[1].performClick()

            assertEquals(1, sharedExamples.size)
            assertEquals(true, sharedExamples.single().startsWith("$TAG_TRIGGER_EXAMPLE\n  device_id: "))
        }
    }
}

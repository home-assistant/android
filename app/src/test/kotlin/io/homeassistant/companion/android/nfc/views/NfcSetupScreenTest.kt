package io.homeassistant.companion.android.nfc.views

import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.testing.TestNavHostController
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.nfc.NfcSetupActivity
import io.homeassistant.companion.android.nfc.NfcViewModel
import io.homeassistant.companion.android.testing.unit.stringResource
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val TAG_IDENTIFIER = "51f64799-2f18-4c6f-be65-48abcd5ea683"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class NfcSetupScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val serverManager: ServerManager = mockk(relaxed = true) {
        coEvery { getServer(any<Int>()) } returns null
    }

    private lateinit var viewModel: NfcViewModel
    private lateinit var navController: TestNavHostController
    private var pressedUpAtRootCount = 0

    private fun setScreen(startDestination: String = NfcSetupActivity.NAV_WELCOME, hasNfc: Boolean = true) {
        if (hasNfc) {
            shadowOf(composeTestRule.activity.packageManager).setSystemFeature(PackageManager.FEATURE_NFC, true)
            shadowOf(NfcAdapter.getDefaultAdapter(composeTestRule.activity)).setEnabled(true)
        }
        viewModel = NfcViewModel(serverManager, composeTestRule.activity.application)
        viewModel.checkNfcEnabled()
        composeTestRule.setContent {
            val context = LocalContext.current
            navController = remember {
                TestNavHostController(context).apply { navigatorProvider.addNavigator(ComposeNavigator()) }
            }
            NfcSetupScreen(
                viewModel = viewModel,
                startDestination = startDestination,
                pressedUpAtRoot = { pressedUpAtRootCount++ },
                navController = navController,
            )
        }
    }

    private fun assertCurrentRoute(route: String) {
        composeTestRule.waitForIdle()
        assertEquals(route, navController.currentBackStackEntry?.destination?.route)
    }

    private fun navigateUp() {
        composeTestRule.onNodeWithContentDescription(composeTestRule.stringResource(commonR.string.navigate_up))
            .performClick()
    }

    @Test
    fun `Given welcome as start when navigating up then pressedUpAtRoot is invoked`() {
        setScreen()
        composeTestRule.apply {
            assertCurrentRoute(NfcSetupActivity.NAV_WELCOME)
            onNodeWithText(stringResource(commonR.string.nfc_title_settings)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_welcome_message)).assertIsDisplayed()

            navigateUp()

            assertEquals(1, pressedUpAtRootCount)
            assertCurrentRoute(NfcSetupActivity.NAV_WELCOME)
        }
    }

    @Test
    fun `Given a device without NFC adapter when starting then welcome shows NFC as unavailable`() {
        setScreen(hasNfc = false)
        composeTestRule.apply {
            assertCurrentRoute(NfcSetupActivity.NAV_WELCOME)
            onNodeWithText(stringResource(commonR.string.nfc_unavailable)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).assertIsNotEnabled()
        }
    }

    @Test
    fun `Given welcome when clicking read then navigating up then read is shown and welcome is restored`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).performClick()

            assertCurrentRoute(NfcSetupActivity.NAV_READ)
            onNodeWithText(stringResource(commonR.string.nfc_read_tag_instructions)).assertIsDisplayed()

            navigateUp()

            assertCurrentRoute(NfcSetupActivity.NAV_WELCOME)
            assertEquals(0, pressedUpAtRootCount)
        }
    }

    @Test
    fun `Given welcome when clicking write then navigating up then write is shown and welcome is restored`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_write_tag)).performClick()

            assertCurrentRoute(NfcSetupActivity.NAV_WRITE)
            onNodeWithText(
                activity.getString(commonR.string.nfc_write_tag_instructions, viewModel.nfcTagIdentifier),
            ).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).assertIsDisplayed()

            navigateUp()

            assertCurrentRoute(NfcSetupActivity.NAV_WELCOME)
        }
    }

    @Test
    fun `Given read when a tag is read then edit replaces read and navigating up returns to welcome`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).performClick()
            assertCurrentRoute(NfcSetupActivity.NAV_READ)

            viewModel.onNfcReadSuccess(TAG_IDENTIFIER)

            assertCurrentRoute(NfcSetupActivity.NAV_EDIT)
            onNodeWithText(TAG_IDENTIFIER).assertIsDisplayed()
            assertEquals(NfcSetupActivity.NAV_WELCOME, navController.previousBackStackEntry?.destination?.route)

            navigateUp()

            assertCurrentRoute(NfcSetupActivity.NAV_WELCOME)
        }
    }

    @Test
    fun `Given write when a tag is written then edit replaces write and a success snackbar is shown`() = runTest {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_write_tag)).performClick()
            assertCurrentRoute(NfcSetupActivity.NAV_WRITE)

            viewModel.onNfcWriteSuccess(TAG_IDENTIFIER)

            assertCurrentRoute(NfcSetupActivity.NAV_EDIT)
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_success)).assertIsDisplayed()
            assertEquals(NfcSetupActivity.NAV_WELCOME, navController.previousBackStackEntry?.destination?.route)
        }
    }

    @Test
    fun `Given edit when clicking duplicate then write is pushed with a fixed identifier`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).performClick()
            viewModel.onNfcReadSuccess(TAG_IDENTIFIER)
            assertCurrentRoute(NfcSetupActivity.NAV_EDIT)

            onNodeWithText(stringResource(commonR.string.nfc_btn_create_duplicate)).performClick()

            assertCurrentRoute(NfcSetupActivity.NAV_WRITE)
            onNodeWithText(activity.getString(commonR.string.nfc_write_tag_instructions, TAG_IDENTIFIER))
                .assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).assertDoesNotExist()

            navigateUp()

            assertCurrentRoute(NfcSetupActivity.NAV_EDIT)
        }
    }

    @Test
    fun `Given write as start when navigating up then pressedUpAtRoot is invoked`() {
        setScreen(startDestination = NfcSetupActivity.NAV_WRITE)
        composeTestRule.apply {
            assertCurrentRoute(NfcSetupActivity.NAV_WRITE)

            navigateUp()

            assertEquals(1, pressedUpAtRootCount)
        }
    }
}

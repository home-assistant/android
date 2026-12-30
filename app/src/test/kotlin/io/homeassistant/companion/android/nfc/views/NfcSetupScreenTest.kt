package io.homeassistant.companion.android.nfc.views

import android.content.Intent
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.testing.TestNavHostController
import androidx.navigation.toRoute
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.nfc.NFCUtil
import io.homeassistant.companion.android.nfc.NfcState
import io.homeassistant.companion.android.nfc.NfcTagOperation
import io.homeassistant.companion.android.nfc.NfcViewModel
import io.homeassistant.companion.android.nfc.navigation.NfcEditRoute
import io.homeassistant.companion.android.nfc.navigation.NfcReadRoute
import io.homeassistant.companion.android.nfc.navigation.NfcSetupStartDestinationRoute
import io.homeassistant.companion.android.nfc.navigation.NfcWelcomeRoute
import io.homeassistant.companion.android.nfc.navigation.NfcWriteForCallerRoute
import io.homeassistant.companion.android.nfc.navigation.NfcWriteRoute
import io.homeassistant.companion.android.testing.unit.stringResource
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
    private var writeForCallerCompletedCount = 0

    @Before
    fun setUp() {
        mockkObject(NFCUtil)
        coEvery { NFCUtil.createNFCMessage(any(), any(), any()) } returns true
    }

    @After
    fun tearDown() {
        unmockkObject(NFCUtil)
    }

    private fun setScreen(
        startDestination: NfcSetupStartDestinationRoute = NfcWelcomeRoute,
        hasNfc: Boolean = true,
    ) {
        viewModel = NfcViewModel(serverManager)
        viewModel.onNfcStateChanged(if (hasNfc) NfcState.Enabled else NfcState.Unavailable)
        composeTestRule.setContent {
            val context = LocalContext.current
            navController = remember {
                TestNavHostController(context).apply { navigatorProvider.addNavigator(ComposeNavigator()) }
            }
            NfcSetupScreen(
                viewModel = viewModel,
                startDestination = startDestination,
                pressedUpAtRoot = { pressedUpAtRootCount++ },
                onWriteForCallerCompleted = { writeForCallerCompletedCount++ },
                navController = navController,
            )
        }
    }

    private inline fun <reified T : Any> assertCurrentRoute() {
        composeTestRule.waitForIdle()
        assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<T>() == true)
    }

    private inline fun <reified T : Any> assertPreviousRoute() {
        assertTrue(navController.previousBackStackEntry?.destination?.hasRoute<T>() == true)
    }

    private fun navigateUp() {
        composeTestRule.onNodeWithContentDescription(composeTestRule.stringResource(commonR.string.navigate_up))
            .performClick()
    }

    @Test
    fun `Given welcome as start when navigating up then pressedUpAtRoot is invoked`() {
        setScreen()
        composeTestRule.apply {
            assertCurrentRoute<NfcWelcomeRoute>()
            onNodeWithText(stringResource(commonR.string.nfc_title_settings)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_welcome_message)).assertIsDisplayed()

            navigateUp()

            assertEquals(1, pressedUpAtRootCount)
            assertCurrentRoute<NfcWelcomeRoute>()
        }
    }

    @Test
    fun `Given a device without NFC adapter when starting then welcome shows NFC as unavailable`() {
        setScreen(hasNfc = false)
        composeTestRule.apply {
            assertCurrentRoute<NfcWelcomeRoute>()
            onNodeWithText(stringResource(commonR.string.nfc_unavailable)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).assertIsNotEnabled()
        }
    }

    @Test
    fun `Given welcome when clicking read then navigating up then read is shown and welcome is restored`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).performClick()

            assertCurrentRoute<NfcReadRoute>()
            onNodeWithText(stringResource(commonR.string.nfc_read_tag_instructions)).assertIsDisplayed()

            navigateUp()

            assertCurrentRoute<NfcWelcomeRoute>()
            assertEquals(0, pressedUpAtRootCount)
        }
    }

    @Test
    fun `Given welcome when clicking write then navigating up then write is shown and welcome is restored`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_write_tag)).performClick()

            assertCurrentRoute<NfcWriteRoute>()
            val identifier = navController.currentBackStackEntry?.toRoute<NfcWriteRoute>()?.identifier
            assertEquals(identifier?.let(NfcTagOperation::Write), viewModel.tagOperation)
            onNodeWithText(activity.getString(commonR.string.nfc_write_tag_instructions, identifier))
                .assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).assertIsDisplayed()

            navigateUp()

            assertCurrentRoute<NfcWelcomeRoute>()
        }
    }

    @Test
    fun `Given write when changing the identifier then write is replaced and navigating up returns to welcome`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_write_tag)).performClick()
            assertCurrentRoute<NfcWriteRoute>()

            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).performClick()
            onNode(hasSetTextAction()).performTextInput(TAG_IDENTIFIER)
            onNodeWithText(stringResource(commonR.string.save)).performClick()

            assertCurrentRoute<NfcWriteRoute>()
            onNodeWithText(activity.getString(commonR.string.nfc_write_tag_instructions, TAG_IDENTIFIER))
                .assertIsDisplayed()
            assertEquals(NfcTagOperation.Write(TAG_IDENTIFIER), viewModel.tagOperation)
            assertPreviousRoute<NfcWelcomeRoute>()

            navigateUp()

            assertCurrentRoute<NfcWelcomeRoute>()
            assertEquals(NfcTagOperation.Read, viewModel.tagOperation)
        }
    }

    @Test
    fun `Given read when a tag is read then edit replaces read and navigating up returns to welcome`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).performClick()
            assertCurrentRoute<NfcReadRoute>()

            viewModel.onNfcReadSuccess(TAG_IDENTIFIER)

            assertCurrentRoute<NfcEditRoute>()
            onNodeWithText(TAG_IDENTIFIER).assertIsDisplayed()
            assertPreviousRoute<NfcWelcomeRoute>()

            navigateUp()

            assertCurrentRoute<NfcWelcomeRoute>()
        }
    }

    @Test
    fun `Given write when a tag is written then edit replaces write and a success snackbar is shown`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_write_tag)).performClick()
            assertCurrentRoute<NfcWriteRoute>()

            val identifier = checkNotNull(navController.currentBackStackEntry).toRoute<NfcWriteRoute>().identifier
            viewModel.writeTag(NfcTagOperation.Write(identifier), Intent())

            assertCurrentRoute<NfcEditRoute>()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_success)).assertIsDisplayed()
            assertPreviousRoute<NfcWelcomeRoute>()
        }
    }

    @Test
    fun `Given edit when clicking duplicate then write is pushed with a fixed identifier`() {
        setScreen()
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.nfc_btn_read_tag)).performClick()
            viewModel.onNfcReadSuccess(TAG_IDENTIFIER)
            assertCurrentRoute<NfcEditRoute>()

            onNodeWithText(stringResource(commonR.string.nfc_btn_create_duplicate)).performClick()

            assertCurrentRoute<NfcWriteRoute>()
            onNodeWithText(activity.getString(commonR.string.nfc_write_tag_instructions, TAG_IDENTIFIER))
                .assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).assertDoesNotExist()

            navigateUp()

            assertCurrentRoute<NfcEditRoute>()
        }
    }

    @Test
    fun `Given write for caller as start when the tag is written then completion is reported and write stays displayed`() {
        setScreen(startDestination = NfcWriteForCallerRoute(TAG_IDENTIFIER))
        composeTestRule.apply {
            assertCurrentRoute<NfcWriteForCallerRoute>()
            assertEquals(NfcTagOperation.WriteForCaller(TAG_IDENTIFIER), viewModel.tagOperation)

            viewModel.writeTag(NfcTagOperation.WriteForCaller(TAG_IDENTIFIER), Intent())

            assertCurrentRoute<NfcWriteForCallerRoute>()
            assertEquals(1, writeForCallerCompletedCount)
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_success)).assertDoesNotExist()
        }
    }

    @Test
    fun `Given write for caller as start when navigating up then pressedUpAtRoot is invoked`() {
        setScreen(startDestination = NfcWriteForCallerRoute(TAG_IDENTIFIER))
        composeTestRule.apply {
            assertCurrentRoute<NfcWriteForCallerRoute>()
            assertEquals(NfcTagOperation.WriteForCaller(TAG_IDENTIFIER), viewModel.tagOperation)
            onNodeWithText(activity.getString(commonR.string.nfc_write_tag_instructions, TAG_IDENTIFIER))
                .assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.nfc_write_tag_change)).assertDoesNotExist()

            navigateUp()

            assertEquals(1, pressedUpAtRootCount)
        }
    }
}

package io.homeassistant.companion.android.onboarding.locationforsecureconnection.navigation

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.ServerUpdater
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.homeassistant.companion.android.di.ServerManagerModule
import io.homeassistant.companion.android.onboarding.BaseOnboardingNavigationTest
import io.homeassistant.companion.android.onboarding.sethomenetwork.navigation.SetHomeNetworkRoute
import io.homeassistant.companion.android.testing.unit.stringResource
import io.homeassistant.companion.android.util.compose.navigateToUri
import io.homeassistant.companion.android.util.compose.performTwoQuickClicks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import junit.framework.TestCase.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Navigation tests for the Location For Secure Connection screen in the onboarding flow.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@UninstallModules(ServerManagerModule::class)
@HiltAndroidTest
internal class LocationForSecureConnectionNavigationTest : BaseOnboardingNavigationTest() {

    // Mock the ServerManager to prevent real server operations from executing.
    // Without this, suspend functions switch to Dispatchers.IO and coroutines resume
    // on a non-main thread, causing navigation to fail with "Method setCurrentState must be
    // called on the main thread" because LifecycleRegistry requires main thread access.
    @BindValue
    @JvmField
    val serverManager: ServerManager = mockk(relaxed = true) {
        coEvery { getServer(any<Int>()) } returns null
    }

    @Test
    fun `Given LocationForSecureConnection when agreeing to share then show SetHomeNetwork`() {
        testNavigation {
            navController.navigateToLocationForSecureConnection(42)
            assertTrue(
                navController.currentBackStackEntry?.destination?.hasRoute<LocationForSecureConnectionRoute>() == true,
            )

            onNodeWithContentDescription(stringResource(commonR.string.get_help)).performClick()
            coVerify { any<NavController>().navigateToUri(URL_SECURITY_LEVEL_DOCUMENTATION, any()) }

            onNodeWithText(stringResource(commonR.string.connection_security_most_secure))
                .performScrollTo()
                .performClick()
            onNodeWithText(stringResource(commonR.string.location_secure_connection_next))
                .performScrollTo()
                .performClick()

            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<SetHomeNetworkRoute>() == true)
        }
    }

    @Test
    fun `Given most secure chosen when going back from SetHomeNetwork then show LocationForSecureConnection with the choice selected`() {
        storeAllowInsecureConnection()
        testNavigation {
            navController.navigateToLocationForSecureConnection(42)

            goToSetHomeNetwork()
            onNodeWithContentDescription(stringResource(commonR.string.navigate_up)).performClick()
            assertLocationForSecureConnectionWithMostSecureSelected()
        }
    }

    @Test
    fun `Given most secure chosen when pressing system back on SetHomeNetwork then show LocationForSecureConnection with the choice selected`() {
        storeAllowInsecureConnection()
        testNavigation {
            navController.navigateToLocationForSecureConnection(42)

            goToSetHomeNetwork()
            activity.onBackPressedDispatcher.onBackPressed()
            waitForIdle()
            assertLocationForSecureConnectionWithMostSecureSelected()
        }
    }

    @Test
    fun `Given SetHomeNetwork when clicking back twice quickly then show LocationForSecureConnection`() {
        testNavigation {
            navController.navigateToLocationForSecureConnection(42)
            goToSetHomeNetwork()

            onNodeWithContentDescription(stringResource(commonR.string.navigate_up)).performTwoQuickClicks()
            waitForIdle()

            assertTrue(
                navController.currentBackStackEntry?.destination?.hasRoute<LocationForSecureConnectionRoute>() == true,
            )
        }
    }

    @Test
    fun `Given LocationForSecureConnection when choosing less secure option then onboarding completes`() {
        testNavigation {
            navController.navigateToLocationForSecureConnection(42)
            assertTrue(
                navController.currentBackStackEntry?.destination?.hasRoute<LocationForSecureConnectionRoute>() == true,
            )

            onNodeWithContentDescription(stringResource(commonR.string.get_help)).performClick()
            coVerify { any<NavController>().navigateToUri(URL_SECURITY_LEVEL_DOCUMENTATION, any()) }

            onNodeWithText(stringResource(commonR.string.connection_security_less_secure))
                .performScrollTo()
                .performClick()
            onNodeWithText(stringResource(commonR.string.location_secure_connection_next))
                .performScrollTo()
                .performClick()

            assertTrue(onboardingDone)
        }
    }

    private fun storeAllowInsecureConnection() {
        var allowInsecureConnection: Boolean? = null
        coEvery { serverManager.getServer(42) } answers {
            Server(
                id = 42,
                _name = "Test Server",
                connection = ServerConnectionInfo(
                    externalUrl = "https://example.com",
                    allowInsecureConnection = allowInsecureConnection,
                ),
                session = ServerSessionInfo(),
                user = ServerUserInfo(),
            )
        }
        coEvery { serverManager.updateServer(42, any()) } coAnswers {
            val current = checkNotNull(serverManager.getServer(42))
            allowInsecureConnection = ServerUpdater(current)
                .apply(secondArg<ServerUpdater.() -> Unit>())
                .connection.allowInsecureConnection
        }
    }

    private fun AndroidComposeTestRule<*, *>.goToSetHomeNetwork() {
        onNodeWithText(stringResource(commonR.string.connection_security_most_secure))
            .performScrollTo()
            .performClick()
        onNodeWithText(stringResource(commonR.string.location_secure_connection_next))
            .performScrollTo()
            .performClick()
        assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<SetHomeNetworkRoute>() == true)
    }

    private fun AndroidComposeTestRule<*, *>.assertLocationForSecureConnectionWithMostSecureSelected() {
        assertTrue(
            navController.currentBackStackEntry?.destination?.hasRoute<LocationForSecureConnectionRoute>() == true,
        )
        onNodeWithText(stringResource(commonR.string.connection_security_most_secure)).assertIsSelected()
        onNodeWithText(stringResource(commonR.string.location_secure_connection_next))
            .performScrollTo()
            .assertIsEnabled()
    }
}

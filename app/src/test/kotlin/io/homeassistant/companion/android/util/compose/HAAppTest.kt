package io.homeassistant.companion.android.util.compose

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.IntentCompat
import androidx.navigation.ActivityNavigator
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.testing.TestNavHostController
import androidx.navigation.toRoute
import androidx.savedstate.SavedState
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.automotive.navigation.AutomotiveRoute
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.di.ServerManagerModule
import io.homeassistant.companion.android.frontend.navigation.FrontendRoute
import io.homeassistant.companion.android.launch.HAStartDestinationRoute
import io.homeassistant.companion.android.onboarding.OnboardingRoute
import io.homeassistant.companion.android.onboarding.WearOnboardApp
import io.homeassistant.companion.android.onboarding.WearOnboardingRoute
import io.homeassistant.companion.android.onboarding.connection.navigation.ConnectionRoute
import io.homeassistant.companion.android.onboarding.locationforsecureconnection.navigation.navigateToLocationForSecureConnection
import io.homeassistant.companion.android.onboarding.nameyourweardevice.navigation.navigateToNameYourWearDevice
import io.homeassistant.companion.android.onboarding.serverdiscovery.navigation.ServerDiscoveryRoute
import io.homeassistant.companion.android.onboarding.sethomenetwork.navigation.SetHomeNetworkRoute
import io.homeassistant.companion.android.onboarding.sethomenetwork.navigation.navigateToSetHomeNetworkRoute
import io.homeassistant.companion.android.onboarding.welcome.navigation.WelcomeRoute
import io.homeassistant.companion.android.reauthentication.navigation.ReauthenticationRoute
import io.homeassistant.companion.android.reauthentication.navigation.navigateToReauthentication
import io.homeassistant.companion.android.settings.SettingsActivity
import io.homeassistant.companion.android.testing.unit.stringResource
import io.homeassistant.companion.android.util.compose.webview.HA_WEBVIEW_TAG
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@UninstallModules(ServerManagerModule::class)
@HiltAndroidTest
class HAAppTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    // Mock the ServerManager to prevent the real allowInsecureConnection() from executing.
    // Without this, the suspend function switches to Dispatchers.IO and the coroutine resumes
    // on a non-main thread, causing navigation to fail with "Method setCurrentState must be
    // called on the main thread" because LifecycleRegistry requires main thread access.
    // This occurs due to the interaction between Robolectric, Compose testing, and coroutines,
    // where dispatcher context is not properly preserved across suspend function boundaries.
    @BindValue
    @JvmField
    val serverManager: ServerManager = mockk(relaxed = true) {
        coEvery { getServer(any<Int>()) } returns null
    }

    @Before
    fun setUp() {
        // Injected in the view model of the reauthentication screen
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
    }

    private lateinit var navController: TestNavHostController

    private lateinit var spyActivity: HiltComponentActivity

    lateinit var activityNavigator: ActivityNavigator

    private fun testApp(startDestination: HAStartDestinationRoute?, isAutomotive: Boolean = false, testContent: suspend AndroidComposeTestRule<*, *>.() -> Unit) {
        composeTestRule.setContent {
            navController = TestNavHostController(LocalContext.current)
            activityNavigator = spyk(ActivityNavigator(composeTestRule.activity))
            navController.navigatorProvider.addNavigator(ComposeNavigator())
            navController.navigatorProvider.addNavigator(activityNavigator)

            spyActivity = spyk(composeTestRule.activity)
            val spyPackageManager = spyk(composeTestRule.activity.packageManager)
            every { spyActivity.packageManager } returns spyPackageManager
            every { spyPackageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE) } returns isAutomotive

            CompositionLocalProvider(LocalActivity provides spyActivity) {
                HAApp(
                    navController = navController,
                    startDestination = startDestination,
                    snackbarHostState = SnackbarHostState(),
                )
            }
        }
        runTest { composeTestRule.testContent() }
    }

    @Test
    fun `Given no start start destination when starts then show loading`() {
        testApp(null) {
            assertNull(navController.currentBackStackEntry)
            onNodeWithContentDescription(stringResource(R.string.loading_content_description)).assertIsDisplayed()
        }
    }

    @Test
    fun `Given default OnboardingRoute as start when starts then show Welcome`() {
        testApp(OnboardingRoute(hasLocationTracking = true)) {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<WelcomeRoute>() == true)
            onNodeWithText(stringResource(R.string.welcome_home_assistant_title)).assertIsDisplayed()
            onNodeWithText(stringResource(R.string.welcome_details)).assertIsDisplayed()
            onNodeWithContentDescription(stringResource(R.string.home_assistant_branding_icon_content_description)).assertIsDisplayed()
            onNodeWithText(stringResource(R.string.welcome_connect_to_ha)).performScrollTo().assertIsDisplayed()
            onNodeWithText(stringResource(R.string.welcome_learn_more)).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun `Given OnboardingRoute with skipWelcome without urlToOnboard as start when starts then show ServerDiscovery`() {
        testApp(OnboardingRoute(hasLocationTracking = true, skipWelcome = true)) {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<ServerDiscoveryRoute>() == true)
        }
    }

    @Test
    fun `Given OnboardingRoute with skipWelcome with urlToOnboard as start when starts then show ServerDiscovery`() {
        val url = "http://ha.org"
        testApp(OnboardingRoute(hasLocationTracking = true, skipWelcome = true, urlToOnboard = url)) {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<ConnectionRoute>() == true)
            assertEquals(
                url,
                navController.currentBackStackEntry?.toRoute<ConnectionRoute>()?.url,
            )
        }
    }

    @Test
    fun `Given FrontendRoute as start when starts then show FrontendScreen`() {
        testApp(FrontendRoute()) {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<FrontendRoute>() == true)
            // With USE_FRONTEND_V2 enabled, FrontendScreen composable is shown
            // instead of navigating to WebViewActivity. The WebView is always rendered.
            onNodeWithTag(HA_WEBVIEW_TAG).assertIsDisplayed()
        }
    }

    @Test
    fun `Given WearOnboardingRoute with url to onboard as start when starts then navigate to ConnectionScreen`() {
        testApp(WearOnboardingRoute("wear", "http://ha")) {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<ConnectionRoute>() == true)
            onNodeWithTag(HA_WEBVIEW_TAG).assertIsDisplayed()
        }
    }

    @Test
    fun `Given WearOnboardingRoute without as start when starts then navigate to ServerDiscoveryScreen`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        // API 37+ gates the discovery screen on this permission; grant it so the screen renders by default.
        shadowOf(application).grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        testApp(WearOnboardingRoute("wear", null)) {
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<ServerDiscoveryRoute>() == true)
            onNodeWithText(stringResource(R.string.searching_home_network)).assertIsDisplayed()
        }
    }

    @Test
    fun `Given onboarding done then navigate to FrontEnd`() {
        testApp(OnboardingRoute(hasLocationTracking = true)) {
            navController.navigateToLocationForSecureConnection(42)

            onNodeWithText(stringResource(R.string.connection_security_less_secure)).performScrollTo().performClick()
            onNodeWithText(stringResource(R.string.location_secure_connection_next)).performScrollTo().assertIsEnabled().assertIsDisplayed().performClick()

            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<FrontendRoute>() == true)
        }
    }

    @Test
    fun `Given onboarding done on automotive then navigate to Automotive screen`() {
        testApp(OnboardingRoute(hasLocationTracking = true), isAutomotive = true) {
            navController.navigateToLocationForSecureConnection(42)

            onNodeWithText(stringResource(R.string.connection_security_less_secure)).performScrollTo().performClick()
            onNodeWithText(stringResource(R.string.location_secure_connection_next)).performScrollTo().assertIsEnabled().assertIsDisplayed().performClick()

            verify(exactly = 1) {
                activityNavigator.navigate(
                    match {
                        it.route == AutomotiveRoute.serializer().descriptor.serialName
                    },
                    any<SavedState>(),
                    any(),
                    any(),
                )
            }
        }
    }

    @Test
    fun `Given WearOnboarding done then setResult is called with correct output`() {
        val wearName = "My Wear Device"
        val serverUrl = "http://ha.local"
        val authCode = "test-auth-code"

        testApp(WearOnboardingRoute(wearName, serverUrl)) {
            navController.navigateToNameYourWearDevice(
                defaultDeviceName = wearName,
                url = serverUrl,
                authCode = authCode,
                requiredMTLS = false,
            )

            onNodeWithText(stringResource(R.string.name_your_device_save)).performScrollTo().performClick()

            val intentSlot = slot<Intent>()
            verify { spyActivity.setResult(Activity.RESULT_OK, capture(intentSlot)) }

            val output = WearOnboardApp.Output.fromIntent(intentSlot.captured)
            assertEquals(serverUrl, output.url)
            assertEquals(wearName, output.deviceName)
            assertEquals(authCode, output.authCode)
            assertNull(output.tlsClientCertificateUri)
            assertNull(output.tlsClientCertificatePassword)

            verify { spyActivity.finish() }
        }
    }

    @Test
    fun `Given FrontendRoute when navigateToSettings then start SettingsActivity`() {
        testApp(FrontendRoute()) {
            composeTestRule.activity.apply {
                startActivity(SettingsActivity.newInstance(this))
            }

            val startedIntent = Shadows.shadowOf(composeTestRule.activity).nextStartedActivity
            assertEquals(
                SettingsActivity::class.java.name,
                startedIntent.component?.className,
            )
        }
    }

    @Test
    fun `Given FrontendRoute when navigateToSettings with deeplink then start SettingsActivity with deeplink extra`() {
        testApp(FrontendRoute()) {
            composeTestRule.activity.apply {
                startActivity(SettingsActivity.newInstance(this, SettingsActivity.Deeplink.AssistSettings))
            }
            val startedIntent = Shadows.shadowOf(composeTestRule.activity).nextStartedActivity
            assertEquals(
                SettingsActivity::class.java.name,
                startedIntent.component?.className,
            )
            val deeplink = IntentCompat.getParcelableExtra(
                startedIntent,
                "fragment",
                SettingsActivity.Deeplink::class.java,
            )
            assertEquals(SettingsActivity.Deeplink.AssistSettings, deeplink)
        }
    }

    @Test
    fun `Given FrontendRoute when navigateToSetHomeNetworkRoute then navigate to SetHomeNetworkRoute`() {
        val serverId = 42
        testApp(FrontendRoute()) {
            navController.navigateToSetHomeNetworkRoute(serverId)

            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<SetHomeNetworkRoute>() == true)
            assertEquals(
                serverId,
                navController.currentBackStackEntry?.toRoute<SetHomeNetworkRoute>()?.serverId,
            )
        }
    }

    @Test
    fun `Given SetHomeNetworkRoute from FrontendRoute when clicking back twice quickly then show FrontendRoute`() {
        testApp(FrontendRoute()) {
            navController.navigateToSetHomeNetworkRoute(42)

            onNodeWithContentDescription(stringResource(R.string.navigate_up)).performTwoQuickClicks()
            waitForIdle()

            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<FrontendRoute>() == true)
        }
    }

    @Test
    fun `Given SetHomeNetworkRoute from FrontendRoute when clicking back then show FrontendRoute`() {
        testApp(FrontendRoute()) {
            navController.navigateToSetHomeNetworkRoute(42)
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<SetHomeNetworkRoute>() == true)

            onNodeWithContentDescription(stringResource(R.string.navigate_up)).performClick()

            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<FrontendRoute>() == true)
        }
    }

    @Test
    fun `Given FrontendRoute when navigateToReauthentication then navigate to ReauthenticationRoute`() {
        testApp(FrontendRoute()) {
            navController.navigateToReauthentication(serverId = 42, url = "http://ha.org")

            assertEquals(
                ReauthenticationRoute(serverId = 42, url = "http://ha.org"),
                navController.currentBackStackEntry?.toRoute<ReauthenticationRoute>(),
            )
        }
    }

    @Test
    fun `Given ReauthenticationRoute from FrontendRoute when pressing back then show FrontendRoute`() {
        testApp(FrontendRoute()) {
            navController.navigateToReauthentication(serverId = 42, url = "http://ha.org")
            waitForIdle()
            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<ReauthenticationRoute>() == true)

            runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
            waitForIdle()

            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<FrontendRoute>() == true)
        }
    }

    @Test
    fun `Given ReauthenticationRoute from FrontendRoute when navigating to it again then it is not stacked`() {
        testApp(FrontendRoute()) {
            navController.navigateToReauthentication(serverId = 42, url = "http://ha.org")
            navController.navigateToReauthentication(serverId = 42, url = "http://ha.org")

            navController.popBackStack()

            assertTrue(navController.currentBackStackEntry?.destination?.hasRoute<FrontendRoute>() == true)
        }
    }
}

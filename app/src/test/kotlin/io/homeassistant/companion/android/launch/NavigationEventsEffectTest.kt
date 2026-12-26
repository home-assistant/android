package io.homeassistant.companion.android.launch

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.frontend.navigation.FrontendRoute
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.onboarding.OnboardingRoute
import io.homeassistant.companion.android.onboarding.WearOnboardingRoute
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class NavigationEventsEffectTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    @Test
    fun `Given warm frontend when same NavigateTo event arrives twice then updates route without duplicating back stack`() {
        val events = Channel<HAStartDestinationRoute>(Channel.BUFFERED)
        val navigationEvents = events.receiveAsFlow()
        lateinit var navController: NavHostController

        composeTestRule.setContent {
            navController = rememberNavController()
            val startDestination = FrontendRoute(FrontendTarget.Default, serverId = 1)
            NavHost(
                navController = navController,
                startDestination = startDestination,
            ) {
                composable<FrontendRoute> {}
            }
            NavigationEventsEffect(
                navigationEvents = navigationEvents,
                navController = navController,
                startDestination = startDestination,
            )
        }

        val target = FrontendTarget.EntityMoreInfo("media_player.living_room")
        val mediaRoute = FrontendRoute(target, serverId = 1)

        events.trySend(mediaRoute)
        composeTestRule.waitForIdle()
        val firstEntry = navController.currentBackStackEntry
        assertEquals(mediaRoute, firstEntry?.toRoute<FrontendRoute>())
        assertNull(navController.previousBackStackEntry)

        events.trySend(mediaRoute)
        composeTestRule.waitForIdle()
        val secondEntry = navController.currentBackStackEntry
        assertEquals(mediaRoute, secondEntry?.toRoute<FrontendRoute>())
        assertNull(navController.previousBackStackEntry)
        assertNotEquals(firstEntry?.id, secondEntry?.id)
    }

    @Test
    fun `Given network unavailable then recovery when buffered event arrives then navigates remembered controller to requested route`() {
        val events = Channel<HAStartDestinationRoute>(Channel.BUFFERED)
        val navigationEvents = events.receiveAsFlow()
        var startDestination by mutableStateOf<HAStartDestinationRoute?>(
            FrontendRoute(FrontendTarget.Default, serverId = 1),
        )
        lateinit var navController: NavHostController

        composeTestRule.setContent {
            navController = rememberNavController()
            startDestination?.let { destination ->
                NavHost(
                    navController = navController,
                    startDestination = destination,
                ) {
                    composable<FrontendRoute> {}
                }
            }
            NavigationEventsEffect(
                navigationEvents = navigationEvents,
                navController = navController,
                startDestination = startDestination,
            )
        }
        composeTestRule.waitForIdle()

        // Simulate NetworkUnavailable tearing down NavHost while keeping remembered navController
        startDestination = null
        composeTestRule.waitForIdle()

        // Simulate recovery with a new requested entity route + buffered navigation event
        val mediaRoute = FrontendRoute(FrontendTarget.EntityMoreInfo("media_player.bedroom"), serverId = 1)
        startDestination = mediaRoute
        events.trySend(mediaRoute)
        composeTestRule.waitForIdle()

        assertEquals(mediaRoute, navController.currentBackStackEntry?.toRoute<FrontendRoute>())
        assertNull(navController.previousBackStackEntry)
    }

    @Test
    fun `Given completed onboarding for URL A when onboarding for URL B arrives then navigates from frontend to onboarding B`() {
        val events = Channel<HAStartDestinationRoute>(Channel.BUFFERED)
        val navigationEvents = events.receiveAsFlow()
        val onboardingA = OnboardingRoute(
            hasLocationTracking = true,
            urlToOnboard = "https://ha-a.local:8123",
            hideExistingServers = false,
            skipWelcome = true,
            fromInvitation = false,
        )
        val onboardingB = OnboardingRoute(
            hasLocationTracking = true,
            urlToOnboard = "https://ha-b.local:8123",
            hideExistingServers = false,
            skipWelcome = true,
            fromInvitation = false,
        )
        var startDestination by mutableStateOf<HAStartDestinationRoute>(onboardingA)
        lateinit var navController: NavHostController

        composeTestRule.setContent {
            navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = startDestination,
            ) {
                composable<OnboardingRoute> {}
                composable<FrontendRoute> {}
            }
            NavigationEventsEffect(
                navigationEvents = navigationEvents,
                navController = navController,
                startDestination = startDestination,
            )
        }
        composeTestRule.waitForIdle()
        assertEquals(onboardingA, navController.currentBackStackEntry?.toRoute<OnboardingRoute>())

        // Simulate completing onboarding A and navigating to the frontend
        composeTestRule.runOnIdle {
            navController.navigate(FrontendRoute(FrontendTarget.Default, serverId = 1)) {
                popUpTo<OnboardingRoute> { inclusive = true }
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(
            FrontendRoute(FrontendTarget.Default, serverId = 1),
            navController.currentBackStackEntry?.toRoute<FrontendRoute>(),
        )

        // Deliver onboarding B (different URL, same options): must navigate off FrontendRoute to OnboardingRoute B
        startDestination = onboardingB
        events.trySend(onboardingB)
        composeTestRule.waitForIdle()

        assertEquals(onboardingB, navController.currentBackStackEntry?.toRoute<OnboardingRoute>())
        assertNull(navController.previousBackStackEntry)
    }

    @Test
    fun `Given onboarding event emitted before startDestination updates when startDestination commits then navigates to onboarding B`() {
        val events = Channel<HAStartDestinationRoute>(Channel.BUFFERED)
        val navigationEvents = events.receiveAsFlow()
        val onboardingA = OnboardingRoute(
            hasLocationTracking = true,
            urlToOnboard = "https://ha-a.local:8123",
            hideExistingServers = false,
            skipWelcome = true,
            fromInvitation = false,
        )
        val onboardingB = OnboardingRoute(
            hasLocationTracking = true,
            urlToOnboard = "https://ha-b.local:8123",
            hideExistingServers = false,
            skipWelcome = true,
            fromInvitation = false,
        )
        var startDestination by mutableStateOf<HAStartDestinationRoute>(onboardingA)
        lateinit var navController: NavHostController

        composeTestRule.setContent {
            navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = startDestination,
            ) {
                composable<OnboardingRoute> {}
                composable<FrontendRoute> {}
            }
            NavigationEventsEffect(
                navigationEvents = navigationEvents,
                navController = navController,
                startDestination = startDestination,
            )
        }
        composeTestRule.runOnIdle {
            navController.navigate(FrontendRoute(FrontendTarget.Default, serverId = 1)) {
                popUpTo<OnboardingRoute> { inclusive = true }
            }
        }
        composeTestRule.waitForIdle()

        // Emit the navigation event before startDestination updates, simulating channel wake-up ahead of recomposition
        events.trySend(onboardingB)
        composeTestRule.waitForIdle()
        assertEquals(
            FrontendRoute(FrontendTarget.Default, serverId = 1),
            navController.currentBackStackEntry?.toRoute<FrontendRoute>(),
        )

        startDestination = onboardingB
        composeTestRule.waitForIdle()

        assertEquals(onboardingB, navController.currentBackStackEntry?.toRoute<OnboardingRoute>())
        assertNull(navController.previousBackStackEntry)
    }

    @Test
    fun `Given warm frontend when WearOnboarding arrives then waits for conditional wear graph before navigating`() {
        val events = Channel<HAStartDestinationRoute>(Channel.BUFFERED)
        val navigationEvents = events.receiveAsFlow()
        val wearRoute = WearOnboardingRoute(wearName = "Pixel Watch", urlToOnboard = "https://ha.local:8123")
        var startDestination by mutableStateOf<HAStartDestinationRoute>(
            FrontendRoute(FrontendTarget.Default, serverId = 1),
        )
        lateinit var navController: NavHostController

        composeTestRule.setContent {
            navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = startDestination,
            ) {
                composable<FrontendRoute> {}
                if (startDestination is WearOnboardingRoute) {
                    composable<WearOnboardingRoute> {}
                }
            }
            NavigationEventsEffect(
                navigationEvents = navigationEvents,
                navController = navController,
                startDestination = startDestination,
            )
        }
        composeTestRule.waitForIdle()

        // Emit WearOnboardingRoute before startDestination registers WearOnboardingRoute in the graph
        events.trySend(wearRoute)
        composeTestRule.waitForIdle()

        startDestination = wearRoute
        composeTestRule.waitForIdle()

        assertEquals(wearRoute, navController.currentBackStackEntry?.toRoute<WearOnboardingRoute>())
        assertNull(navController.previousBackStackEntry)
    }
}

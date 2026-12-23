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
        lateinit var navController: NavHostController

        composeTestRule.setContent {
            navController = rememberNavController()
            NavigationEventsEffect(
                navigationEvents = events.receiveAsFlow(),
                navController = navController,
                isReady = true,
            )
            NavHost(
                navController = navController,
                startDestination = FrontendRoute(FrontendTarget.Default, serverId = 1),
            ) {
                composable<FrontendRoute> {}
            }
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
        var startDestination by mutableStateOf<HAStartDestinationRoute?>(
            FrontendRoute(FrontendTarget.Default, serverId = 1),
        )
        lateinit var navController: NavHostController

        composeTestRule.setContent {
            navController = rememberNavController()
            NavigationEventsEffect(
                navigationEvents = events.receiveAsFlow(),
                navController = navController,
                isReady = startDestination != null,
            )
            startDestination?.let { destination ->
                NavHost(
                    navController = navController,
                    startDestination = destination,
                ) {
                    composable<FrontendRoute> {}
                }
            }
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
}

package io.homeassistant.companion.android.launch

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Rational
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.sensors.SensorWorker
import io.homeassistant.companion.android.common.util.DisabledLocationHandler
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.di.ServerManagerModule
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.mediacontrols.HaMediaSessionService
import io.homeassistant.companion.android.sensors.SensorReceiver
import io.homeassistant.companion.android.websocket.WebsocketManager
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@UninstallModules(ServerManagerModule::class)
@HiltAndroidTest
class LaunchActivityTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @BindValue
    @JvmField
    val serverManager: ServerManager = mockk(relaxed = true) {
        coEvery { getServer(any<Int>()) } returns null
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        mockkObject(SensorWorker.Companion)
        mockkObject(WebsocketManager.Companion)
        mockkObject(SensorReceiver.Companion)
        mockkObject(DisabledLocationHandler)
        mockkObject(HaMediaSessionService.Companion)
        every { SensorWorker.start(any()) } just Runs
        coEvery { WebsocketManager.start(any()) } just Runs
        every { SensorReceiver.updateAllSensors(any()) } just Runs
        every { HaMediaSessionService.start(any()) } just Runs
        every { DisabledLocationHandler.isLocationEnabled(any()) } returns true
    }

    @After
    fun tearDown() {
        unmockkObject(SensorWorker.Companion)
        unmockkObject(WebsocketManager.Companion)
        unmockkObject(SensorReceiver.Companion)
        unmockkObject(DisabledLocationHandler)
        unmockkObject(HaMediaSessionService.Companion)
    }

    @Test
    fun `Given activity resumes then sensor worker, websocket manager and media session service are started`() {
        ActivityScenario.launch(LaunchActivity::class.java).use {
            verify { SensorWorker.start(any()) }
            coVerify { WebsocketManager.start(any()) }
            verify { HaMediaSessionService.start(any()) }
            verify { DisabledLocationHandler.isLocationEnabled(any()) }
        }
    }

    @Test
    fun `Given activity pauses without finishing then all sensors are updated`() {
        ActivityScenario.launch(LaunchActivity::class.java).use { scenario ->
            scenario.moveToState(Lifecycle.State.STARTED) // triggers onPause
            verify { SensorReceiver.updateAllSensors(any()) }
        }
    }

    @Test
    fun `Given PIP feature available and readiness reported when user leaves then PIP is entered`() {
        setPipFeatureAvailable(available = true)

        ActivityScenario.launch(LaunchActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                viewModelOf(activity).onPipReadinessChanged(
                    PipReadiness(aspectRatio = Rational(16, 9)),
                )

                invokeOnUserLeaveHint(activity)

                assertTrue(activity.isInPictureInPictureMode)
            }
        }
    }

    @Test
    fun `Given PIP feature available but no readiness when user leaves then PIP is not entered`() {
        setPipFeatureAvailable(available = true)

        ActivityScenario.launch(LaunchActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                invokeOnUserLeaveHint(activity)

                assertFalse(activity.isInPictureInPictureMode)
            }
        }
    }

    @Test
    fun `Given device without PIP feature when user leaves then PIP is not entered`() {
        setPipFeatureAvailable(available = false)

        ActivityScenario.launch(LaunchActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                viewModelOf(activity).onPipReadinessChanged(
                    PipReadiness(aspectRatio = Rational(16, 9)),
                )

                invokeOnUserLeaveHint(activity)

                assertFalse(activity.isInPictureInPictureMode)
            }
        }
    }

    @Test
    fun `Given showWhenLocked is true when launched then activity is shown over the lock screen`() {
        val intent = LaunchActivity.newInstance(ApplicationProvider.getApplicationContext(), showWhenLocked = true)

        assertEquals(Intent.ACTION_MAIN, intent.action)

        ActivityScenario.launch<LaunchActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(shadowOf(activity).showWhenLocked)
            }
        }
    }

    @Test
    fun `Given showWhenLocked is false when launched then activity is not shown over the lock screen`() {
        val intent = LaunchActivity.newInstance(ApplicationProvider.getApplicationContext(), showWhenLocked = false)

        assertEquals(Intent.ACTION_MAIN, intent.action)

        ActivityScenario.launch<LaunchActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(shadowOf(activity).showWhenLocked)
            }
        }
    }

    @Test
    fun `Given intent targets LaunchActivity directly with legacy extra then activity is not shown over the lock screen`() {
        // Models a hostile or stale caller that targets the exported LaunchActivity component
        // directly and tries to opt into the lock-screen behavior via the legacy extra. The
        // gating now lives on the non-exported alias, so direct-component intents must never
        // flip the window flag — regardless of any extra they carry.
        val intent = Intent(ApplicationProvider.getApplicationContext(), LaunchActivity::class.java).apply {
            putExtra("show_when_locked", true)
        }

        ActivityScenario.launch<LaunchActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(shadowOf(activity).showWhenLocked)
            }
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `Given app lock enabled when launched then the window is marked secure`() {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { serverManager.serversFlow } returns flowOf(listOf(server))
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.authenticationRepository(any()) } returns mockk {
            every { lockEnabledRawFlow() } returns flowOf(true)
        }

        ActivityScenario.launch(LaunchActivity::class.java).use { scenario ->
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `Given app lock disabled when launched then the window is not marked secure`() {
        // No server resolves (see field setup), so app lock is disabled.
        every { serverManager.serversFlow } returns flowOf(emptyList())

        ActivityScenario.launch(LaunchActivity::class.java).use { scenario ->
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                assertFalse(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
        }
    }

    @Test
    fun `Given the content covered when keys are pressed then none reach it until unlocked`() {
        launchLocked { activity ->
            val target = RecordingTarget(activity)

            activity.press(KeyEvent.KEYCODE_ENTER)
            assertTrue(target.keys.isEmpty())

            val viewModel = viewModelOf(activity)
            val generation = (viewModel.appLockState.value as AppLockUiState.Locked).generation
            viewModel.onAuthenticated(generation)
            shadowOf(Looper.getMainLooper()).idle()
            activity.press(KeyEvent.KEYCODE_ENTER)
            assertTrue(KeyEvent.KEYCODE_ENTER in target.keys)
        }
    }

    @Test
    fun `Given the content covered when system keys are pressed then they keep their normal handling`() {
        launchLocked { activity ->
            val target = RecordingTarget(activity)

            activity.press(KeyEvent.KEYCODE_BACK)
            activity.press(KeyEvent.KEYCODE_VOLUME_UP)

            assertEquals(
                listOf(
                    KeyEvent.KEYCODE_BACK,
                    KeyEvent.KEYCODE_BACK,
                    KeyEvent.KEYCODE_VOLUME_UP,
                    KeyEvent.KEYCODE_VOLUME_UP,
                ),
                target.keys,
            )
        }
    }

    @Test
    fun `Given the content covered when it is touched then the touch reaches it only once unlocked`() {
        launchLocked { activity ->
            val target = RecordingTarget(activity)

            activity.touch()
            assertFalse(target.touched)

            val viewModel = viewModelOf(activity)
            val generation = (viewModel.appLockState.value as AppLockUiState.Locked).generation
            viewModel.onAuthenticated(generation)
            shadowOf(Looper.getMainLooper()).idle()
            activity.touch()
            assertTrue(target.touched)
        }
    }

    @Test
    fun `Given the content covered when accessibility services look at it then they see none of its views until unlocked`() {
        launchLocked { activity ->
            assertTrue(activity.viewsSeenByAccessibility().isEmpty())

            val viewModel = viewModelOf(activity)
            val generation = (viewModel.appLockState.value as AppLockUiState.Locked).generation
            viewModel.onAuthenticated(generation)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(activity.viewsSeenByAccessibility().isNotEmpty())
        }
    }

    /** Launches the activity with app lock on and the app locked, so its content is covered. */
    private fun launchLocked(block: (LaunchActivity) -> Unit) {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { serverManager.serversFlow } returns flowOf(listOf(server))
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.authenticationRepository(any()) } returns mockk {
            every { lockEnabledRawFlow() } returns flowOf(true)
        }
        coEvery { serverManager.integrationRepository(any()) } returns mockk(relaxed = true) {
            coEvery { isAppLocked() } returns true
        }

        ActivityScenario.launch(LaunchActivity::class.java).use { scenario ->
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                assertTrue(viewModelOf(activity).appLockState.value.isCovered)
                block(activity)
            }
        }
    }

    /** A focused view over the whole content that records the keys and touches reaching it. */
    private class RecordingTarget(activity: Activity) {
        val keys = mutableListOf<Int>()
        var touched = false

        init {
            val view = View(activity).apply {
                isFocusableInTouchMode = true
                setOnKeyListener { _, keyCode, _ ->
                    keys += keyCode
                    true
                }
                setOnTouchListener { _, _ ->
                    touched = true
                    true
                }
            }
            activity.addContentView(
                view,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            shadowOf(Looper.getMainLooper()).idle()
            check(view.requestFocus()) { "The target could not take the focus" }
        }
    }

    private fun Activity.press(keyCode: Int) {
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun Activity.touch() {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 300f, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    /** @return the views of the content, the embedded ones like a WebView included, that accessibility services see */
    private fun Activity.viewsSeenByAccessibility(): List<View> {
        fun View.withDescendants(): List<View> = listOf(this) + ((this as? ViewGroup)?.children?.flatMap { it.withDescendants() }?.toList() ?: emptyList())
        return findViewById<View>(android.R.id.content).withDescendants().filter { it.isImportantForAccessibility }
    }

    private fun setPipFeatureAvailable(available: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.packageManager)
            .setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, available)
    }

    @Test
    fun `Given running activity when onNewIntent receives NavigateTo deep link then updates intent and forwards to viewModel`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val target = FrontendTarget.EntityMoreInfo("media_player.living_room")
        val deepLink = LaunchActivity.DeepLink.NavigateTo(target, serverId = 42)
        val newIntent = LaunchActivity.newInstance(context, deepLink)

        ActivityScenario.launch<LaunchActivity>(LaunchActivity.newInstance(context)).use { scenario ->
            scenario.onActivity { activity ->
                invokeOnNewIntent(activity, newIntent)

                assertEquals(newIntent, activity.intent)
            }
        }
        coVerify { serverManager.getServer(42) }
    }

    @Test
    fun `Given running activity when onNewIntent receives intent without deep link then updates intent without crashing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val plainIntent = LaunchActivity.newInstance(context)

        ActivityScenario.launch<LaunchActivity>(LaunchActivity.newInstance(context)).use { scenario ->
            scenario.onActivity { activity ->
                val initialState = viewModelOf(activity).uiState.value

                invokeOnNewIntent(activity, plainIntent)

                assertEquals(plainIntent, activity.intent)
                assertEquals(initialState, viewModelOf(activity).uiState.value)
            }
        }
    }

    @Test
    fun `Given activity launched over lock screen when onNewIntent receives public LaunchActivity intent then clears showWhenLocked`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lockScreenIntent = LaunchActivity.newInstance(context, showWhenLocked = true)
        val publicIntent = LaunchActivity.newInstance(
            context,
            LaunchActivity.DeepLink.NavigateTo(FrontendTarget.EntityMoreInfo("light.kitchen"), serverId = 1),
            showWhenLocked = false,
        )

        val controller = Robolectric.buildActivity(LaunchActivity::class.java, lockScreenIntent).setup()
        try {
            val activity = controller.get()
            assertTrue(shadowOf(activity).showWhenLocked)

            controller.newIntent(publicIntent)

            assertFalse(shadowOf(activity).showWhenLocked)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun invokeOnNewIntent(activity: Activity, intent: Intent) {
        val method = Activity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java)
        method.isAccessible = true
        method.invoke(activity, intent)
    }

    private fun viewModelOf(activity: LaunchActivity): LaunchViewModel = ViewModelProvider(activity)[LaunchViewModel::class.java]

    // `Activity.onUserLeaveHint` is `protected`, so reflect into Activity to dispatch through
    // the override. ActivityScenario does not expose a "user leaving" lifecycle helper.
    private fun invokeOnUserLeaveHint(activity: Activity) {
        val method = Activity::class.java.getDeclaredMethod("onUserLeaveHint")
        method.isAccessible = true
        method.invoke(activity)
    }
}

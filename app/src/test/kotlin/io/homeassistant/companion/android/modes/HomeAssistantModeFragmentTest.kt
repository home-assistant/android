package io.homeassistant.companion.android.modes

import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.modes.HomeAssistantModeManager
import io.homeassistant.companion.android.di.ServerManagerModule
import io.homeassistant.companion.android.settings.SettingsActivity
import io.homeassistant.companion.android.settings.SettingsFragment
import io.homeassistant.companion.android.testing.unit.seedFakeAndroidId
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

private const val MODES_SECTION = "home_assistant_mode_category"
private const val MODES_ROW = "home_assistant_mode"

/** Tests how the settings drive the switch of the mode through the activity's lifecycle and app lock. */
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@UninstallModules(ServerManagerModule::class)
@HiltAndroidTest
class HomeAssistantModeFragmentTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private var hasAccess = false
    private var added = false

    @BindValue
    @JvmField
    val appLockStateManager: AppLockStateManager = mockk(relaxUnitFun = true) {
        coEvery { isAppLocked(any()) } returns false
        coEvery { isAppLockEnabled(any()) } returns false
    }

    // Without a server, so nothing opens the database
    @BindValue
    @JvmField
    val serverManager: ServerManager = mockk(relaxed = true) {
        every { serversFlow } returns flowOf(emptyList())
        coEvery { servers() } returns emptyList()
    }

    @BindValue
    @JvmField
    val homeAssistantModeManager: HomeAssistantModeManager = mockk {
        every { isSupported() } returns true
        coEvery { hasAccess() } answers { hasAccess }
        coEvery { getState() } answers { state() }
        coEvery { add() } answers {
            added = hasAccess
            added
        }
    }

    private fun state() = if (hasAccess) HomeAssistantModeManager.State(added = added, enabled = added, active = false) else null

    /** Activities started by the test, closed after it so their work ends before the test environment does. */
    private val activities = mutableListOf<ActivityController<*>>()

    @After
    fun tearDown() {
        activities.forEach { it.close() }
    }

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<Context>().seedFakeAndroidId()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun launch(): ActivityController<SettingsActivity> = Robolectric.buildActivity(
        SettingsActivity::class.java,
        SettingsActivity.newInstance(ApplicationProvider.getApplicationContext(), SettingsActivity.Deeplink.HomeAssistantMode),
    ).setup().also { activities += it }.also {
        idle()
        it.windowFocusChanged(true)
        idle()
    }

    /** Opens the settings list, where the Modes row is, instead of the Modes screen itself. */
    private fun launchSettingsList(): ActivityController<SettingsActivity> = Robolectric.buildActivity(
        SettingsActivity::class.java,
        SettingsActivity.newInstance(ApplicationProvider.getApplicationContext()),
    ).setup().also { activities += it }.also {
        idle()
        it.windowFocusChanged(true)
        idle()
    }

    private fun ActivityController<SettingsActivity>.content() = get().supportFragmentManager.findFragmentById(R.id.content)

    private fun ActivityController<SettingsActivity>.clickModesRow() {
        val row = checkNotNull((content() as PreferenceFragmentCompat).findPreference<Preference>(MODES_ROW))
        checkNotNull(row.onPreferenceClickListener).onPreferenceClick(row)
        idle()
    }

    private fun modeSwitch() = composeRule.onNodeWithText(
        ApplicationProvider.getApplicationContext<Context>().getString(commonR.string.home_assistant_mode_title),
    )

    @Test
    fun `Given the state of the mode not read yet when the settings open then the switch waits for it`() {
        hasAccess = true
        added = true
        val read = CompletableDeferred<HomeAssistantModeManager.State?>()
        coEvery { homeAssistantModeManager.getState() } coAnswers { read.await() }

        launch()

        modeSwitch().assertDoesNotExist()
        read.complete(state())
        idle()
        modeSwitch().assertIsEnabled().assertIsOn()
    }

    @Test
    fun `Given no access when the switch is turned on then access is requested and the mode added once unlocked after returning`() {
        val settings = launch()

        modeSwitch().performClick()
        idle()
        assertEquals(
            Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
            shadowOf(settings.get()).nextStartedActivity?.action,
        )

        // Android's settings take the window focus, which only comes back after the settings are resumed
        settings.pause().windowFocusChanged(false).stop()
        hasAccess = true
        settings.restart().resume()
        idle()
        coVerify(exactly = 0) { homeAssistantModeManager.add() }
        // The activity authorizes the screen immediately, before its asynchronous session write finishes.
        val activeWrite = CompletableDeferred<Unit>()
        coEvery { appLockStateManager.setAppActive(any(), true) } coAnswers { activeWrite.await() }
        coEvery { appLockStateManager.isAppLocked(any()) } returns false andThen true
        settings.windowFocusChanged(true)
        idle()

        coVerify(exactly = 1) { homeAssistantModeManager.add() }
        modeSwitch().assertIsOn()
        activeWrite.complete(Unit)
    }

    @Test
    fun `Given the settings left while access is checked when the check ends then the mode is not changed`() {
        val settings = launch()
        val accessChecked = CompletableDeferred<Boolean>()
        coEvery { homeAssistantModeManager.hasAccess() } coAnswers { accessChecked.await() }

        modeSwitch().performClick()
        idle()
        settings.pause()
        accessChecked.complete(true)
        idle()

        assertNull(shadowOf(settings.get()).nextStartedActivity)
        coVerify(exactly = 0) { homeAssistantModeManager.add() }
        coEvery { homeAssistantModeManager.hasAccess() } answers { hasAccess }
        hasAccess = true
        settings.resume()
        settings.windowFocusChanged(true)
        idle()
        coVerify(exactly = 0) { homeAssistantModeManager.add() }
    }

    @Test
    fun `Given window focus lost during a toggle when access is granted then the mode is not changed`() {
        val settings = launch()
        val accessChecked = CompletableDeferred<Boolean>()
        coEvery { homeAssistantModeManager.hasAccess() } coAnswers { accessChecked.await() }
        modeSwitch().performClick()
        idle()

        settings.windowFocusChanged(false)
        idle()
        accessChecked.complete(true)
        idle()

        coVerify(exactly = 0) { homeAssistantModeManager.add() }
    }

    @Test
    fun `Given a change waiting for access when the settings are recreated then it is made once unlocked`() {
        val settings = launch()
        modeSwitch().performClick()
        idle()

        hasAccess = true
        settings.recreate()
        idle()
        settings.windowFocusChanged(true)
        idle()

        coVerify(exactly = 1) { homeAssistantModeManager.add() }
        modeSwitch().assertIsOn()
    }

    @Test
    fun `Given focus returns before resume when Settings resume then the lock is checked only once`() {
        val settings = launch()
        settings.pause().windowFocusChanged(false)
        idle()
        var checks = 0
        coEvery { appLockStateManager.isAppLocked(any()) } answers {
            checks++
            false
        }

        settings.windowFocusChanged(true)
        idle()
        settings.resume()
        idle()

        assertEquals(1, checks)
        modeSwitch().assertIsEnabled()
    }

    @Test
    fun `Given a pause that leaves the window focused when the settings resume then the switch is available again`() {
        hasAccess = true
        val settings = launch()
        modeSwitch().assertIsEnabled()

        settings.pause()
        idle()
        settings.resume()
        idle()

        modeSwitch().assertIsEnabled()
    }

    @Test
    fun `Given Android rejects the mode when the switch is turned on then the screen says so`() {
        hasAccess = true
        coEvery { homeAssistantModeManager.add() } returns false
        launch()

        modeSwitch().performClick()
        idle()

        composeRule.onNodeWithText(
            ApplicationProvider.getApplicationContext<Context>().getString(commonR.string.home_assistant_mode_add_failed),
        ).assertExists()
        modeSwitch().assertIsOff()
    }

    @Test
    fun `Given the app locked when the Modes screen opens then the switch is unavailable`() {
        coEvery { appLockStateManager.isAppLocked(any()) } returns true
        launch()

        modeSwitch().assertDoesNotExist()
        coVerify(exactly = 0) { homeAssistantModeManager.add() }
    }

    @Test
    fun `Given a pending change when an obsolete lock check returns then the change waits for the current check`() {
        val settings = launch()
        modeSwitch().performClick()
        idle()
        settings.pause().windowFocusChanged(false).stop().restart().resume()
        idle()
        hasAccess = true

        val obsoleteCheck = CompletableDeferred<Boolean>()
        val currentCheck = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers {
            withContext(NonCancellable) { obsoleteCheck.await() }
        }
        settings.windowFocusChanged(true)
        idle()

        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { currentCheck.await() }
        settings.windowFocusChanged(false).windowFocusChanged(true)
        idle()
        obsoleteCheck.complete(false)
        idle()
        coVerify(exactly = 0) { homeAssistantModeManager.add() }

        currentCheck.complete(false)
        idle()
        coVerify(exactly = 1) { homeAssistantModeManager.add() }
    }

    @Test
    fun `Given a device with Modes when the settings list opens then its Modes section is shown and its row opens the screen`() {
        val settings = launchSettingsList()
        val settingsList = settings.content() as PreferenceFragmentCompat

        assertTrue(checkNotNull(settingsList.findPreference<PreferenceCategory>(MODES_SECTION)).isVisible)
        settings.clickModesRow()

        assertTrue(settings.content() is HomeAssistantModeFragment)
    }

    @Test
    fun `Given a device without Modes when the settings list opens then its Modes section is hidden`() {
        every { homeAssistantModeManager.isSupported() } returns false
        val settingsList = launchSettingsList().content() as PreferenceFragmentCompat

        assertFalse(checkNotNull(settingsList.findPreference<PreferenceCategory>(MODES_SECTION)).isVisible)
    }

    @Test
    fun `Given the app locked when the Modes row is clicked then the screen does not open`() {
        coEvery { appLockStateManager.isAppLocked(any()) } returns true
        val settings = launchSettingsList()

        settings.clickModesRow()

        assertTrue(settings.content() is SettingsFragment)
    }
}

package io.homeassistant.companion.android.settings

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.Switch
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.Toolbar
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.applock.SettingsLock
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.authentication.AppLockChanges
import io.homeassistant.companion.android.testing.unit.seedFakeAndroidId
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Duration
import java.util.concurrent.Executor
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import org.robolectric.shadows.ShadowBiometricPrompt
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class SettingsActivityTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // Own and dispose the recomposers of dynamically attached Settings fields and recovery dialogs.
    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private var appLocked = true
    private var appLockEnabled = true
    private var revision = 0L
    private val changes = mockk<AppLockChanges> {
        every { current } answers { revision }
        coEvery { awaitStable() } answers { revision }
    }
    private val policies = MutableSharedFlow<SettingsLock>(extraBufferCapacity = 1)

    @BindValue
    @JvmField
    val appLockStateManager: AppLockStateManager = mockk(relaxUnitFun = true) {
        every { changes } returns this@SettingsActivityTest.changes
        coEvery { activeServerId() } returns 1
        every { settingsLockFlow(any()) } returns policies
        coEvery { isAppLocked(any()) } answers { appLocked }
        coEvery { isAppLockEnabled(any()) } answers { appLockEnabled }
    }

    /** Activities started by the test, closed after it so their work ends before the test environment does. */
    private val activities = mutableListOf<ActivityController<*>>()

    @After
    fun tearDown() {
        activities.forEach { it.close() }
        activities.clear()
        shadowOf(Looper.getMainLooper()).idle()
        clearMocks(appLockStateManager, changes)
    }

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<Context>().seedFakeAndroidId()
    }

    /**
     * Opens the settings with the window focus, as on a device, and without a settings screen in them: a saved state
     * opens none, which these tests do not need.
     */
    private fun launch(): ActivityController<SettingsActivity> = Robolectric.buildActivity(
        SettingsActivity::class.java,
        SettingsActivity.newInstance(ApplicationProvider.getApplicationContext()),
    ).setup(Bundle()).windowFocusChanged(true).also { activities += it }

    /** @return whether a touch reaches a view over the whole settings */
    private fun touchReachesSettings(activity: SettingsActivity): Boolean {
        var touched = false
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(
            View(activity).apply {
                setOnTouchListener { _, _ ->
                    touched = true
                    true
                }
            },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        shadowOf(Looper.getMainLooper()).idle()

        val now = SystemClock.uptimeMillis()
        val touch = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 300f, 0)
        activity.dispatchTouchEvent(touch)
        touch.recycle()
        return touched
    }

    /** @return whether a mouse wheel scrolls a view over the whole settings */
    private fun scrollReachesSettings(activity: SettingsActivity): Boolean {
        var scrolled = false
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(
            View(activity).apply {
                setOnGenericMotionListener { _, _ ->
                    scrolled = true
                    true
                }
            },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        shadowOf(Looper.getMainLooper()).idle()

        val now = SystemClock.uptimeMillis()
        val pointer = MotionEvent.PointerProperties().apply { id = 0 }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = 10f
            y = 300f
            setAxisValue(MotionEvent.AXIS_VSCROLL, -1f)
        }
        val scroll = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(pointer), arrayOf(coordinates),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
        )
        activity.dispatchGenericMotionEvent(scroll)
        scroll.recycle()
        return scrolled
    }

    /** @return whether accessibility services, which act without touches, see a view of the settings */
    private fun accessibilityReachesSettings(activity: SettingsActivity): Boolean {
        val setting = View(activity).apply { contentDescription = "A setting" }
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(setting)
        shadowOf(Looper.getMainLooper()).idle()
        return setting.isImportantForAccessibility
    }

    @Test
    fun `Given app lock off when the settings leave and come back then nothing is hidden or blocked`() {
        appLocked = false
        appLockEnabled = false
        val settings = launch()
        val activity = settings.get()
        val setting = View(activity).apply { contentDescription = "A setting" }
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(setting)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(setting.isImportantForAccessibility)

        // Also while the setting is being read again: what was read before still holds
        coEvery { appLockStateManager.isAppLockEnabled(any()) } coAnswers { awaitCancellation() }
        settings.windowFocusChanged(true)
        settings.pause()
        assertTrue(setting.isImportantForAccessibility)

        settings.resume()
        assertTrue(setting.isImportantForAccessibility)
        assertTrue(touchReachesSettings(activity))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `Given the app lock setting read or not when the settings open then they are only in Recents once it is read as off`() {
        val reading = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLockEnabled(any()) } coAnswers { reading.await() }
        val window = launch().get().window
        assertEquals(
            WindowManager.LayoutParams.FLAG_SECURE,
            window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE,
        )

        reading.complete(false)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
    }

    @Test
    fun `Given app lock off when the settings come back then the lock is not read`() {
        appLockEnabled = false
        val settings = launch()
        clearMocks(appLockStateManager, answers = false)

        settings.pause().resume()
        shadowOf(Looper.getMainLooper()).idle()

        coVerify(exactly = 0) { appLockStateManager.isAppLocked(any()) }
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given app lock on and the app unlocked when the settings leave then accessibility services stop seeing them`() {
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val setting = View(activity).apply { contentDescription = "A setting" }
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(setting)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(setting.isImportantForAccessibility)

        settings.pause()
        assertFalse(setting.isImportantForAccessibility)
    }

    @Test
    fun `Given the app locked or not when accessibility services look at the settings then they only see them unlocked`() {
        appLocked = true
        val locked = launch().get()
        assertFalse(accessibilityReachesSettings(locked))
        assertFalse(locked.findViewById<View>(R.id.blurView).isImportantForAccessibility)

        appLocked = false
        assertTrue(accessibilityReachesSettings(launch().get()))
    }

    @Test
    fun `Given the app locked when touching the settings then the touch does not reach them`() {
        appLocked = true

        assertFalse(touchReachesSettings(launch().get()))
    }

    @Test
    fun `Given the app not locked when touching the settings then the touch reaches them`() {
        appLocked = false

        assertTrue(touchReachesSettings(launch().get()))
    }

    @Test
    fun `Given the lock not read yet when the settings open then a touch does not reach them`() {
        lockCheckNeverEnds()

        assertFalse(touchReachesSettings(launch().get()))
    }

    @Test
    fun `Given unlocked settings left when they come back before the lock is read then a touch does not reach them`() {
        appLocked = false
        val settings = launch()
        lockCheckNeverEnds()

        settings.pause().resume()

        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given unlocked settings that were not left when their window regains focus then they stay in reach while the lock is checked`() {
        appLocked = false
        val settings = launch()
        settings.windowFocusChanged(false)
        lockCheckNeverEnds()
        settings.windowFocusChanged(true)

        assertTrue(accessibilityReachesSettings(settings.get()))
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given a pause that leaves the window focused when the settings resume unlocked then the app is marked active`() {
        appLocked = false
        val settings = launch()
        shadowOf(Looper.getMainLooper()).idle()
        clearMocks(appLockStateManager, answers = false)

        settings.pause().resume()
        shadowOf(Looper.getMainLooper()).idle()

        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), setOf(1)) }
    }

    @Test
    fun `Given the app unlocked when the settings come back without the window focus then they wait for it`() {
        appLocked = false
        val settings = launch()
        shadowOf(Looper.getMainLooper()).idle()
        settings.windowFocusChanged(false)
        clearMocks(appLockStateManager, answers = false)

        settings.pause().resume()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(touchReachesSettings(settings.get()))
        assertFalse(accessibilityReachesSettings(settings.get()))
        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), setOf(1)) }

        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(touchReachesSettings(settings.get()))
        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), setOf(1)) }
    }

    @Test
    fun `Given app lock off when the settings open without the window focus then they are in reach`() {
        appLockEnabled = false
        val settings = Robolectric.buildActivity(
            SettingsActivity::class.java,
            SettingsActivity.newInstance(ApplicationProvider.getApplicationContext()),
        ).setup(Bundle()).also { activities += it }
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(settings.get().hasWindowFocus())
        assertTrue(touchReachesSettings(settings.get()))
        assertTrue(accessibilityReachesSettings(settings.get()))
    }

    @Test
    fun `Given app lock on or off when the settings are left then a text field only keeps the focus with it off`() {
        appLocked = false
        val lockOn = launch()
        val lockOnField = EditText(lockOn.get()).apply { isFocusableInTouchMode = true }
        lockOn.get().findViewById<ViewGroup>(R.id.content_full_screen).addView(lockOnField)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(lockOnField.requestFocus())
        lockOn.pause()
        assertFalse(lockOnField.isFocused)

        appLockEnabled = false
        val lockOff = launch()
        val lockOffField = EditText(lockOff.get()).apply { isFocusableInTouchMode = true }
        lockOff.get().findViewById<ViewGroup>(R.id.content_full_screen).addView(lockOffField)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(lockOffField.requestFocus())
        lockOff.pause().resume()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(lockOffField.isFocused)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `Given a check of the app lock setting cancelled by leaving when it answers off then the settings are still hidden`() {
        appLocked = false
        val settings = launch()
        val setting = View(settings.get()).apply { contentDescription = "A setting" }
        settings.get().findViewById<ViewGroup>(R.id.content_full_screen).addView(setting)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(setting.isImportantForAccessibility)
        // Even if a cancelled read returns a fallback value, it must not publish it.
        val pending = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLockEnabled(any()) } coAnswers { awaitLikeTheManager(pending) }

        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        settings.pause()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(setting.isImportantForAccessibility)
        // Nor did the cancelled read take the settings back into the Recents screenshot
        assertEquals(
            WindowManager.LayoutParams.FLAG_SECURE,
            settings.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE,
        )
    }

    @Test
    fun `Given unlocked settings when another screen of the same server opens then the lock is not checked again`() {
        appLocked = false
        val settings = launch()
        clearMocks(appLockStateManager, answers = false)

        settings.get().supportFragmentManager.commit {
            add(R.id.content, Fragment())
            addToBackStack(null)
        }
        shadowOf(Looper.getMainLooper()).idle()

        coVerify(exactly = 0) { appLockStateManager.isAppLockEnabled(any()) }
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given app lock was just enabled when checking the session then settings are already covered`() {
        appLockEnabled = false
        val settings = launch()
        assertTrue(touchReachesSettings(settings.get()))

        settings.windowFocusChanged(false)
        appLockEnabled = true
        lockCheckNeverEnds()
        settings.windowFocusChanged(true)

        assertFalse(touchReachesSettings(settings.get()))
        assertFalse(accessibilityReachesSettings(settings.get()))
    }

    @Test
    fun `Given settings in reach when a check after a focus change finds the app locked then they are covered`() {
        appLocked = false
        val settings = launch()
        assertTrue(touchReachesSettings(settings.get()))

        // The session ran out while the settings stayed on screen, behind a dialog for example
        appLocked = true
        settings.windowFocusChanged(false).windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(touchReachesSettings(settings.get()))
        assertFalse(accessibilityReachesSettings(settings.get()))
    }

    @Test
    fun `Given a focused Compose text field when the settings are left with app lock on then it loses the focus`() {
        appLocked = false
        val settings = launch()
        val field = FocusRequester()
        var focused = false
        val composeView = ComposeView(settings.get()).apply {
            setContent {
                BasicTextField(
                    state = rememberTextFieldState(),
                    modifier = Modifier.size(48.dp).focusRequester(field).onFocusChanged { focused = it.isFocused },
                )
            }
        }
        settings.get().findViewById<ViewGroup>(R.id.content_full_screen).addView(composeView)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        field.requestFocus()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertTrue(focused)

        settings.pause()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

        assertFalse(focused)
    }

    @Test
    fun `Given the settings covered or not when a text field asks for the focus then it only gets it uncovered`() {
        appLocked = false
        val settings = launch()
        val textField = EditText(settings.get()).apply { isFocusableInTouchMode = true }
        settings.get().findViewById<ViewGroup>(R.id.content_full_screen).addView(textField)
        shadowOf(Looper.getMainLooper()).idle()

        lockCheckNeverEnds()
        settings.pause().resume()
        assertFalse(textField.requestFocus())
        assertFalse(textField.isFocused)

        coEvery { appLockStateManager.isAppLocked(any()) } answers { appLocked }
        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(textField.requestFocus())
    }

    @Test
    fun `Given the unlock prompt on top when authentication succeeds then the settings are in reach before the focus is back`() {
        val settings = launch()
        settings.windowFocusChanged(false)
        clearMocks(appLockStateManager, answers = false)

        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()

        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), setOf(1)) }
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given the app locked or not when scrolling with a mouse wheel then the settings only scroll unlocked`() {
        appLocked = true
        assertFalse(scrollReachesSettings(launch().get()))

        appLocked = false
        assertTrue(scrollReachesSettings(launch().get()))
    }

    @Test
    fun `Given settings have paused when authentication succeeds then the session stays inactive`() {
        val settings = launch()
        shadowOf(Looper.getMainLooper()).idle()
        settings.pause()
        clearMocks(appLockStateManager, answers = false)

        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()

        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), setOf(1)) }
        assertFalse(accessibilityReachesSettings(settings.get()))

        settings.stop().restart().resume()
        shadowOf(Looper.getMainLooper()).idle()
        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), setOf(1)) }
    }

    @Test
    fun `Given focus returns before a prompt error then a retry dialog appears over locked Settings`() {
        val settings = launch()
        shadowOf(Looper.getMainLooper()).idle()
        settings.windowFocusChanged(false).windowFocusChanged(true)

        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE, "Unavailable")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

        assertNull(ShadowBiometricPrompt.getCurrentPrompt())
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
        assertFalse(touchReachesSettings(settings.get()))
        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), setOf(1)) }
    }

    @Test
    fun `Given a dialog owned by the authenticator when locked then it stays in reach`() {
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        val fragments = settings.get().supportFragmentManager.fragments
        val challenge = fragments.filterIsInstance<SettingsPromptFragment>().single()
        // Model an AndroidX fingerprint dialog hosted by the authentication fragment.
        val prompt = DialogFragment()
        prompt.showNow(challenge.childFragmentManager, null)
        main.idle()
        assertTrue(prompt.requireDialog().isShowing)
        assertFalse(touchReachesSettings(settings.get()))
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        main.idle()
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given rotation during unlock when Settings resume then only the new challenge can open the window`() {
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        val old = checkNotNull(ShadowBiometricPrompt.getCurrentPrompt())
        settings.recreate().windowFocusChanged(true)
        main.idle()

        assertFalse(touchReachesSettings(settings.get()))
        assertTrue(old !== checkNotNull(ShadowBiometricPrompt.getCurrentPrompt()))
        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), setOf(1)) }
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        main.idle()
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given a queued server challenge when pausing before the commit then no stale prompt launches`() {
        appLockEnabled = false
        val settings = launch()
        val activity = settings.get()
        Shadow.extract<ShadowBiometricManager>(activity.getSystemService(BiometricManager::class.java))
            .setCanAuthenticate(true)
        activity.requestAuthentication("Server", { error("Expected authentication") }) { error("Stale challenge") }
        settings.pause().stop().restart().resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(ShadowBiometricPrompt.getCurrentPrompt())
        assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
        assertTrue(touchReachesSettings(activity))
    }

    @Test
    fun `Given saved state when a preference requests authentication then no transaction is committed`() {
        appLockEnabled = false
        val settings = launch()
        settings.pause().saveInstanceState(Bundle())
        assertTrue(settings.get().supportFragmentManager.isStateSaved)
        settings.get().requestAuthentication("Server", { error("Unexpected unavailable") }) { error("Unexpected result") }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(ShadowBiometricPrompt.getCurrentPrompt())
    }

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given an interrupted server challenge when Settings are unlocked then no lock dialog appears`() {
        appLockEnabled = false
        val settings = launch()
        val activity = settings.get()
        Shadow.extract<ShadowBiometricManager>(activity.getSystemService(BiometricManager::class.java))
            .setCanAuthenticate(true)
        val main = shadowOf(Looper.getMainLooper())
        var called = false
        activity.requestAuthentication("Server", { error("Expected authentication") }) { called = true }
        main.idle()
        checkNotNull(ShadowBiometricPrompt.getCurrentPrompt())
        activity.requestAuthentication("Busy", { error("Busy is not unavailable") }) { called = true }
        settings.windowFocusChanged(false).pause().stop().restart().resume().windowFocusChanged(true)
        main.idleFor(Duration.ofMillis(100))
        assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
        assertTrue(touchReachesSettings(activity))
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Late")
        main.idle()
        assertFalse(called)
        assertFalse(activity.isFinishing)
        activity.requestAuthentication("New request", { error("Expected authentication") }) { called = true }
        main.idle()
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        main.idle()
        assertTrue(called)
    }

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given a stopped prompt when the window no longer needs a lock then a server can authenticate`() {
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        settings.windowFocusChanged(false).pause().stop()
        appLockEnabled = false
        settings.restart().resume().windowFocusChanged(true)
        main.idle()
        val activity = settings.get()
        Shadow.extract<ShadowBiometricManager>(activity.getSystemService(BiometricManager::class.java))
            .setCanAuthenticate(true)
        var called = false
        activity.requestAuthentication("Server", { error("Expected authentication") }) { called = true }
        main.idle()
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        main.idle()
        assertTrue(called)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun `Given the unlock prompt on top when app lock is turned off then cancelling it keeps Settings open`() {
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        checkNotNull(ShadowBiometricPrompt.getCurrentPrompt())
        settings.windowFocusChanged(false)

        appLockEnabled = false
        assertTrue(policies.tryEmit(SettingsLock(1, null, activeEnabled = false, visibleEnabled = false)))
        main.idle()
        ShadowBiometricPrompt.getCurrentPrompt()?.let {
            ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "No")
        }
        main.idle()

        assertFalse(settings.get().isFinishing)
        settings.windowFocusChanged(true)
        main.idle()
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given an interrupted prompt that never calls back then recovery remains available`() {
        val settings = launch()
        shadowOf(Looper.getMainLooper()).idle()
        settings.windowFocusChanged(false).pause().stop().restart().resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given stopped settings when biometric success arrives before restart then a session is not opened`() {
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        settings.windowFocusChanged(false).pause().stop()
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        main.idle()

        settings.restart().resume().windowFocusChanged(true)
        main.idle()

        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), setOf(1)) }
        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given a stopped biometric prompt when locked settings return then the user can authenticate again`() {
        val settings = launch()
        shadowOf(Looper.getMainLooper()).idle()
        settings.pause().stop().restart().resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(touchReachesSettings(settings.get()))

        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `Given a cancelled PIN when Settings resume then the user can choose retry instead of a prompt loop`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        val activity = shadowOf(settings.get())
        val credential = activity.nextStartedActivityForResult.intent
        // An unrelated lock write while the PIN screen is open must not lose the locked state
        revision++
        settings.windowFocusChanged(false).pause().stop().restart()
        activity.receiveResult(credential, Activity.RESULT_CANCELED, Intent())
        main.idle()
        settings.resume().windowFocusChanged(true)
        main.idleFor(Duration.ofMillis(100))
        assertNull(activity.nextStartedActivityForResult)
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `Given device credentials confirmed during the return when settings resume then the session opens`() = verifyCredentialReturn(resultBeforeRestart = false)

    @Test
    @Config(sdk = [Build.VERSION_CODES.O_MR1])
    fun `Given a PIN result queued before restart when settings resume then the session opens`() = verifyCredentialReturn(resultBeforeRestart = true)

    private fun verifyCredentialReturn(resultBeforeRestart: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        coEvery { appLockStateManager.setSessions(any(), setOf(1)) } answers { appLocked = false }
        val settings = launch()
        shadowOf(Looper.getMainLooper()).idle()
        val activity = shadowOf(settings.get())
        val credential = activity.nextStartedActivityForResult.intent
        settings.pause().stop()
        if (!resultBeforeRestart) settings.restart()
        activity.receiveResult(credential, Activity.RESULT_OK, Intent())
        shadowOf(Looper.getMainLooper()).idle()
        if (resultBeforeRestart) settings.restart()
        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), setOf(1)) }

        settings.resume()
        shadowOf(Looper.getMainLooper()).idle()
        coVerify(atLeast = 1) { appLockStateManager.setSessions(any(), setOf(1)) }
        assertTrue(touchReachesSettings(settings.get()))
    }

    /** Simulates a cancelled read returning a fallback value instead of propagating cancellation. */
    private suspend fun awaitLikeTheManager(answer: CompletableDeferred<Boolean>): Boolean = try {
        answer.await()
    } catch (e: CancellationException) {
        false
    }

    private fun lockCheckNeverEnds() {
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { awaitCancellation() }
    }

    private fun pressKey(activity: SettingsActivity, keyCode: Int) {
        activity.window.callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        activity.window.callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun addFocusedSetting(activity: SettingsActivity): Switch {
        val setting = Switch(activity).apply { isFocusableInTouchMode = true }
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(setting)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(setting.requestFocus())
        return setting
    }

    @Test
    fun `Given a focused setting when the settings come back locked then a key reaches it only once unlocked`() {
        appLocked = false
        val settings = launch()
        val setting = addFocusedSetting(settings.get())

        appLocked = true
        settings.pause().resume()
        pressKey(settings.get(), KeyEvent.KEYCODE_ENTER)
        assertFalse(setting.isChecked)

        appLocked = false
        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(setting.isFocused)
        pressKey(settings.get(), KeyEvent.KEYCODE_ENTER)
        assertTrue(setting.isChecked)
    }

    @Test
    fun `Given an overflow action when Menu is pressed then the toolbar only opens while unlocked`() {
        val settings = launch()
        val activity = settings.get()
        val toolbar = activity.findViewById<Toolbar>(R.id.toolbar)
        toolbar.menu.add("Test action").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)

        pressKey(activity, KeyEvent.KEYCODE_MENU)
        assertFalse(toolbar.isOverflowMenuShowing)

        appLocked = false
        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        pressKey(activity, KeyEvent.KEYCODE_MENU)
        assertTrue(toolbar.isOverflowMenuShowing)

        settings.pause()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(toolbar.isOverflowMenuShowing)
    }

    @Test
    fun `Given settings locked when volume or media keys are pressed then Android can handle them`() {
        val activity = launch().get()

        assertFalse(activity.window.callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
        assertFalse(activity.window.callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)))
    }

    @Test
    fun `Given a keyboard shortcut when its key is pressed then only unlocked settings leave it to Android`() {
        appLocked = false
        val settings = launch()
        val callback = settings.get().window.callback
        val now = SystemClock.uptimeMillis()
        val shortcut = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_K, 0, KeyEvent.META_CTRL_ON)
        // Android tries a key as a shortcut only when nothing took it as a key
        assertFalse(callback.dispatchKeyEvent(shortcut))

        appLocked = true
        settings.pause().resume()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(callback.dispatchKeyEvent(shortcut))
    }

    @Test
    fun `Given settings locked when Back is pressed then it still navigates`() {
        val activity = launch().get()
        var backPressed = false
        activity.onBackPressedDispatcher.addCallback(
            activity,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    backPressed = true
                }
            },
        )

        pressKey(activity, KeyEvent.KEYCODE_BACK)

        assertTrue(backPressed)
    }

    @Test
    fun `Given the settings left while the focus check runs when it ends then the app is not marked active`() {
        appLocked = false
        val settings = launch()
        clearMocks(appLockStateManager, answers = false)
        val lockChecked = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { awaitLikeTheManager(lockChecked) }

        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        settings.pause()
        lockChecked.complete(false)
        shadowOf(Looper.getMainLooper()).idle()

        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), setOf(1)) }
        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given an obsolete locked result when it arrives after an unlocked result then settings stay interactive`() {
        appLocked = false
        val settings = launch()
        lateinit var oldCheck: Continuation<Boolean>
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { suspendCoroutine { oldCheck = it } }

        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        settings.pause()
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        settings.resume()
        shadowOf(Looper.getMainLooper()).idle()
        oldCheck.resume(true)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given the second Compose setting focused when settings return then it keeps focus`() {
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val secondSetting = FocusRequester()
        var secondFocused = false
        val composeView = ComposeView(activity).apply {
            setContent {
                Column {
                    Box(Modifier.size(48.dp).focusable())
                    Box(
                        Modifier
                            .size(48.dp)
                            .focusRequester(secondSetting)
                            .onFocusChanged { secondFocused = it.isFocused }
                            .focusable(),
                    )
                }
            }
        }
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(composeView)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        secondSetting.requestFocus()
        assertTrue(secondFocused)

        settings.pause().resume()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

        assertTrue(secondFocused)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `Given app lock off when it is enabled while paused then settings are covered before resuming`() {
        appLockEnabled = false
        val settings = launch()
        assertTrue(touchReachesSettings(settings.get()))
        settings.pause()
        appLockEnabled = true
        assertTrue(policies.tryEmit(SettingsLock(1, null, activeEnabled = true, visibleEnabled = false)))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(accessibilityReachesSettings(settings.get()))
        assertTrue(settings.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        settings.resume()
        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `Given app lock off when a lock write lands just before leaving then Settings stay in reach but out of Recents`() {
        appLockEnabled = false
        val settings = launch()
        assertTrue(touchReachesSettings(settings.get()))

        revision++
        settings.pause()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(settings.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        // The write may concern another server: only its observer can tell, and it covers Settings when needed
        assertTrue(accessibilityReachesSettings(settings.get()))
    }

    @Test
    fun `Given a stale disabled read when the preference changes then its late result cannot uncover settings`() {
        appLockEnabled = false
        val settings = launch()
        assertTrue(touchReachesSettings(settings.get()))
        lateinit var stale: Continuation<Boolean>
        coEvery { appLockStateManager.isAppLockEnabled(any()) } coAnswers { suspendCoroutine { stale = it } }
        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns true
        assertTrue(policies.tryEmit(SettingsLock(1, null, activeEnabled = true, visibleEnabled = false)))
        shadowOf(Looper.getMainLooper()).idle()
        stale.resume(false)
        assertFalse(touchReachesSettings(settings.get()))
        assertFalse(accessibilityReachesSettings(settings.get()))
    }

    @Test
    fun `Given lock off after a full stop when the read is pending then input and accessibility focus survive`() {
        appLockEnabled = false
        val settings = launch()
        val activity = settings.get()
        val field = EditText(activity)
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(field)
        assertTrue(field.requestFocus())
        settings.windowFocusChanged(false).pause().stop()
        coEvery { appLockStateManager.isAppLockEnabled(any()) } coAnswers { awaitCancellation() }
        settings.restart().resume().windowFocusChanged(true)
        assertTrue(field.hasFocus())
        assertTrue(field.isImportantForAccessibility)
        assertTrue(touchReachesSettings(activity))
    }

    @Test
    fun `Given a press when Settings lock then the target receives one cancellation and no release`() {
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val events = mutableListOf<Int>()
        val target = View(activity).apply {
            setOnTouchListener { _, event ->
                events += event.actionMasked
                true
            }
        }
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(target)
        shadowOf(Looper.getMainLooper()).idle()
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 300f, 0)
        activity.dispatchTouchEvent(event)
        settings.pause().resume()
        event.action = MotionEvent.ACTION_UP
        activity.dispatchTouchEvent(event)
        event.recycle()
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), events)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `Given lock enabled while stopped when the preference read is pending then settings stay protected`() {
        verifyProtectionBeforePreferenceRead(stop = true)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `Given lock enabled during a pause without stopping when resuming before the observer then settings stay protected`() {
        verifyProtectionBeforePreferenceRead(stop = false)
    }

    private fun verifyProtectionBeforePreferenceRead(stop: Boolean) {
        appLockEnabled = false
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        assertTrue(touchReachesSettings(activity))
        settings.windowFocusChanged(false).pause()
        if (stop) settings.stop()
        appLockEnabled = true
        revision++
        appLocked = true
        val read = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLockEnabled(any()) } coAnswers { read.await() }
        if (stop) settings.restart()
        settings.resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(touchReachesSettings(activity))
        assertFalse(accessibilityReachesSettings(activity))
        assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        read.complete(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(touchReachesSettings(activity))
        assertFalse(accessibilityReachesSettings(activity))
        assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    @Test
    fun `Given lock disabled while stopped when the new preference is read then settings are accessible`() {
        appLocked = false
        val settings = launch()
        assertTrue(touchReachesSettings(settings.get()))
        settings.windowFocusChanged(false).pause().stop()
        appLockEnabled = false
        val read = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLockEnabled(any()) } coAnswers { read.await() }
        settings.restart().resume().windowFocusChanged(true)
        assertFalse(touchReachesSettings(settings.get()))
        read.complete(false)
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given a stopped prompt canceled after focus returns then a new prompt unlocks settings`() = verifyRetry(true)

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given a stopped prompt canceled before focus returns then prompting waits for focus`() = verifyRetry(false)

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given a user cancellation between pause and stop then Settings offer recovery on return`() = verifyRecoveryAfterPauseCancellation(lockWrite = false)

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given an unrelated lock write and a cancellation between pause and stop then Settings offer recovery on return`() = verifyRecoveryAfterPauseCancellation(lockWrite = true)

    private fun verifyRecoveryAfterPauseCancellation(lockWrite: Boolean) {
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        if (lockWrite) revision++
        settings.windowFocusChanged(false).pause()
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Home")
        main.idle()
        settings.stop().restart().resume().windowFocusChanged(true)
        main.idleFor(Duration.ofMillis(100))
        assertFalse(settings.get().isFinishing)
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
    }

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given a late user cancellation after stop then recovery is offered without closing the app`() {
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        settings.windowFocusChanged(false).pause().stop().restart().resume().windowFocusChanged(true)
        main.idle()
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Late")
        main.idleFor(Duration.ofMillis(100))
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
        assertFalse(settings.get().isFinishing)
        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given a lock write during the prompt when its late cancellation arrives during the next check then recovery is offered`() {
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        revision++
        settings.windowFocusChanged(false).pause().stop().restart()
        val check = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { check.await() }
        settings.resume().windowFocusChanged(true)
        main.idle()

        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Late")
        main.idle()
        check.complete(true)
        main.idleFor(Duration.ofMillis(100))

        assertTrue(ShadowDialog.getLatestDialog()?.isShowing == true)
        assertFalse(settings.get().isFinishing)
        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given an abandoned prompt when tapping retry then a fresh challenge unlocks the same window`() {
        withRecovery { activity ->
            val old = checkNotNull(ShadowBiometricPrompt.getCurrentPrompt())
            compose.onNodeWithText(activity.getString(commonR.string.retry)).performClick()
            compose.waitForIdle()
            assertNotSame(old, checkNotNull(ShadowBiometricPrompt.getCurrentPrompt()))
            ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(activity.isFinishing)
            coVerify { appLockStateManager.setSessions(any(), setOf(1)) }
        }
    }

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given the retry dialog when the newly active server is not locked then the dialog closes and Settings open`() {
        withRecovery { activity ->
            val settings = activities.single()
            // On a device the dialog's own window takes the focus
            settings.windowFocusChanged(false)
            coEvery { appLockStateManager.activeServerId() } returns 2
            appLocked = false
            assertTrue(policies.tryEmit(SettingsLock(2, null, activeEnabled = true, visibleEnabled = false)))
            shadowOf(Looper.getMainLooper()).idle()

            compose.onNodeWithText(activity.getString(commonR.string.biometric_title)).assertDoesNotExist()
            settings.windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(activity.isFinishing)
            assertTrue(touchReachesSettings(activity))
        }
    }

    @Test
    @Config(shadows = [DelayedCancellationPrompt::class])
    fun `Given an abandoned prompt when tapping cancel then Settings finish without opening a session`() {
        withRecovery { activity ->
            compose.onNodeWithText(activity.getString(commonR.string.cancel)).performClick()
            assertTrue(activity.isFinishing)
            coVerify(exactly = 0) { appLockStateManager.setSessions(any(), any()) }
        }
    }

    private fun withRecovery(check: (SettingsActivity) -> Unit) {
        val settings = launch()
        shadowOf(Looper.getMainLooper()).idle()
        settings.windowFocusChanged(false).pause().stop().restart().resume().windowFocusChanged(true)
        compose.onNodeWithText(settings.get().getString(commonR.string.biometric_title)).assertIsDisplayed()
        check(settings.get())
    }

    private fun verifyRetry(earlyFocus: Boolean) {
        val settings = launch()
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        val oldPrompt = checkNotNull(ShadowBiometricPrompt.getCurrentPrompt())
        settings.windowFocusChanged(false).pause().stop().restart().resume()
        if (earlyFocus) settings.windowFocusChanged(true)
        main.idle()
        assertTrue(oldPrompt === ShadowBiometricPrompt.getCurrentPrompt())
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_CANCELED, "Interrupted")
        main.idle()
        assertFalse(touchReachesSettings(settings.get()))
        assertFalse(settings.get().isFinishing)
        if (!earlyFocus) {
            assertNull(ShadowBiometricPrompt.getCurrentPrompt())
            settings.windowFocusChanged(true)
            main.idle()
        }
        val fresh = checkNotNull(ShadowBiometricPrompt.getCurrentPrompt())
        assertTrue(oldPrompt !== fresh)
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        main.idle()
        assertTrue(touchReachesSettings(settings.get()))
        coVerify(atLeast = 1) { appLockStateManager.setSessions(any(), setOf(1)) }
    }
}

/** Keep the old prompt alive on stop so the test controls when the platform delivers cancellation. */
@Implements(BiometricPrompt::class)
internal class DelayedCancellationPrompt : ShadowBiometricPrompt() {
    @Implementation
    override fun authenticate(
        cancel: CancellationSignal,
        executor: Executor,
        callback: BiometricPrompt.AuthenticationCallback,
    ) {
        super.authenticate(CancellationSignal(), executor, callback)
    }
}

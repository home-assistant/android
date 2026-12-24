package io.homeassistant.companion.android.settings

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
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
import androidx.compose.ui.unit.dp
import androidx.fragment.app.commitNow
import androidx.preference.Preference
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.settings.assist.DefaultAssistantManager
import io.homeassistant.companion.android.settings.language.LanguagesProvider
import io.homeassistant.companion.android.settings.server.ServerSettingsFragment
import io.homeassistant.companion.android.testing.unit.seedFakeAndroidId
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Duration
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import org.robolectric.shadows.ShadowBiometricPrompt

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class SettingsActivityTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private var appLocked = true
    private var appLockEnabled = true
    private val appLockEnabledFlow = MutableStateFlow(true)
    private val secondaryLockEnabledFlow = MutableStateFlow(false)

    @BindValue
    @JvmField
    val appLockStateManager: AppLockStateManager = mockk(relaxUnitFun = true) {
        every { isAppLockEnabledFlow(null) } returns appLockEnabledFlow
        every { isAppLockEnabledFlow(2) } returns secondaryLockEnabledFlow
        coEvery { isAppLocked(any()) } answers { appLocked }
        coEvery { isAppLockEnabled(any()) } answers { appLockEnabled }
    }

    private val activities = mutableListOf<ActivityController<*>>()

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<Context>().seedFakeAndroidId()
    }

    @After
    fun tearDown() {
        activities.forEach { it.close() }
    }

    private fun launch(withFocus: Boolean = true): ActivityController<SettingsActivity> = Robolectric.buildActivity(
        SettingsActivity::class.java,
        SettingsActivity.newInstance(ApplicationProvider.getApplicationContext()),
    ).setup(Bundle()).apply {
        if (withFocus) windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
    }.also { activities += it }

    private fun lockCheckNeverEnds() {
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { awaitCancellation() }
    }

    private suspend fun awaitLikeManager(result: CompletableDeferred<Boolean>): Boolean = try {
        result.await()
    } catch (_: CancellationException) {
        false
    }

    private fun touchReachesSettings(activity: SettingsActivity): Boolean {
        var touched = false
        val container = activity.findViewById<ViewGroup>(R.id.content_full_screen)
        val probe = View(activity).apply {
            setOnTouchListener { _, _ ->
                touched = true
                true
            }
        }
        container.addView(probe, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        shadowOf(Looper.getMainLooper()).idle()
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        try {
            activity.dispatchTouchEvent(down)
        } finally {
            down.recycle()
            container.removeView(probe)
        }
        return touched
    }

    private fun scrollReachesSettings(activity: SettingsActivity): Boolean {
        var scrolled = false
        val container = activity.findViewById<ViewGroup>(R.id.content_full_screen)
        val probe = View(activity).apply {
            setOnGenericMotionListener { _, _ ->
                scrolled = true
                true
            }
        }
        container.addView(probe, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        shadowOf(Looper.getMainLooper()).idle()
        val now = SystemClock.uptimeMillis()
        val scroll = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 10f, 10f, 0).apply {
            source = InputDevice.SOURCE_MOUSE
        }
        try {
            activity.dispatchGenericMotionEvent(scroll)
        } finally {
            scroll.recycle()
            container.removeView(probe)
        }
        return scrolled
    }

    private fun accessibilityReachesSettings(activity: SettingsActivity): Boolean = activity.findViewById<View>(R.id.blurTarget).importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_AUTO

    private fun addFocusedView(activity: SettingsActivity): View = View(activity).apply {
        isFocusable = true
        isFocusableInTouchMode = true
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(this)
        shadowOf(Looper.getMainLooper()).idle()
        check(requestFocus()) { "Test view could not take focus" }
    }

    private fun pressKey(activity: SettingsActivity, keyCode: Int) {
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `Given lock check pending when Settings open then input, accessibility and Recents are protected until read`() {
        val enabledCheck = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLockEnabled(any()) } coAnswers { awaitLikeManager(enabledCheck) }
        appLocked = false

        val settings = launch()
        val activity = settings.get()

        assertFalse(touchReachesSettings(activity))
        assertFalse(accessibilityReachesSettings(activity))
        assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)

        enabledCheck.complete(false)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(touchReachesSettings(activity))
        assertTrue(accessibilityReachesSettings(activity))
        assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
    }

    @Test
    fun `Given Settings locked when touching, scrolling or pressing non-system keys then input is blocked`() {
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val focused = addFocusedView(activity)
        var keyReceived = false
        focused.setOnKeyListener { _, _, _ ->
            keyReceived = true
            true
        }
        val toolbar = activity.findViewById<Toolbar>(R.id.toolbar)
        toolbar.menu.add("Overflow").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)

        appLocked = true
        settings.pause().resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(touchReachesSettings(activity))
        assertFalse(scrollReachesSettings(activity))
        assertFalse(accessibilityReachesSettings(activity))

        pressKey(activity, KeyEvent.KEYCODE_ENTER)
        assertFalse(keyReceived)

        pressKey(activity, KeyEvent.KEYCODE_MENU)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(toolbar.isOverflowMenuShowing)

        // Unlock via biometric prompt -> input and Menu work again
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(touchReachesSettings(activity))
        assertTrue(scrollReachesSettings(activity))
        assertTrue(accessibilityReachesSettings(activity))
        pressKey(activity, KeyEvent.KEYCODE_ENTER)
        assertTrue(keyReceived)
        pressKey(activity, KeyEvent.KEYCODE_MENU)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(toolbar.isOverflowMenuShowing)
    }

    @Test
    fun `Given Settings locked when pressing Back or media keys then Android handles them`() {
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
        assertFalse(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
        assertFalse(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)))
    }

    @Test
    fun `Given app lock disabled when pausing and resuming then accessibility and text focus are preserved`() {
        appLockEnabled = false
        appLockEnabledFlow.value = false
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val textField = EditText(activity).apply { isFocusableInTouchMode = true }
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(textField)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(textField.requestFocus())

        lockCheckNeverEnds()
        settings.pause().resume()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(touchReachesSettings(activity))
        assertTrue(accessibilityReachesSettings(activity))
        assertTrue(textField.isFocused)
    }

    @Test
    fun `Given app lock enabled when pausing then Settings are covered, text input ends and non-text focus stays`() {
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val textField = EditText(activity).apply { isFocusableInTouchMode = true }
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(textField)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(textField.requestFocus())

        lockCheckNeverEnds()
        settings.pause()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(touchReachesSettings(activity))
        assertFalse(accessibilityReachesSettings(activity))
        assertFalse(textField.isFocused)
        // Newly requested focus is blocked while covered
        assertFalse(textField.requestFocus())

        // Non-text Compose focus is preserved across pause/resume
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        settings.resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        val secondSetting = FocusRequester()
        var secondFocused = false
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(
            ComposeView(activity).apply {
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
            },
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        secondSetting.requestFocus()
        assertTrue(secondFocused)

        settings.pause().resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertTrue(secondFocused)
    }

    @Test
    fun `Given a focused Compose text field when pausing with app lock on then it loses focus`() {
        appLocked = false
        val settings = launch()
        val field = FocusRequester()
        var focused = false
        settings.get().findViewById<ViewGroup>(R.id.content_full_screen).addView(
            ComposeView(settings.get()).apply {
                setContent {
                    BasicTextField(
                        state = rememberTextFieldState(),
                        modifier = Modifier
                            .size(48.dp)
                            .focusRequester(field)
                            .onFocusChanged { focused = it.isFocused },
                    )
                }
            },
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        field.requestFocus()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertTrue(focused)

        settings.pause()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

        assertFalse(focused)
    }

    @Test
    fun `Given app lock enabled when returning unlocked without focus then Settings wait for focus`() {
        appLocked = false
        val settings = launch(withFocus = false)

        assertFalse(touchReachesSettings(settings.get()))
        coVerify(exactly = 0) { appLockStateManager.setAppActive(any(), true) }

        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(touchReachesSettings(settings.get()))
        coVerify(atLeast = 1) { appLockStateManager.setAppActive(any(), true) }
    }

    @Test
    fun `Given app lock disabled when opening without focus then Settings are immediately interactive`() {
        appLockEnabled = false
        appLockEnabledFlow.value = false
        appLocked = false
        val settings = launch(withFocus = false)

        assertTrue(touchReachesSettings(settings.get()))
        assertTrue(accessibilityReachesSettings(settings.get()))
    }

    @Test
    fun `Given Settings left during a lock check when it finishes then app is not marked active`() {
        appLocked = false
        val settings = launch()
        clearMocks(appLockStateManager, answers = false)
        val lockChecked = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { awaitLikeManager(lockChecked) }

        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        // Focus-only refresh synchronously covers Settings while the lock check is suspended
        assertFalse(touchReachesSettings(settings.get()))
        assertFalse(accessibilityReachesSettings(settings.get()))

        settings.pause()
        lockChecked.complete(false)
        shadowOf(Looper.getMainLooper()).idle()

        coVerify(exactly = 0) { appLockStateManager.setAppActive(any(), true) }
        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given an obsolete locked result arriving after a newer unlocked check then Settings stay interactive`() {
        appLocked = false
        val settings = launch()
        lateinit var oldCheck: Continuation<Boolean>
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { suspendCoroutine { oldCheck = it } }

        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        settings.pause()
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        settings.resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()

        oldCheck.resume(true)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given unlock prompt active when auth fails, succeeds, cancels or errors then Settings respond accordingly`() {
        // FAILED keeps prompt open and Settings covered
        val failCase = launch()
        ShadowBiometricPrompt.failCurrentSessionOnce()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(failCase.get().isFinishing)
        assertFalse(touchReachesSettings(failCase.get()))

        // SUCCESS unlocks immediately even before window focus returns
        failCase.windowFocusChanged(false)
        clearMocks(appLockStateManager, answers = false)
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()
        coVerify(exactly = 1) { appLockStateManager.setAppActive(any(), true) }
        assertTrue(touchReachesSettings(failCase.get()))

        // CANCELED finishes Settings
        val cancelCase = launch()
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(
            BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
            "Canceled",
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(cancelCase.get().isFinishing)

        // ERROR without leaving keeps Settings covered without opening a session
        val errorCase = launch()
        clearMocks(appLockStateManager, answers = false)
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(
            BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            "Unavailable",
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(touchReachesSettings(errorCase.get()))
        coVerify(exactly = 0) { appLockStateManager.setAppActive(any(), true) }
    }

    @Test
    fun `Given a prompt interrupted by leaving when returning focused then a fresh prompt unlocks Settings`() {
        val settings = launch()
        settings.pause().stop()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(settings.get().isFinishing)

        settings.restart().resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(ShadowBiometricPrompt.getCurrentPrompt())
        assertFalse(touchReachesSettings(settings.get()))

        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `Given full-screen PIN confirmation on Android 9 when result arrives on return then Settings unlock on resume`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        coEvery { appLockStateManager.setAppActive(any(), true) } answers { appLocked = false }
        val settings = launch()
        val activity = shadowOf(settings.get())
        val credential = activity.nextStartedActivityForResult.intent

        settings.pause().stop().restart()
        activity.receiveResult(credential, Activity.RESULT_OK, Intent())
        shadowOf(Looper.getMainLooper()).idle()
        coVerify(exactly = 0) { appLockStateManager.setAppActive(any(), true) }

        settings.resume()
        shadowOf(Looper.getMainLooper()).idle()
        coVerify(atLeast = 1) { appLockStateManager.setAppActive(any(), true) }
        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given Settings paused then stopped when authentication success arrives during pause then a later visit stays locked`() {
        val settings = launch()
        settings.pause()
        clearMocks(appLockStateManager, answers = false)

        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()
        coVerify(exactly = 0) { appLockStateManager.setAppActive(any(), true) }
        assertFalse(accessibilityReachesSettings(settings.get()))

        settings.stop().restart().resume()
        shadowOf(Looper.getMainLooper()).idle()

        coVerify(exactly = 0) { appLockStateManager.setAppActive(any(), true) }
        assertFalse(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given locked Settings recreated when new instance starts then content stays covered until unlocked`() {
        val settings = launch()

        settings.recreate()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertFalse(touchReachesSettings(settings.get()))
        assertFalse(accessibilityReachesSettings(settings.get()))

        settings.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(touchReachesSettings(settings.get()))
    }

    @Test
    fun `Given a fragment auth error when Settings later locks then app unlock still succeeds`() {
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val context = ApplicationProvider.getApplicationContext<Context>()
        Shadow.extract<ShadowBiometricManager>(
            context.getSystemService(BiometricManager::class.java),
        ).setCanAuthenticate(true)

        var fragmentCallbackCalls = 0
        assertTrue(
            activity.requestAuthentication("Enable lock") {
                fragmentCallbackCalls++
                // Mirrors ServerSettingsFragment returning false on ERROR
                false
            },
        )
        shadowOf(Looper.getMainLooper()).idle()
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(
            BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            "Unavailable",
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, fragmentCallbackCalls)

        appLocked = true
        settings.pause().resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(touchReachesSettings(activity))

        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, fragmentCallbackCalls)
        assertTrue(touchReachesSettings(activity))
    }

    @Test
    fun `Given an interrupted fragment auth prompt when Settings locks on return then app unlock still succeeds`() {
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val context = ApplicationProvider.getApplicationContext<Context>()
        Shadow.extract<ShadowBiometricManager>(
            context.getSystemService(BiometricManager::class.java),
        ).setCanAuthenticate(true)

        var fragmentCallbackCalls = 0
        assertTrue(
            activity.requestAuthentication("Server") {
                fragmentCallbackCalls++
                true
            },
        )
        shadowOf(Looper.getMainLooper()).idle()

        // Settings locks before the pending fragment prompt delivers a terminal result;
        // a rapid focus refresh must preserve the preemption marker so cancellation launches a fresh prompt
        appLocked = true
        settings.pause().resume().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(touchReachesSettings(activity))
        assertNotNull(ShadowBiometricPrompt.getCurrentPrompt())

        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, fragmentCallbackCalls)
        assertTrue(touchReachesSettings(activity))
    }

    @Test
    fun `Given a pending server selection when Settings pauses before lookup completes then server auth is not bypassed`() {
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val secondary = mockk<Server> {
            every { id } returns 2
            every { friendlyName } returns "Second"
            every { deviceName } returns "Phone"
        }
        val presenter = mockk<SettingsPresenter>(relaxed = true) {
            coEvery { getServersFlow() } returns flowOf(listOf(secondary))
            every { getSuggestionFlow() } returns MutableStateFlow(null)
        }
        val fragment = SettingsFragment(
            presenter = presenter,
            langProvider = mockk<LanguagesProvider>(relaxed = true),
            defaultAssistantManager = mockk<DefaultAssistantManager>(relaxed = true),
        )
        activity.supportFragmentManager.commitNow { replace(R.id.content, fragment) }
        shadowOf(Looper.getMainLooper()).idle()

        val secondaryLockCheck = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLocked(2) } coAnswers { awaitLikeManager(secondaryLockCheck) }
        clearMocks(appLockStateManager, answers = false)

        val pref = checkNotNull(fragment.findPreference<Preference>("server_0_2_Second_Phone"))
        assertTrue(pref.onPreferenceClickListener!!.onPreferenceClick(pref))
        shadowOf(Looper.getMainLooper()).idle()

        settings.pause()
        secondaryLockCheck.complete(true)
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(activity.supportFragmentManager.findFragmentByTag(ServerSettingsFragment.TAG))
        coVerify(exactly = 0) { appLockStateManager.setAppActive(2, true) }
    }

    @Test
    fun `Given app lock disabled when enabled while paused then delayed return stays covered`() {
        appLockEnabled = false
        appLockEnabledFlow.value = false
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        assertTrue(touchReachesSettings(activity))

        settings.pause()
        shadowOf(Looper.getMainLooper()).idle()

        appLockEnabled = true
        appLocked = true
        appLockEnabledFlow.value = true
        coEvery { appLockStateManager.isAppLockEnabled(any()) } coAnswers { awaitCancellation() }
        settings.resume()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(touchReachesSettings(activity))
        assertFalse(accessibilityReachesSettings(activity))
    }

    @Test
    fun `Given app lock disabled while resumed when pausing then text focus and accessibility are preserved`() {
        appLocked = false
        val settings = launch()
        val activity = settings.get()
        val textField = EditText(activity).apply { isFocusableInTouchMode = true }
        activity.findViewById<ViewGroup>(R.id.content_full_screen).addView(textField)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(textField.requestFocus())

        appLockEnabled = false
        appLockEnabledFlow.value = false
        shadowOf(Looper.getMainLooper()).idle()

        settings.pause()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(touchReachesSettings(activity))
        assertTrue(accessibilityReachesSettings(activity))
        assertTrue(textField.isFocused)
    }

    @Test
    fun `Given Settings covered when requestAuthentication is called then no prompt launches`() {
        val activity = launch().get()
        ShadowBiometricPrompt.cancelCurrentSession()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(activity.requestAuthentication("Server") { true })
        assertNull(ShadowBiometricPrompt.getCurrentPrompt())
    }
}

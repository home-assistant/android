package io.homeassistant.companion.android.settings

import android.app.Activity
import android.app.Dialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.view.View
import android.widget.EditText
import androidx.fragment.app.DialogFragment
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.common.data.authentication.AppLockChanges
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.settings.developer.DeveloperSettingsPresenter
import io.homeassistant.companion.android.settings.server.ServerSettingsFragment
import io.homeassistant.companion.android.settings.server.ServerSettingsPresenter
import io.homeassistant.companion.android.testing.unit.seedFakeAndroidId
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [Build.VERSION_CODES.P])
@HiltAndroidTest
@UninstallModules(SettingsModule::class)
class SettingsServerLockTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @BindValue
    @JvmField
    val lockManager: AppLockStateManager = mockk(relaxUnitFun = true) {
        every { changes } returns AppLockChanges()
        coEvery { activeServerId() } returns 1
        every { settingsLockFlow(any()) } returns emptyFlow()
        coEvery { isAppLockEnabled(any()) } returns true
        coEvery { isAppLocked(1) } returns false
        coEvery { isAppLocked(2) } returns true
    }

    @BindValue
    @JvmField
    val presenter: SettingsPresenter = mockk(relaxed = true) {
        val secondary = mockk<Server> {
            every { id } returns 2
            every { friendlyName } returns "Home"
            every { deviceName } returns "Phone"
        }
        coEvery { getServersFlow() } returns flowOf(listOf(secondary))
        every { getSuggestionFlow() } returns MutableStateFlow(null)
    }

    @BindValue
    @JvmField
    val serverPresenter: ServerSettingsPresenter = mockk(relaxed = true)

    @BindValue
    @JvmField
    val developerPresenter: DeveloperSettingsPresenter = mockk(relaxed = true)

    @After
    fun tearDown() {
        clearMocks(lockManager, presenter, serverPresenter, developerPresenter)
    }

    @Test
    fun `Given an unlocked protected editor when Settings are recreated then the draft returns after the check`() {
        withServerSettings { server, settings ->
            val dialog = openTimeoutEditor(server)
            dialog.findViewById<EditText>(android.R.id.edit).setText("86400")
            val check = CompletableDeferred<Boolean>()
            coEvery { lockManager.isAppLocked(2) } coAnswers { check.await() }

            settings.recreate().windowFocusChanged(true)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val fragments = settings.get().supportFragmentManager.fragments
            val restored = fragments.filterIsInstance<DialogFragment>().single().requireDialog()
            assertEquals(View.GONE, restored.window!!.decorView.visibility)
            check.complete(false)
            main.idle()
            assertEquals(View.VISIBLE, restored.window!!.decorView.visibility)
            assertTrue(restored.isShowing)
            assertEquals("86400", restored.findViewById<EditText>(android.R.id.edit).text.toString())
        }
    }

    private fun openTimeoutEditor(server: ServerSettingsFragment): Dialog {
        server.onDisplayPreferenceDialog(checkNotNull(server.findPreference<EditTextPreference>("session_timeout")))
        shadowOf(Looper.getMainLooper()).idle()
        return server.parentFragmentManager.fragments.filterIsInstance<DialogFragment>().single().requireDialog()
    }

    @Test
    fun `Given a session timeout editor when Settings lock then the editor closes without saving`() {
        withServerSettings { server, settings ->
            val preference = checkNotNull(server.findPreference<EditTextPreference>("session_timeout"))
            val initial = preference.text
            val dialog = openTimeoutEditor(server)
            assertTrue(dialog.isShowing)
            dialog.findViewById<EditText>(android.R.id.edit).setText("86400")
            settings.windowFocusChanged(false).pause()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.GONE, dialog.window!!.decorView.visibility)
            coEvery { lockManager.isAppLocked(2) } returns true
            settings.resume().windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(server.parentFragmentManager.fragments.none { it is DialogFragment })
            assertEquals(initial, preference.text)
        }
    }

    @Test
    fun `Given a delete confirmation when Settings lock then the server cannot be deleted through it`() {
        withServerSettings { server, settings ->
            val preference = checkNotNull(server.findPreference<Preference>("delete_server"))
            preference.onPreferenceClickListener!!.onPreferenceClick(preference)
            val dialog = checkNotNull(ShadowDialog.getLatestDialog())
            assertTrue(dialog.isShowing)
            settings.windowFocusChanged(false).pause()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(dialog.isShowing)
            coVerify(exactly = 0) { serverPresenter.deleteServer() }
        }
    }

    @Test
    fun `Given the device has no credential when Settings lock then the setup notice closes`() {
        withServerSettings { server, settings ->
            val keyguard = server.requireContext().getSystemService(KeyguardManager::class.java)
            shadowOf(keyguard).setIsDeviceSecure(false)
            val preference = checkNotNull(server.findPreference<Preference>("app_lock"))
            assertFalse(preference.callChangeListener(true))
            val notice = checkNotNull(ShadowDialog.getLatestDialog())
            assertTrue(notice.isShowing)
            settings.windowFocusChanged(false).pause()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(notice.isShowing)
        }
    }

    @Test
    fun `Given lock is off when Settings pause then a timeout draft stays open`() {
        coEvery { lockManager.isAppLockEnabled(any()) } returns false
        withServerSettings { server, settings ->
            val dialog = openTimeoutEditor(server)
            settings.windowFocusChanged(false).pause()
            shadowOf(Looper.getMainLooper()).idle()
            // A hidden dialog still reports isShowing.
            assertTrue(dialog.isShowing)
            assertEquals(View.VISIBLE, dialog.window!!.decorView.visibility)
        }
    }

    private fun withServerSettings(check: (ServerSettingsFragment, ActivityController<SettingsActivity>) -> Unit) {
        ApplicationProvider.getApplicationContext<Context>().seedFakeAndroidId()
        coEvery { lockManager.isAppLocked(2) } returns false
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(SettingsActivity::class.java).use { settings ->
            settings.setup().windowFocusChanged(true)
            main.idle()
            val fragments = settings.get().supportFragmentManager
            val home = fragments.findFragmentById(R.id.content) as SettingsFragment
            val entry = checkNotNull(home.findPreference<Preference>("server_0_2_Home_Phone"))
            entry.onPreferenceClickListener!!.onPreferenceClick(entry)
            main.idle()
            check(fragments.findFragmentByTag(ServerSettingsFragment.TAG) as ServerSettingsFragment, settings)
        }
    }

    @Test
    fun `Given a second server when its PIN succeeds before resume then its preferences open behind the cover`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.seedFakeAndroidId()
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(SettingsActivity::class.java).use { settings ->
            settings.setup().windowFocusChanged(true)
            main.idle()
            val activity = settings.get()
            val fragments = activity.supportFragmentManager
            val home = fragments.findFragmentById(R.id.content) as SettingsFragment
            val preference = checkNotNull(home.findPreference<Preference>("server_0_2_Home_Phone"))
            preference.onPreferenceClickListener!!.onPreferenceClick(preference)
            main.idle()
            val credential = shadowOf(activity).nextStartedActivityForResult.intent
            settings.windowFocusChanged(false).pause().stop().restart()
            shadowOf(activity).receiveResult(credential, Activity.RESULT_OK, Intent())
            main.idle()
            coVerify(exactly = 0) { lockManager.setSessions(any(), match { 2 in it }) }

            settings.resume()
            main.idle()
            val server = fragments.findFragmentByTag(ServerSettingsFragment.TAG) as ServerSettingsFragment
            assertEquals(2, server.getServerId())
            coVerify { lockManager.setSessions(any(), match { 2 in it }) }
        }
    }
}

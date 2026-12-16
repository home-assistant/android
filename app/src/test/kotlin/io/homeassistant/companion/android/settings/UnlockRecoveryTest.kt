package io.homeassistant.companion.android.settings

import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.authentication.AppLockChanges
import io.homeassistant.companion.android.testing.unit.seedFakeAndroidId
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBiometricPrompt

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, shadows = [DelayedCancellationPrompt::class])
@HiltAndroidTest
internal class UnlockRecoveryTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @BindValue
    @JvmField
    val manager: AppLockStateManager = mockk(relaxUnitFun = true) {
        every { changes } returns AppLockChanges()
        coEvery { activeServerId() } returns 1
        every { settingsLockFlow(any()) } returns emptyFlow()
        coEvery { isAppLockEnabled(any()) } returns true
        coEvery { isAppLocked(any()) } returns true
    }

    @After
    fun tearDown() {
        clearMocks(manager)
    }

    @Test
    fun `Given an abandoned prompt when tapping retry then a fresh challenge unlocks the same window`() {
        withRecovery { activity ->
            val old = checkNotNull(ShadowBiometricPrompt.getCurrentPrompt())
            compose.onNodeWithText(activity.getString(commonR.string.retry)).performClick()
            compose.waitForIdle()
            assertNotSame(old, checkNotNull(ShadowBiometricPrompt.getCurrentPrompt()))
            ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(activity.isFinishing)
            coVerify { manager.setSessions(any(), setOf(1)) }
        }
    }

    @Test
    fun `Given an abandoned prompt when tapping cancel then Settings finish without opening a session`() {
        withRecovery { activity ->
            compose.onNodeWithText(activity.getString(commonR.string.cancel)).performClick()
            assertTrue(activity.isFinishing)
            coVerify(exactly = 0) { manager.setSessions(any(), any()) }
        }
    }

    private fun withRecovery(check: (SettingsActivity) -> Unit) {
        ApplicationProvider.getApplicationContext<Context>().seedFakeAndroidId()
        Robolectric.buildActivity(SettingsActivity::class.java).use { settings ->
            settings.setup(Bundle()).windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            settings.windowFocusChanged(false).pause().stop().restart().resume().windowFocusChanged(true)
            compose.onNodeWithText(settings.get().getString(commonR.string.biometric_title)).assertIsDisplayed()
            check(settings.get())
        }
    }
}

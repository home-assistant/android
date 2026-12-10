package io.homeassistant.companion.android.common.util

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val SETTINGS_PACKAGE = "com.android.settings"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class ContextExtTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val launcher = mockk<ActivityResultLauncher<String>>(relaxed = true)

    private fun registerBatteryOptimizationHandler() {
        val component = ComponentName(SETTINGS_PACKAGE, "BatteryOptimizationActivity")
        val filter = IntentFilter(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("package")
        }
        shadowOf(context.packageManager).apply {
            addActivityIfNotPresent(component)
            addIntentFilterForActivity(component, filter)
        }
    }

    @Test
    fun `Given a settings activity handles the request when creating battery optimization intent then intent is returned`() {
        registerBatteryOptimizationHandler()

        val intent = context.createBatteryOptimizationIntent()

        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, intent?.action)
    }

    @Test
    fun `Given no activity handles the request when creating battery optimization intent then null is returned`() {
        assertNull(context.createBatteryOptimizationIntent())
    }

    @Test
    fun `Given an automotive device with an activity handling the request when creating battery optimization intent then null is returned`() {
        registerBatteryOptimizationHandler()
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_AUTOMOTIVE, true)

        assertNull(context.createBatteryOptimizationIntent())
    }

    @Test
    fun `Given launch succeeds when launching catching then true is returned`() {
        assertTrue(launcher.launchCatching("input"))

        verify { launcher.launch("input") }
    }

    @Test
    fun `Given no activity to handle the input when launching catching then false is returned`() {
        every { launcher.launch(any()) } throws ActivityNotFoundException()

        assertFalse(launcher.launchCatching("input"))
    }

    @Test
    fun `Given launching is not allowed when launching catching then false is returned`() {
        every { launcher.launch(any()) } throws SecurityException()

        assertFalse(launcher.launchCatching("input"))
    }
}

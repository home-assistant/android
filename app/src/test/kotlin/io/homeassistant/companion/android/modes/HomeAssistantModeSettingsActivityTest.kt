package io.homeassistant.companion.android.modes

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.modes.HomeAssistantModeManager
import io.homeassistant.companion.android.di.ServerManagerModule
import io.homeassistant.companion.android.launch.LaunchActivity
import io.homeassistant.companion.android.settings.SettingsActivity
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val SETTINGS_DEEPLINK_EXTRA = "fragment"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@UninstallModules(ServerManagerModule::class)
@HiltAndroidTest
class HomeAssistantModeSettingsActivityTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @BindValue
    @JvmField
    val homeAssistantModeManager: HomeAssistantModeManager = mockk()

    private var registered = true

    @BindValue
    @JvmField
    val serverManager: ServerManager = mockk(relaxed = true) {
        coEvery { isRegistered() } answers { registered }
    }

    private fun launch(): HomeAssistantModeSettingsActivity = Robolectric.buildActivity(
        HomeAssistantModeSettingsActivity::class.java,
        Intent(NotificationManager.ACTION_AUTOMATIC_ZEN_RULE),
    ).setup().get()

    @Test
    fun `Given Android queries rule types then only devices with Modes offer the Home Assistant rule`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(NotificationManager.ACTION_AUTOMATIC_ZEN_RULE).setPackage(context.packageName)
        val flags = PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong())
        assertNull(context.packageManager.resolveActivity(intent, flags))

        context.updateModeSettingsActivity(supported = true)
        val info = context.packageManager.resolveActivity(intent, flags)?.activityInfo

        assertEquals(HomeAssistantModeSettingsActivity::class.java.name, info?.name)
        assertEquals(
            context.getString(commonR.string.app_name),
            info?.metaData?.getString(NotificationManager.META_DATA_AUTOMATIC_RULE_TYPE),
        )
        assertEquals(1, info?.metaData?.getInt(NotificationManager.META_DATA_RULE_INSTANCE_LIMIT))

        context.updateModeSettingsActivity(supported = false)
        assertNull(context.packageManager.resolveActivity(intent, flags))
    }

    @Test
    fun `Given a device with the mode when launched from the mode's page then the mode setting opens and the activity finishes`() {
        every { homeAssistantModeManager.isSupported() } returns true

        val activity = launch()

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(SettingsActivity::class.java.name, started?.component?.className)
        assertEquals(
            SettingsActivity.Deeplink.HomeAssistantMode,
            IntentCompat.getParcelableExtra(started, SETTINGS_DEEPLINK_EXTRA, SettingsActivity.Deeplink::class.java),
        )
        assertTrue(activity.isFinishing)
    }

    @Test
    fun `Given a device without the mode when launched then nothing opens and the activity finishes`() {
        every { homeAssistantModeManager.isSupported() } returns false

        val activity = launch()

        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun `Given no server registered when launched then the onboarding opens instead of the settings`() {
        every { homeAssistantModeManager.isSupported() } returns true
        registered = false

        val activity = launch()

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(LaunchActivity::class.java.name, started?.component?.className)
        assertEquals(Intent.ACTION_MAIN, started?.action)
        assertTrue(activity.isFinishing)
    }
}

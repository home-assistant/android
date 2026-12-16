package io.homeassistant.companion.android.common.sensors

import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.view.Display
import android.view.Surface
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Brightness6
import io.github.timoptr.mdiicons.generated.BrightnessAuto
import io.github.timoptr.mdiicons.generated.CellphoneOff
import io.github.timoptr.mdiicons.generated.CropSquare
import io.github.timoptr.mdiicons.generated.PhoneRotateLandscape
import io.github.timoptr.mdiicons.generated.PhoneRotatePortrait
import io.github.timoptr.mdiicons.generated.ScreenRotation
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.STATE_UNKNOWN
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber

@Singleton
class DisplaySensorManager @Inject constructor(
    @ApplicationContext override val applicationContext: Context,
    override val sensorRepository: SensorRepository,
    override val serverManager: ServerManager,
) : SensorManager {
    companion object {
        @ProvidesSensor
        val screenBrightness = SensorManager.BasicSensor(
            "screen_brightness",
            "sensor",
            commonR.string.basic_sensor_name_screen_brightness,
            commonR.string.sensor_description_screen_brightness,
            statelessIcon = Mdi.Brightness6,
            docsLink = "https://companion.home-assistant.io/docs/core/sensors#screen-brightness-sensor",
        )

        @ProvidesSensor
        val screenOffTimeout = SensorManager.BasicSensor(
            "screen_off_timeout",
            "sensor",
            commonR.string.sensor_name_screen_off_timeout,
            commonR.string.sensor_description_screen_off_timeout,
            Mdi.CellphoneOff,
            unitOfMeasurement = "ms",
            deviceClass = "duration",
            docsLink = "https://companion.home-assistant.io/docs/core/sensors#screen-off-timeout-sensor",
        )

        @ProvidesSensor
        val screenOrientation = SensorManager.BasicSensor(
            "screen_orientation",
            "sensor",
            commonR.string.sensor_name_screen_orientation,
            commonR.string.sensor_description_screen_orientation,
            Mdi.ScreenRotation,
            docsLink = "https://companion.home-assistant.io/docs/core/sensors#screen-orientation-sensor",
            updateType = SensorManager.BasicSensor.UpdateType.INTENT,
        )

        @ProvidesSensor
        val screenRotation = SensorManager.BasicSensor(
            "screen_rotation",
            "sensor",
            commonR.string.sensor_name_screen_rotation,
            commonR.string.sensor_description_screen_rotation,
            Mdi.ScreenRotation,
            docsLink = "https://companion.home-assistant.io/docs/core/sensors#screen-rotation-sensor",
            unitOfMeasurement = "°",
        )
    }

    override val name: Int
        get() = commonR.string.sensor_name_display_sensors

    override suspend fun getAvailableSensors(): List<SensorManager.BasicSensor> {
        return listOf(screenBrightness, screenOffTimeout, screenOrientation, screenRotation)
    }

    override fun requiredPermissions(sensorId: String): Array<String> {
        return emptyArray()
    }

    override fun docsLink(): String {
        return "https://companion.home-assistant.io/docs/core/sensors#display-sensors"
    }

    override suspend fun requestSensorUpdate() {
        updateScreenBrightness()
        updateScreenTimeout()
        updateScreenOrientation()
        updateScreenRotation()
    }

    private suspend fun updateScreenBrightness() {
        if (!isEnabled(screenBrightness)) {
            return
        }

        var brightness = 0
        var auto = false

        try {
            brightness =
                Settings.System.getInt(applicationContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            auto = Settings.System.getInt(
                applicationContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
            ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        } catch (e: Exception) {
            Timber.e(e, "Unable to get screen brightness settings")
        }

        val icon = if (auto) Mdi.BrightnessAuto else screenBrightness.statelessIcon
        onSensorUpdated(
            screenBrightness,
            brightness,
            icon,
            mapOf(
                "automatic" to auto,
            ),
        )
    }

    private suspend fun updateScreenTimeout() {
        if (!isEnabled(screenOffTimeout)) {
            return
        }

        var timeout = 0

        try {
            timeout =
                Settings.System.getInt(applicationContext.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT)
        } catch (e: Exception) {
            Timber.e(e, "Unable to get screen off timeout setting")
        }

        onSensorUpdated(
            screenOffTimeout,
            timeout,
            screenOffTimeout.statelessIcon,
            emptyMap(),
        )
    }

    private suspend fun updateScreenOrientation() {
        if (!isEnabled(screenOrientation)) {
            return
        }

        @Suppress("DEPRECATION")
        val orientation = when (applicationContext.resources.configuration.orientation) {
            Configuration.ORIENTATION_PORTRAIT -> "portrait"
            Configuration.ORIENTATION_LANDSCAPE -> "landscape"
            Configuration.ORIENTATION_SQUARE -> "square"
            Configuration.ORIENTATION_UNDEFINED -> STATE_UNKNOWN
            else -> STATE_UNKNOWN
        }

        val icon = when (orientation) {
            "portrait" -> Mdi.PhoneRotatePortrait
            "landscape" -> Mdi.PhoneRotateLandscape
            "square" -> Mdi.CropSquare
            else -> screenOrientation.statelessIcon
        }

        onSensorUpdated(
            screenOrientation,
            orientation,
            icon,
            mapOf(
                "options" to listOf("portrait", "landscape", "square", STATE_UNKNOWN),
            ),
        )
    }

    private suspend fun updateScreenRotation() {
        if (!isEnabled(screenRotation)) {
            return
        }

        val dm = applicationContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

        val display = getRotationString(dm.getDisplay(Display.DEFAULT_DISPLAY).rotation)

        val multiple = dm.displays.associate { it.name to getRotationString(it.rotation) }
        val possibleStates = listOf("0", "90", "180", "270")
        val attrs = if (dm.displays.size > 1) {
            multiple.plus("options" to possibleStates)
        } else {
            mapOf("options" to possibleStates)
        }
        onSensorUpdated(
            screenRotation,
            display,
            screenRotation.statelessIcon,
            attrs,
        )
    }

    private fun getRotationString(rotate: Int): String = when (rotate) {
        Surface.ROTATION_0 -> "0"
        Surface.ROTATION_90 -> "90"
        Surface.ROTATION_180 -> "180"
        Surface.ROTATION_270 -> "270"
        else -> STATE_UNKNOWN
    }
}

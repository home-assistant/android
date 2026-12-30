package io.homeassistant.companion.android.settings.sensor.views

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.android.tools.screenshot.PreviewTest
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.ClockFast
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.sensors.SensorManager
import io.homeassistant.companion.android.database.sensor.Attribute
import io.homeassistant.companion.android.database.sensor.Sensor
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.homeassistant.companion.android.database.sensor.SensorSettingType
import io.homeassistant.companion.android.database.sensor.SensorWithAttributes
import io.homeassistant.companion.android.database.settings.SensorUpdateFrequencySetting
import io.homeassistant.companion.android.settings.sensor.SensorDetailViewModel.Companion.SettingDialogState
import io.homeassistant.companion.android.util.compose.HAPreviews

private const val SENSOR_ID = "battery_level"

class SensorDetailScreenScreenshotTest {

    private val basicSensor = SensorManager.BasicSensor(
        id = SENSOR_ID,
        type = "sensor",
        name = commonR.string.basic_sensor_name_battery_level,
        descriptionId = commonR.string.sensor_description_battery_level,
        statelessIcon = Mdi.ClockFast,
    )

    private val settings = listOf(
        setting("Enabled toggle", "true", SensorSettingType.TOGGLE),
        setting("Disabled toggle", "false", SensorSettingType.TOGGLE).copy(enabled = false),
        setting("Text", "Some text", SensorSettingType.STRING),
        setting("Disabled number", "42", SensorSettingType.NUMBER).copy(enabled = false),
    )

    @PreviewTest
    @HAPreviews
    @Composable
    fun `SensorDetailContent with enabled sensor`() {
        PreviewContent(sensors = listOf(sensor(enabled = true)), sensorSettings = settings)
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `SensorDetailContent with disabled sensor and privacy hint`() {
        PreviewContent(sensors = listOf(sensor(enabled = false)), showPrivacyHint = true)
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `SensorDetailContent with multiple servers`() {
        PreviewContent(
            sensors = listOf(sensor(enabled = true, serverId = 1), sensor(enabled = false, serverId = 2)),
            sensorsExpanded = true,
        )
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `SensorDetailSettingDialog with options`() {
        PreviewDialog(
            setting = setting("List", "b", SensorSettingType.LIST),
            entries = listOf(SettingEntry("a", "Option A"), SettingEntry("b", "Option B\n(details)")),
        )
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `SensorDetailSettingDialog with text field`() {
        PreviewDialog(setting = setting("Text", "Some text", SensorSettingType.STRING))
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `SensorDetailSettingDialog loading`() {
        PreviewDialog(setting = setting("List", "b", SensorSettingType.LIST), isLoading = true)
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `SensorDetailUpdateInfoDialog with disabled sensor`() {
        HAThemeForPreview(modifier = Modifier.fillMaxSize()) {
            SensorDetailUpdateInfoDialog(
                basicSensor = basicSensor,
                sensorEnabled = false,
                userSetting = SensorUpdateFrequencySetting.NORMAL,
                onDismiss = {},
            )
        }
    }

    @Composable
    private fun PreviewContent(
        sensors: List<SensorWithAttributes>,
        sensorsExpanded: Boolean = false,
        sensorSettings: List<SensorSetting> = emptyList(),
        showPrivacyHint: Boolean = false,
    ) {
        HAThemeForPreview {
            SensorDetailContent(
                basicSensor = basicSensor,
                sensor = sensors.maxByOrNull { it.sensor.enabled },
                sensors = sensors,
                sensorsExpanded = sensorsExpanded,
                serverNames = mapOf(1 to "Home", 2 to "Cabin"),
                sensorSettings = sensorSettings,
                updateFrequency = SensorUpdateFrequencySetting.NORMAL,
                showPrivacyHint = showPrivacyHint,
                settingTitle = { it },
                settingEntries = { _, values -> values },
                onSetEnabled = { _, _ -> },
                onDiscardPrivacyHint = {},
                onToggleSetting = {},
                onSettingClick = {},
            )
        }
    }

    @Composable
    private fun PreviewDialog(
        setting: SensorSetting,
        entries: List<SettingEntry> = emptyList(),
        isLoading: Boolean = false,
    ) {
        HAThemeForPreview(modifier = Modifier.fillMaxSize()) {
            SensorDetailSettingDialog(
                title = setting.name,
                state = SettingDialogState(
                    setting = setting,
                    isLoading = isLoading,
                    entries = entries,
                    entriesSelected = emptyList(),
                ),
                onDismiss = {},
                onSubmit = {},
            )
        }
    }

    private fun sensor(enabled: Boolean, serverId: Int = 0) = SensorWithAttributes(
        sensor = Sensor(id = SENSOR_ID, serverId = serverId, enabled = enabled, state = "80", unitOfMeasurement = "%"),
        attributes = listOf(
            Attribute(SENSOR_ID, "is_charging", "false", "boolean"),
            Attribute(SENSOR_ID, "cell_levels", "[80,79]", "listint"),
        ),
    )

    private fun setting(name: String, value: String, type: SensorSettingType) =
        SensorSetting(sensorId = SENSOR_ID, name = name, value = value, valueType = type)
}

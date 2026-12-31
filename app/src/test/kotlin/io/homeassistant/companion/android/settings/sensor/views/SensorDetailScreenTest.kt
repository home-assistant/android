package io.homeassistant.companion.android.settings.sensor.views

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.ClockFast
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.common.sensors.SensorManager
import io.homeassistant.companion.android.database.sensor.Attribute
import io.homeassistant.companion.android.database.sensor.Sensor
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.homeassistant.companion.android.database.sensor.SensorSettingType
import io.homeassistant.companion.android.database.sensor.SensorWithAttributes
import io.homeassistant.companion.android.database.settings.SensorUpdateFrequencySetting
import io.homeassistant.companion.android.settings.sensor.SensorDetailViewModel
import io.homeassistant.companion.android.settings.sensor.SensorDetailViewModel.Companion.PermissionSnackbar
import io.homeassistant.companion.android.settings.sensor.SensorDetailViewModel.Companion.SettingDialogState
import io.homeassistant.companion.android.testing.unit.stringResource
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val SENSOR_ID = "battery_level"
private const val HOME_SERVER_ID = 1
private const val CABIN_SERVER_ID = 2

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class SensorDetailScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val basicSensor = SensorManager.BasicSensor(
        id = SENSOR_ID,
        type = "sensor",
        name = commonR.string.basic_sensor_name_battery_level,
        descriptionId = commonR.string.sensor_description_battery_level,
        statelessIcon = Mdi.ClockFast,
    )

    private val enabledChanges = mutableListOf<Pair<Boolean, Int?>>()
    private val toggledSettings = mutableListOf<SensorSetting>()
    private val clickedSettings = mutableListOf<SensorSetting>()

    private var sensors by mutableStateOf(emptyList<SensorWithAttributes>())

    @Test
    fun `Given a disabled sensor when tapping its switch row then it is enabled for all the servers`() {
        setContent(sensors = listOf(sensor(enabled = false)))

        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.disabled)).assertIsDisplayed()
            onNodeWithText(stringResource(commonR.string.enable_sensor))
                .assert(isSwitch())
                .assertIsOff()
                .performClick()
        }

        assertEquals(listOf<Pair<Boolean, Int?>>(true to null), enabledChanges)
    }

    @Test
    fun `Given the servers expanded when tapping the row of a server then only that server changes`() {
        setContent(
            sensors = listOf(
                sensor(enabled = true, serverId = HOME_SERVER_ID),
                sensor(enabled = false, serverId = CABIN_SERVER_ID),
            ),
            sensorsExpanded = true,
        )

        composeTestRule.apply {
            val enableSensor = stringResource(commonR.string.enable_sensor)
            onNodeWithText("Cabin: $enableSensor").assertIsOff()
            onNodeWithText("Home: $enableSensor").assertIsOn().performClick()
        }

        assertEquals(listOf<Pair<Boolean, Int?>>(false to HOME_SERVER_ID), enabledChanges)
    }

    @Test
    fun `Given a toggle setting when tapping its row then the opposite value is submitted`() {
        val setting = setting("Toggle", "true", SensorSettingType.TOGGLE)
        setContent(sensors = listOf(sensor(enabled = true)), settings = listOf(setting))

        scrollTo("Toggle")
        composeTestRule.onNodeWithText("Toggle").assert(isSwitch()).assertIsOn().performClick()

        assertEquals(listOf(setting.copy(value = "false")), toggledSettings)
    }

    @Test
    fun `Given disabled settings when tapping their rows then nothing happens`() {
        setContent(
            sensors = listOf(sensor(enabled = true)),
            settings = listOf(
                setting("Toggle", "true", SensorSettingType.TOGGLE).copy(enabled = false),
                setting("Text", "value", SensorSettingType.STRING).copy(enabled = false),
            ),
        )

        listOf("Toggle", "Text").forEach {
            scrollTo(it)
            composeTestRule.onNodeWithText(it).assertIsNotEnabled().performClick()
        }

        assertTrue(toggledSettings.isEmpty())
        assertTrue(clickedSettings.isEmpty())
    }

    @Test
    fun `Given list settings when displayed then they show their entries and open when tapped`() {
        val zones = setting("Zones", "home, work", SensorSettingType.LIST_ZONES)
        setContent(
            sensors = listOf(sensor(enabled = true)),
            settings = listOf(zones, setting("Apps", "", SensorSettingType.LIST_APPS)),
        )

        scrollTo("Zones")
        composeTestRule.onNodeWithText("HOME, WORK").assertIsDisplayed().assert(isButton()).performClick()
        assertEquals(listOf(zones), clickedSettings)

        scrollTo("Apps")
        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.none_selected)).assertIsDisplayed()
        }
    }

    @Test
    fun `Given a disabled sensor when displayed then its attributes and settings are hidden`() {
        setContent(
            sensors = listOf(
                sensor(enabled = false).copy(attributes = listOf(Attribute(SENSOR_ID, "levels", "[1,2]", "listint"))),
            ),
            settings = listOf(setting("Toggle", "true", SensorSettingType.TOGGLE)),
        )
        composeTestRule.onNodeWithText("levels").assertDoesNotExist()
        composeTestRule.onNodeWithText("Toggle").assertDoesNotExist()

        sensors = sensors.map { it.copy(sensor = it.sensor.copy(enabled = true)) }

        scrollTo("levels")
        composeTestRule.onNodeWithText("[1, 2]").assertIsDisplayed()
        scrollTo("Toggle")
    }

    @Test
    fun `Given a sensor enabled after opening the screen when showing the update info then it does not ask to enable it`() {
        setContent(sensors = listOf(sensor(enabled = false)))
        composeTestRule.apply {
            val updateInfo = stringResource(commonR.string.sensor_update_type_info_worker_normal)
            val enableInfo = stringResource(commonR.string.sensor_update_type_info_enable)

            onNodeWithText(stringResource(commonR.string.sensor_update_type_chip_worker_normal)).performClick()
            onNodeWithText(updateInfo, substring = true).assert(hasText(enableInfo, substring = true))

            sensors = listOf(sensor(enabled = true))
            onNodeWithText(updateInfo, substring = true).assert(!hasText(enableInfo, substring = true))

            onNodeWithText(stringResource(commonR.string.ok)).performClick()
            onNodeWithText(updateInfo, substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun `Given a list setting dialog when selecting an option then it is submitted without saving`() {
        val submitted = mutableListOf<SettingDialogState>()
        setDialog(
            setting = setting("List", "a", SensorSettingType.LIST),
            entries = listOf(SettingEntry("a", "Option A"), SettingEntry("b", "Option B")),
            onSubmit = submitted::add,
        )

        composeTestRule.apply {
            onNodeWithText(stringResource(commonR.string.save)).assertDoesNotExist()
            onNodeWithText("Option B").performClick()
        }

        assertEquals(listOf("b"), submitted.map { it.setting.value })
    }

    @Test
    fun `Given a text setting dialog when typing and saving then the new value is submitted`() {
        val submitted = mutableListOf<SettingDialogState>()
        setDialog(setting = setting("Text", "old", SensorSettingType.STRING), onSubmit = submitted::add)

        composeTestRule.apply {
            onNodeWithText("old").performTextReplacement("new")
            assertTrue(submitted.isEmpty())
            onNodeWithText(stringResource(commonR.string.save)).performClick()
        }

        assertEquals(listOf("new"), submitted.map { it.setting.value })
    }

    @Test
    fun `Given a missing permission when its snackbar is shown then it disappears by itself`() {
        val viewModel = mockk<SensorDetailViewModel>(relaxed = true) {
            every { basicSensor } returns this@SensorDetailScreenTest.basicSensor
            every { sensor } returns MutableStateFlow(null)
            every { sensors } returns MutableStateFlow(emptyList())
            every { sensorSettings } returns MutableStateFlow(emptyList())
            every { showPrivacyHint } returns MutableStateFlow(false)
            every { sensorSettingsDialog } returns null
            every { serverNames } returns emptyMap()
            every { serversStateExpand } returns mutableStateOf(false)
            every { settingUpdateFrequency } returns SensorUpdateFrequencySetting.NORMAL
            every { permissionSnackbar } returns flowOf(
                PermissionSnackbar(commonR.string.enable_sensor_missing_permission_general, actionOpensSettings = true),
            )
        }
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            HATheme {
                SensorDetailScreen(
                    viewModel = viewModel,
                    onSetEnabled = { _, _ -> },
                    onToggleSettingSubmitted = {},
                    onDialogSettingClicked = {},
                    onDialogSettingSubmitted = {},
                )
            }
        }

        composeTestRule.apply {
            val message = stringResource(commonR.string.enable_sensor_missing_permission_general)
            mainClock.advanceTimeBy(1_000)
            onNodeWithText(message).assertIsDisplayed()

            mainClock.advanceTimeBy(15_000)
            onNodeWithText(message).assertDoesNotExist()
        }
    }

    private fun setContent(
        sensors: List<SensorWithAttributes>,
        settings: List<SensorSetting> = emptyList(),
        sensorsExpanded: Boolean = false,
    ) {
        this.sensors = sensors
        composeTestRule.setContent {
            HATheme {
                SensorDetailContent(
                    basicSensor = basicSensor,
                    sensor = this.sensors.maxByOrNull { it.sensor.enabled },
                    sensors = this.sensors,
                    sensorsExpanded = sensorsExpanded,
                    serverNames = mapOf(HOME_SERVER_ID to "Home", CABIN_SERVER_ID to "Cabin"),
                    sensorSettings = settings,
                    updateFrequency = SensorUpdateFrequencySetting.NORMAL,
                    showPrivacyHint = false,
                    settingTitle = { it },
                    settingEntries = { _, values -> values.map(String::uppercase) },
                    onSetEnabled = { enabled, serverId -> enabledChanges.add(enabled to serverId) },
                    onDiscardPrivacyHint = {},
                    onToggleSetting = toggledSettings::add,
                    onSettingClick = clickedSettings::add,
                )
            }
        }
    }

    private fun setDialog(
        setting: SensorSetting,
        entries: List<SettingEntry> = emptyList(),
        onSubmit: (SettingDialogState) -> Unit,
    ) {
        composeTestRule.setContent {
            HATheme {
                SensorDetailSettingDialog(
                    title = setting.name,
                    state = SettingDialogState(
                        setting = setting,
                        isLoading = false,
                        entries = entries,
                        entriesSelected = emptyList(),
                    ),
                    onDismiss = {},
                    onSubmit = onSubmit,
                )
            }
        }
    }

    private fun scrollTo(text: String) {
        composeTestRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
    }

    private fun isSwitch() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    private fun isButton() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun sensor(enabled: Boolean, serverId: Int = HOME_SERVER_ID) = SensorWithAttributes(
        sensor = Sensor(id = SENSOR_ID, serverId = serverId, enabled = enabled, state = "80", unitOfMeasurement = "%"),
        attributes = emptyList(),
    )

    private fun setting(name: String, value: String, type: SensorSettingType) = SensorSetting(
        sensorId = SENSOR_ID,
        name = name,
        value = value,
        valueType = type,
    )
}

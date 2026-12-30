package io.homeassistant.companion.android.settings.sensor.views

import android.content.Context
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.ClockFast
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAHint
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.sensors.SensorManager
import io.homeassistant.companion.android.common.util.openSystemAppSettings
import io.homeassistant.companion.android.database.sensor.Attribute
import io.homeassistant.companion.android.database.sensor.Sensor
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.homeassistant.companion.android.database.sensor.SensorSettingType
import io.homeassistant.companion.android.database.sensor.SensorWithAttributes
import io.homeassistant.companion.android.database.settings.SensorUpdateFrequencySetting
import io.homeassistant.companion.android.sensors.HealthConnectSensorManager
import io.homeassistant.companion.android.settings.sensor.SensorDetailViewModel
import io.homeassistant.companion.android.util.compose.TransparentChip
import io.homeassistant.companion.android.util.safeBottomPaddingValues
import io.homeassistant.companion.android.util.safeBottomWindowInsets
import kotlinx.coroutines.flow.Flow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SensorDetailScreen(
    viewModel: SensorDetailViewModel,
    onSetEnabled: (Boolean, Int?) -> Unit,
    onToggleSettingSubmitted: (SensorSetting) -> Unit,
    onDialogSettingClicked: (SensorSetting) -> Unit,
    onDialogSettingSubmitted: (SensorDetailViewModel.Companion.SettingDialogState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sensor by viewModel.sensor.collectAsStateWithLifecycle()
    val sensors by viewModel.sensors.collectAsStateWithLifecycle()
    val sensorSettings by viewModel.sensorSettings.collectAsStateWithLifecycle()
    val showPrivacyHint by viewModel.showPrivacyHint.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    PermissionSnackbarEffect(
        permissionSnackbar = viewModel.permissionSnackbar,
        snackbarHostState = snackbarHostState,
        sensorId = viewModel.sensorId,
        onEnableSensor = { serverId -> onSetEnabled(true, serverId) },
    )

    viewModel.sensorSettingsDialog?.let { dialogState ->
        val title = viewModel.getSettingTranslatedTitle(dialogState.setting.name)
        if (dialogState.setting.valueType.isMultiSelect()) {
            SensorDetailSettingSheet(
                title = title,
                state = dialogState,
                onDismiss = viewModel::cancelSettingWithDialog,
                onSave = onDialogSettingSubmitted,
            )
        } else {
            SensorDetailSettingDialog(
                title = title,
                state = dialogState,
                onDismiss = viewModel::cancelSettingWithDialog,
                onSubmit = onDialogSettingSubmitted,
            )
        }
    }

    SensorDetailContent(
        // The sensor is unknown when its manager is not available on the device
        basicSensor = viewModel.basicSensor,
        sensor = sensor,
        sensors = sensors,
        sensorsExpanded = viewModel.serversStateExpand.value,
        serverNames = viewModel.serverNames,
        sensorSettings = sensorSettings,
        updateFrequency = viewModel.settingUpdateFrequency,
        showPrivacyHint = showPrivacyHint,
        settingTitle = viewModel::getSettingTranslatedTitle,
        settingEntries = viewModel::getSettingEntries,
        onSetEnabled = onSetEnabled,
        onDiscardPrivacyHint = viewModel::discardShowPrivacyHint,
        onToggleSetting = onToggleSettingSubmitted,
        onSettingClick = onDialogSettingClicked,
        modifier = modifier,
        snackbarHostState = snackbarHostState,
    )
}

@Composable
private fun PermissionSnackbarEffect(
    permissionSnackbar: Flow<SensorDetailViewModel.Companion.PermissionSnackbar>,
    snackbarHostState: SnackbarHostState,
    sensorId: String,
    onEnableSensor: (serverId: Int?) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val currentOnEnableSensor by rememberUpdatedState(onEnableSensor)

    LaunchedEffect(permissionSnackbar, snackbarHostState) {
        permissionSnackbar.collect {
            val result = snackbarHostState.showSnackbar(
                message = resources.getString(it.message),
                actionLabel = resources.getString(commonR.string.settings),
                // Material 3 keeps a snackbar with an action on screen until it is dismissed by default
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                if (it.actionOpensSettings) {
                    context.openSensorPermissionSettings(sensorId)
                } else {
                    currentOnEnableSensor(it.serverId)
                }
            }
        }
    }
}

private fun Context.openSensorPermissionSettings(sensorId: String) {
    if (sensorId.startsWith("health_connect")) {
        HealthConnectSensorManager.getPermissionIntent()?.let(::startActivity)
    } else {
        openSystemAppSettings()
    }
}

@Composable
internal fun SensorDetailContent(
    basicSensor: SensorManager.BasicSensor?,
    sensor: SensorWithAttributes?,
    sensors: List<SensorWithAttributes>,
    sensorsExpanded: Boolean,
    serverNames: Map<Int, String>,
    sensorSettings: List<SensorSetting>,
    updateFrequency: SensorUpdateFrequencySetting,
    showPrivacyHint: Boolean,
    settingTitle: (name: String) -> String,
    settingEntries: suspend (setting: SensorSetting, values: List<String>) -> List<String>,
    onSetEnabled: (enabled: Boolean, serverId: Int?) -> Unit,
    onDiscardPrivacyHint: () -> Unit,
    onToggleSetting: (SensorSetting) -> Unit,
    onSettingClick: (SensorSetting) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    var showUpdateInfo by remember { mutableStateOf(false) }

    SensorDetailScaffold(snackbarHostState = snackbarHostState, modifier = modifier) { contentPadding ->
        if (basicSensor == null) return@SensorDetailScaffold

        if (showUpdateInfo) {
            SensorDetailUpdateInfoDialog(
                basicSensor = basicSensor,
                sensorEnabled = sensor?.sensor?.enabled == true,
                userSetting = updateFrequency,
                onDismiss = { showUpdateInfo = false },
            )
        }

        LazyColumn(
            modifier = Modifier.padding(contentPadding),
            contentPadding = safeBottomPaddingValues(applyHorizontal = false),
        ) {
            item {
                SensorDetailTopPanel(
                    basicSensor = basicSensor,
                    dbSensor = sensors,
                    sensorsExpanded = sensorsExpanded,
                    serverNames = serverNames,
                    onSetEnabled = onSetEnabled,
                )
            }
            item {
                Text(
                    text = stringResource(basicSensor.descriptionId),
                    style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
                    modifier = Modifier.padding(all = HADimens.SPACE4),
                )
            }
            if (showPrivacyHint) {
                item { PrivacyHint(onClose = onDiscardPrivacyHint) }
            }
            item {
                TransparentChip(
                    text = stringResource(updateTypeLabel(basicSensor.updateType, updateFrequency)),
                    icon = Mdi.ClockFast,
                    onClick = { showUpdateInfo = true },
                    modifier = Modifier.padding(start = HADimens.SPACE4, bottom = HADimens.SPACE8),
                )
            }
            if (sensor?.sensor?.enabled == true) {
                sensorAttributes(sensor.attributes)
                sensorSettings(
                    settings = sensorSettings,
                    settingTitle = settingTitle,
                    settingEntries = settingEntries,
                    onToggleSetting = onToggleSetting,
                    onSettingClick = onSettingClick,
                )
            }
        }
    }
}

@Composable
private fun SensorDetailScaffold(
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        // The insets are applied to the list and to the snackbar
        contentWindowInsets = WindowInsets(),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.windowInsetsPadding(safeBottomWindowInsets(applyHorizontal = false)),
            )
        },
        content = content,
    )
}

/**
 * Privacy hint for Google Play Store compliance. While required for Health sensors, it is shown for all sensors as
 * the privacy information is universally relevant and helps users understand how their sensor data is used.
 */
@Composable
private fun PrivacyHint(onClose: () -> Unit, modifier: Modifier = Modifier) {
    HAHint(
        text = stringResource(commonR.string.sensor_privacy),
        onClose = onClose,
        modifier = modifier
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .padding(horizontal = HADimens.SPACE4)
            .padding(bottom = HADimens.SPACE4),
    )
}

private fun updateTypeLabel(
    updateType: SensorManager.BasicSensor.UpdateType,
    updateFrequency: SensorUpdateFrequencySetting,
): Int = when (updateType) {
    SensorManager.BasicSensor.UpdateType.INTENT -> commonR.string.sensor_update_type_chip_intent

    SensorManager.BasicSensor.UpdateType.INTENT_ONLY -> commonR.string.sensor_update_type_chip_intent_only

    SensorManager.BasicSensor.UpdateType.WORKER -> when (updateFrequency) {
        SensorUpdateFrequencySetting.FAST_ALWAYS -> commonR.string.sensor_update_type_chip_worker_fast_always
        SensorUpdateFrequencySetting.FAST_WHILE_CHARGING -> commonR.string.sensor_update_type_chip_worker_fast_charging
        SensorUpdateFrequencySetting.NORMAL -> commonR.string.sensor_update_type_chip_worker_normal
    }

    SensorManager.BasicSensor.UpdateType.LOCATION -> commonR.string.sensor_update_type_chip_location

    SensorManager.BasicSensor.UpdateType.CUSTOM -> commonR.string.sensor_update_type_chip_custom
}

@Preview
@Composable
private fun SensorDetailContentPreview() {
    val basicSensor = SensorManager.BasicSensor(
        id = "battery_level",
        type = "sensor",
        name = commonR.string.basic_sensor_name_battery_level,
        descriptionId = commonR.string.sensor_description_battery_level,
        statelessIcon = Mdi.ClockFast,
        unitOfMeasurement = "%",
    )
    val sensor = SensorWithAttributes(
        sensor = Sensor(id = basicSensor.id, serverId = 0, enabled = true, state = "80", unitOfMeasurement = "%"),
        attributes = listOf(Attribute(basicSensor.id, "level", "80", "int")),
    )
    HAThemeForPreview {
        SensorDetailContent(
            basicSensor = basicSensor,
            sensor = sensor,
            sensors = listOf(sensor),
            sensorsExpanded = false,
            serverNames = emptyMap(),
            sensorSettings = listOf(SensorSetting(basicSensor.id, "Toggle", "true", SensorSettingType.TOGGLE)),
            updateFrequency = SensorUpdateFrequencySetting.NORMAL,
            showPrivacyHint = false,
            settingTitle = { it },
            settingEntries = { _, values -> values },
            onSetEnabled = { _, _ -> },
            onDiscardPrivacyHint = {},
            onToggleSetting = {},
            onSettingClick = {},
        )
    }
}

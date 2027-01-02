package io.homeassistant.companion.android.settings.sensor.views

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.composable.HAPlainButton
import io.homeassistant.companion.android.common.compose.composable.HARadioGroup
import io.homeassistant.companion.android.common.compose.composable.HATextField
import io.homeassistant.companion.android.common.compose.composable.RadioOption
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.sensors.SensorManager
import io.homeassistant.companion.android.database.sensor.SensorSettingType
import io.homeassistant.companion.android.database.settings.SensorUpdateFrequencySetting
import io.homeassistant.companion.android.settings.sensor.SensorDetailViewModel

/**
 * Dialog for the sensor settings with a single value: a list of options, saved as soon as one is selected, or a text or
 * number to type and save.
 */
@Composable
internal fun SensorDetailSettingDialog(
    title: String,
    state: SensorDetailViewModel.Companion.SettingDialogState,
    onDismiss: () -> Unit,
    onSubmit: (SensorDetailViewModel.Companion.SettingDialogState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isList = state.setting.valueType.listType
    var inputValue by remember(state.isLoading) { mutableStateOf(state.setting.value) }
    val submit = { value: String -> onSubmit(state.copy(setting = state.setting.copy(value = value))) }

    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = { SensorDetailDialogTitle(title) },
        text = {
            when {
                state.isLoading -> Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    HALoading()
                }

                isList -> SettingOptions(
                    entries = state.entries,
                    selectedId = inputValue,
                    onSelect = {
                        inputValue = it
                        submit(it)
                    },
                )

                else -> SettingTextField(
                    value = inputValue,
                    isNumber = state.setting.valueType == SensorSettingType.NUMBER,
                    onValueChange = { inputValue = it },
                )
            }
        },
        confirmButton = {
            // A list is saved when selecting a value
            if (!state.isLoading && !isList) {
                HAPlainButton(text = stringResource(commonR.string.save), onClick = { submit(inputValue) })
            }
        },
        dismissButton = {
            HAPlainButton(text = stringResource(commonR.string.cancel), onClick = onDismiss)
        },
    )
}

@Composable
private fun SettingOptions(entries: List<SettingEntry>, selectedId: String, onSelect: (id: String) -> Unit) {
    val options = remember(entries) { entries.map { RadioOption(it.id, it.primary, it.secondary) } }
    HARadioGroup(
        options = options,
        onSelect = { onSelect(it.selectionKey) },
        selectionKey = selectedId,
        spaceBy = HADimens.SPACE2,
        modifier = Modifier.verticalScroll(rememberScrollState()),
    )
}

@Composable
private fun SettingTextField(value: String, isNumber: Boolean, onValueChange: (String) -> Unit) {
    val keyboardController = LocalSoftwareKeyboardController.current
    HATextField(
        value = value,
        onValueChange = onValueChange,
        keyboardOptions = KeyboardOptions(
            imeAction = ImeAction.Done,
            keyboardType = if (isNumber) KeyboardType.Number else KeyboardType.Text,
        ),
        keyboardActions = KeyboardActions(onDone = { keyboardController?.hide() }),
    )
}

@Composable
internal fun SensorDetailUpdateInfoDialog(
    basicSensor: SensorManager.BasicSensor,
    sensorEnabled: Boolean,
    userSetting: SensorUpdateFrequencySetting,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = { SensorDetailDialogTitle(stringResource(commonR.string.sensor_update_type_info_title)) },
        text = {
            val canBeEnabled = basicSensor.type == "binary_sensor" || basicSensor.type == "sensor"
            val enableInfo = if (!sensorEnabled && canBeEnabled) {
                stringResource(commonR.string.sensor_update_type_info_enable)
            } else {
                ""
            }
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = enableInfo + updateTypeInfo(basicSensor.updateType, userSetting),
                    style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
                )
            }
        },
        confirmButton = {
            HAPlainButton(text = stringResource(commonR.string.ok), onClick = onDismiss)
        },
    )
}

@Composable
@ReadOnlyComposable
private fun updateTypeInfo(
    updateType: SensorManager.BasicSensor.UpdateType,
    userSetting: SensorUpdateFrequencySetting,
): String = when (updateType) {
    SensorManager.BasicSensor.UpdateType.INTENT -> stringResource(commonR.string.sensor_update_type_info_intent)

    SensorManager.BasicSensor.UpdateType.INTENT_ONLY -> stringResource(commonR.string.sensor_update_type_info_intent) +
        "\n\n" + stringResource(commonR.string.sensor_update_type_info_intent_only)

    SensorManager.BasicSensor.UpdateType.WORKER -> stringResource(
        when (userSetting) {
            SensorUpdateFrequencySetting.FAST_ALWAYS -> commonR.string.sensor_update_type_info_worker_fast_always
            SensorUpdateFrequencySetting.FAST_WHILE_CHARGING ->
                commonR.string.sensor_update_type_info_worker_fast_charging
            SensorUpdateFrequencySetting.NORMAL -> commonR.string.sensor_update_type_info_worker_normal
        },
    ) + "\n\n" + stringResource(
        commonR.string.sensor_update_type_info_worker_setting,
        stringResource(commonR.string.sensor_update_frequency),
    )

    SensorManager.BasicSensor.UpdateType.LOCATION -> stringResource(commonR.string.sensor_update_type_info_location)

    SensorManager.BasicSensor.UpdateType.CUSTOM -> stringResource(commonR.string.sensor_update_type_info_custom)
}

@Composable
private fun SensorDetailDialogTitle(text: String) {
    Text(text = text, style = HATextStyle.HeadlineMedium.copy(textAlign = TextAlign.Start))
}

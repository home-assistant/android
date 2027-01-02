package io.homeassistant.companion.android.settings.sensor.views

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAHorizontalDivider
import io.homeassistant.companion.android.common.compose.composable.HASwitch
import io.homeassistant.companion.android.common.compose.theme.HABorderWidth
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HARadius
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.common.sensors.SensorManager
import io.homeassistant.companion.android.common.util.fromHaName
import io.homeassistant.companion.android.database.sensor.Sensor
import io.homeassistant.companion.android.database.sensor.SensorWithAttributes

/**
 * Shows the state of the sensor and lets the user enable it, for each server when [sensorsExpanded] is `true` or for
 * all of them at once.
 */
@Composable
internal fun SensorDetailTopPanel(
    basicSensor: SensorManager.BasicSensor,
    dbSensor: List<SensorWithAttributes>,
    sensorsExpanded: Boolean,
    serverNames: Map<Int, String>,
    onSetEnabled: (enabled: Boolean, serverId: Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sensor = dbSensor.map { it.sensor }.maxByOrNull { it.enabled }

    Column(modifier = modifier.background(LocalHAColorScheme.current.colorSurfaceLow)) {
        SensorStateCard(
            basicSensor = basicSensor,
            sensor = sensor?.takeIf { it.enabled },
            modifier = Modifier.padding(horizontal = HADimens.SPACE4, vertical = HADimens.SPACE8),
        )
        Column(modifier = Modifier.animateContentSize()) {
            if (sensorsExpanded) {
                dbSensor.forEach { (thisSensor) ->
                    SensorDetailEnableRow(
                        basicSensor = basicSensor,
                        enabled = thisSensor.enabled,
                        serverName = serverNames[thisSensor.serverId],
                        onSetEnabled = { onSetEnabled(it, thisSensor.serverId) },
                    )
                }
            } else {
                SensorDetailEnableRow(
                    basicSensor = basicSensor,
                    enabled = sensor?.enabled == true,
                    serverName = null,
                    onSetEnabled = { onSetEnabled(it, null) },
                )
            }
        }
        HAHorizontalDivider()
    }
}

/** @param sensor the sensor to show the state of, or `null` when it is disabled */
@Composable
private fun SensorStateCard(basicSensor: SensorManager.BasicSensor, sensor: Sensor?, modifier: Modifier = Modifier) {
    val colorScheme = LocalHAColorScheme.current
    val shape = RoundedCornerShape(HARadius.XL)
    val textStyle = HATextStyle.Body.copy(
        color = if (sensor != null) colorScheme.colorTextPrimary else colorScheme.colorTextDisabled,
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(color = colorScheme.colorSurfaceDefault, shape = shape)
            .border(width = HABorderWidth.S, color = colorScheme.colorBorderNeutralQuiet, shape = shape)
            .padding(all = HADimens.SPACE4),
        horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = if (sensor != null && sensor.icon.isNotBlank()) {
            Mdi.fromHaName(sensor.icon)
        } else {
            basicSensor.statelessIcon
        }
        if (icon != null) {
            Icon(
                imageVector = icon.rememberImageVector(),
                contentDescription = stringResource(commonR.string.icon),
                tint = if (sensor != null) colorScheme.colorOnPrimaryNormal else colorScheme.colorTextDisabled,
                modifier = Modifier.size(HADimens.SPACE6),
            )
        }
        Text(
            text = stringResource(basicSensor.name),
            style = textStyle.copy(textAlign = TextAlign.Start),
            modifier = Modifier.weight(1f),
        )
        SelectionContainer(modifier = Modifier.weight(1f)) {
            Text(
                text = sensor?.displayState() ?: stringResource(commonR.string.disabled),
                style = textStyle.copy(textAlign = TextAlign.End),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
@ReadOnlyComposable
private fun Sensor.displayState(): String = when {
    state.isBlank() -> stringResource(commonR.string.enabled)
    unitOfMeasurement.isNullOrBlank() || state.toDoubleOrNull() == null -> state
    else -> "$state $unitOfMeasurement"
}

@Composable
private fun SensorDetailEnableRow(
    basicSensor: SensorManager.BasicSensor,
    enabled: Boolean,
    serverName: String?,
    onSetEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = LocalHAColorScheme.current
    val description = stringResource(
        when {
            basicSensor.type == "binary_sensor" || basicSensor.type == "sensor" -> commonR.string.enable_sensor
            enabled -> commonR.string.enabled
            else -> commonR.string.disabled
        },
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(if (enabled) colorScheme.colorFillPrimaryNormalResting else Color.Transparent)
            // One accessibility node announcing the description and the on/off state together
            .toggleable(value = enabled, role = Role.Switch, onValueChange = onSetEnabled)
            .heightIn(min = HADimens.SPACE16)
            .padding(all = HADimens.SPACE4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (serverName.isNullOrBlank()) description else "$serverName: $description",
            style = HATextStyle.Body.copy(
                color = colorScheme.colorTextPrimary,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Start,
            ),
            modifier = Modifier.weight(1f),
        )
        HASwitch(
            checked = enabled,
            onCheckedChange = null,
            modifier = Modifier.padding(start = HADimens.SPACE4),
        )
    }
}

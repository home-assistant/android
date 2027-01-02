package io.homeassistant.companion.android.settings.sensor.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HASwitch
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.database.sensor.Attribute
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.homeassistant.companion.android.database.sensor.SensorSettingType

internal fun LazyListScope.sensorAttributes(attributes: List<Attribute>) {
    if (attributes.isEmpty()) return

    item { SensorDetailSubheader(stringResource(commonR.string.attributes)) }
    items(attributes, key = { "${it.sensorId}-${it.name}" }) { attribute ->
        SensorDetailRow(
            title = attribute.name,
            summary = remember(attribute) { attribute.displayValue() },
            selectingEnabled = true,
        )
    }
}

private fun Attribute.displayValue(): String = when (valueType) {
    "listboolean" -> kotlinJsonMapper.decodeFromString<List<Boolean>>(value).toString()
    "listfloat" -> kotlinJsonMapper.decodeFromString<List<Float>>(value).toString()
    "listlong" -> kotlinJsonMapper.decodeFromString<List<Long>>(value).toString()
    "listint" -> kotlinJsonMapper.decodeFromString<List<Int>>(value).toString()
    "liststring" -> kotlinJsonMapper.decodeFromString<List<String>>(value).toString()
    else -> value
}

internal fun LazyListScope.sensorSettings(
    settings: List<SensorSetting>,
    settingTitle: (name: String) -> String,
    settingEntries: suspend (setting: SensorSetting, values: List<String>) -> List<String>,
    onToggleSetting: (SensorSetting) -> Unit,
    onSettingClick: (SensorSetting) -> Unit,
) {
    if (settings.isEmpty()) return

    item { SensorDetailSubheader(stringResource(commonR.string.sensor_settings)) }
    items(settings, key = { "${it.sensorId}-${it.name}" }) { setting ->
        val title = settingTitle(setting.name)
        when (setting.valueType) {
            SensorSettingType.TOGGLE -> SensorDetailSwitchRow(
                title = title,
                checked = setting.value == "true",
                enabled = setting.enabled,
                onCheckedChange = { onToggleSetting(setting.copy(value = it.toString())) },
            )

            SensorSettingType.LIST,
            SensorSettingType.LIST_APPS,
            SensorSettingType.LIST_BLUETOOTH,
            SensorSettingType.LIST_ZONES,
            SensorSettingType.LIST_BEACONS,
            -> SensorDetailRow(
                title = title,
                summary = settingEntriesSummary(setting, settingEntries),
                enabled = setting.enabled,
                onClick = { onSettingClick(setting) },
            )

            SensorSettingType.STRING, SensorSettingType.NUMBER -> SensorDetailRow(
                title = title,
                summary = setting.value,
                enabled = setting.enabled,
                onClick = { onSettingClick(setting) },
            )
        }
    }
}

@Composable
private fun settingEntriesSummary(
    setting: SensorSetting,
    settingEntries: suspend (setting: SensorSetting, values: List<String>) -> List<String>,
): String {
    val noneSelected = stringResource(commonR.string.none_selected)
    val summary by produceState(initialValue = "", setting, noneSelected) {
        val values = setting.value.split(", ").filter { it.isNotBlank() }
        value = if (values.isEmpty()) noneSelected else settingEntries(setting, values).joinToString(", ")
    }
    return summary
}

@Composable
private fun SensorDetailSubheader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = HATextStyle.BodyMedium.copy(
            color = LocalHAColorScheme.current.colorOnPrimaryNormal,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Start,
        ),
        modifier = modifier
            .padding(top = HADimens.SPACE2)
            .heightIn(min = HADimens.SPACE10)
            .padding(horizontal = HADimens.SPACE4)
            .wrapContentSize(align = Alignment.CenterStart),
    )
}

/** Row with a [title] and a [summary], which only reacts to touch when [onClick] is set. */
@Composable
private fun SensorDetailRow(
    title: String,
    summary: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selectingEnabled: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val colorScheme = LocalHAColorScheme.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .heightIn(min = HADimens.SPACE18)
            .padding(all = HADimens.SPACE4),
    ) {
        SensorDetailRowTitle(title = title, enabled = enabled)
        val summaryText = @Composable {
            Text(
                text = summary,
                style = HATextStyle.BodyMedium.copy(
                    color = if (enabled) colorScheme.colorTextSecondary else colorScheme.colorTextDisabled,
                    textAlign = TextAlign.Start,
                ),
            )
        }
        if (selectingEnabled) SelectionContainer { summaryText() } else summaryText()
    }
}

@Composable
private fun SensorDetailSwitchRow(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            // One accessibility node announcing the title and the on/off state together
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = HADimens.SPACE14)
            .padding(all = HADimens.SPACE4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SensorDetailRowTitle(title = title, enabled = enabled, modifier = Modifier.weight(1f))
        HASwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.padding(start = HADimens.SPACE4),
        )
    }
}

@Composable
private fun SensorDetailRowTitle(title: String, enabled: Boolean, modifier: Modifier = Modifier) {
    val colorScheme = LocalHAColorScheme.current
    Text(
        text = title,
        style = HATextStyle.Body.copy(
            color = if (enabled) colorScheme.colorTextPrimary else colorScheme.colorTextDisabled,
            textAlign = TextAlign.Start,
        ),
        modifier = modifier,
    )
}

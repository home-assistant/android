package io.homeassistant.companion.android.tiles

import android.content.Context
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import io.homeassistant.companion.android.common.R as commonR

private const val MODE_COLOR = 0xFF26313E.toInt()
private const val SELECTED_MODE_COLOR = 0xFF526477.toInt()
private const val MODES_PER_PAGE = 4
private const val MODE_MENU_BUTTON_WIDTH_DP = 72f
private const val MODE_MENU_ARROW_TEXT_SP = 24f
private const val MODE_MENU_BACK_TEXT_SP = 12f
private const val MODE_MENU_BACK_WIDTH_DP = 64f
private const val MODE_MENU_COLUMNS = 2
private const val MODE_MENU_TITLE_TEXT_SP = 14f
private const val MODE_MENU_LABEL_TEXT_SP = 10f
private const val MODE_DROPDOWN_TEXT_SP = 18f
private const val COMPACT_DUAL_MODE_ICON_DP = 16f
private const val DUAL_MODE_ICON_DP = 20f

internal fun thermostatModeButton(
    context: Context,
    content: ThermostatTileContent,
    mode: String,
    enabled: Boolean,
): LayoutElement {
    val clickable = enabled &&
        content.modeChangeEnabled &&
        (content.entity.climateControls?.hvacModes?.distinct()?.size ?: 0) > 1
    val icon = LayoutElementBuilders.Column.Builder()
        .addContent(modeIcon(mode, compact = true))
        .apply { if (clickable) addContent(thermostatText("▾", MODE_DROPDOWN_TEXT_SP, 0xFFFFFFFF.toInt())) }
        .build()
    return thermostatControlButton(
        content,
        icon,
        (TAP_ACTION_MODE_PAGE_PREFIX + "0").takeIf { clickable },
        context.getString(commonR.string.thermostat_tile_mode_description, thermostatModeLabel(context, mode)),
        ThermostatButtonStyle(color = THERMOSTAT_MODE_BUTTON_COLOR),
    )
}

internal fun thermostatModeMenu(context: Context, content: ThermostatTileContent): LayoutElement {
    val modes = content.entity.climateControls?.hvacModes.orEmpty().distinct().filter { it.isNotBlank() }
    val pages = modes.chunked(MODES_PER_PAGE)
    val page = (content.modePage ?: 0).coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val column = LayoutElementBuilders.Column.Builder()
        .addContent(
            thermostatText(context.getString(commonR.string.thermostat_tile_choose_mode), MODE_MENU_TITLE_TEXT_SP),
        )
    pages.getOrNull(page).orEmpty().chunked(MODE_MENU_COLUMNS).forEach { pair ->
        val buttons = pair.map { mode -> modeMenuButton(context, content, mode) }
        column.addContent(thermostatRow(buttons))
    }
    val navigation = mutableListOf<LayoutElement>()
    if (page > 0) {
        navigation.add(
            thermostatControlButton(
                content,
                thermostatText("‹", MODE_MENU_ARROW_TEXT_SP),
                TAP_ACTION_MODE_PAGE_PREFIX + (page - 1),
                context.getString(commonR.string.thermostat_tile_previous_modes),
                ThermostatButtonStyle(color = THERMOSTAT_NAV_BUTTON_COLOR),
            ),
        )
    }
    val back = context.getString(commonR.string.back)
    navigation.add(
        thermostatControlButton(
            content,
            thermostatText(back, MODE_MENU_BACK_TEXT_SP),
            TAP_ACTION_MODE_BACK,
            back,
            ThermostatButtonStyle(color = THERMOSTAT_NAV_BUTTON_COLOR, width = MODE_MENU_BACK_WIDTH_DP),
        ),
    )
    if (page + 1 < pages.size) {
        navigation.add(
            thermostatControlButton(
                content,
                thermostatText("›", MODE_MENU_ARROW_TEXT_SP),
                TAP_ACTION_MODE_PAGE_PREFIX + (page + 1),
                context.getString(commonR.string.thermostat_tile_more_modes),
                ThermostatButtonStyle(color = THERMOSTAT_NAV_BUTTON_COLOR),
            ),
        )
    }
    return column.addContent(thermostatRow(navigation)).build()
}

private fun modeMenuButton(context: Context, content: ThermostatTileContent, mode: String): LayoutElement {
    val label = thermostatModeLabel(context, mode)
    val selected = mode == content.entity.rawState
    val iconAndLabel = LayoutElementBuilders.Column.Builder()
        .addContent(modeIcon(mode))
        .addContent(thermostatText(label, MODE_MENU_LABEL_TEXT_SP))
        .build()
    return thermostatControlButton(
        content,
        iconAndLabel,
        TAP_ACTION_MODE_PREFIX + mode,
        if (selected) "$label, ${context.getString(commonR.string.thermostat_tile_selected)}" else label,
        ThermostatButtonStyle(
            color = if (selected) SELECTED_MODE_COLOR else MODE_COLOR,
            width = MODE_MENU_BUTTON_WIDTH_DP,
            borderColor = THERMOSTAT_TEXT_COLOR.takeIf { selected },
        ),
    )
}

private fun modeIcon(mode: String, compact: Boolean = false): LayoutElement = when (mode) {
    "heat_cool" -> {
        val size = if (compact) COMPACT_DUAL_MODE_ICON_DP else DUAL_MODE_ICON_DP
        thermostatRow(thermostatIcon(RESOURCE_HEAT, size), thermostatIcon(RESOURCE_COOL, size))
    }
    "heat" -> thermostatIcon(RESOURCE_HEAT)
    "cool" -> thermostatIcon(RESOURCE_COOL)
    "dry" -> thermostatIcon(RESOURCE_DRY)
    "fan_only" -> thermostatIcon(RESOURCE_FAN)
    "off" -> thermostatIcon(RESOURCE_POWER)
    else -> thermostatIcon(RESOURCE_AUTO)
}

internal fun thermostatModeLabel(context: Context, mode: String): String = context.getString(
    when (mode) {
        "heat" -> commonR.string.state_heat
        "cool" -> commonR.string.state_cool
        "heat_cool" -> commonR.string.state_heat_cool
        "auto" -> commonR.string.state_auto
        "dry" -> commonR.string.state_dry
        "fan_only" -> commonR.string.state_fan_only
        "off" -> commonR.string.state_off
        "unavailable" -> commonR.string.state_unavailable
        else -> commonR.string.state_unknown
    },
)

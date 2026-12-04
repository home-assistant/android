package io.homeassistant.companion.android.tiles

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.StateBuilders.State
import androidx.wear.protolayout.TimelineBuilders.Timeline
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay

private const val HEAT_COLOR = 0xFFFFAD70.toInt()
private const val COOL_COLOR = 0xFF8BCBFF.toInt()
private const val NAME_ARC_THICKNESS_DP = 30f
private const val FULL_CIRCLE_DEGREES = 360f
private const val HALF_CIRCLE_DEGREES = 180f
private const val SINGLE_TARGET_TEXT_SP = 30f
private const val MODE_STATUS_TEXT_SP = 24f
private const val ACTIVITY_TEXT_SP = 12f
private const val RANGE_TARGET_SHORT_TEXT_LENGTH = 3
private const val RANGE_TARGET_SMALL_TEXT_SP = 17f
private const val RANGE_TARGET_TEXT_SP = 23f
private const val RANGE_TARGET_CORNER_DP = 15f
private const val ADJUST_SYMBOL_TEXT_SP = 32f
private const val READING_SHORT_TEXT_LENGTH = 4
private const val READING_SMALL_TEXT_SP = 14f
private const val READING_TEXT_SP = 17f
private const val REFRESH_ICON_DP = 46f
private const val STACKED_ACTIVITY_TEXT_SP = 10f
private const val POWER_ICON_DP = 28f

/**
 * What a thermostat tile shows. [entityName] is null when the name isn't shown on the tile, and the
 * power button is only drawn when [showPowerButton] is set.
 */
internal data class ThermostatTileContent(
    val entity: EntityDisplay,
    val entityName: String?,
    val targetTemperature: Float?,
    val temperatureUnit: String,
    val showPowerButton: Boolean,
    val targetRange: Pair<Float, Float>? = null,
    val interaction: ThermostatInteraction = ThermostatInteraction(),
    val interactionState: State = State.Builder().build(),
    val modePage: Int? = null,
    val modeChangeEnabled: Boolean = true,
)

internal fun thermostatTimeline(context: Context, content: ThermostatTileContent): Timeline =
    Timeline.fromLayoutElement(
        if (content.modePage != null) {
            thermostatModeMenu(context, content)
        } else {
            LayoutElementBuilders.Box.Builder().apply {
                addContent(getControlsColumn(context, content))
                content.entityName?.let { addContent(getNameArc(it)) }
                setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setClickable(
                            Clickable.Builder().setId(MODIFIER_CLICK_REFRESH)
                                .setOnClick(
                                    ActionBuilders.LoadAction.Builder().setRequestState(
                                        content.interactionState,
                                    ).build(),
                                )
                                .build(),
                        ).build(),
                )
            }.build()
        },
    )

private fun getControlsColumn(context: Context, content: ThermostatTileContent): LayoutElement {
    val entity = content.entity
    val pending = content.interaction.pendingMode
    val mode = pending ?: entity.rawState
    val range = content.targetRange?.takeIf { mode == "heat_cool" && pending == null }
    val available = entity.rawState !in listOf("unavailable", "unknown")
    val enabled = available && pending == null
    val adjust = enabled && mode != "off" && entity.climateControls?.hvacAction != "off"
    val column = LayoutElementBuilders.Column.Builder()
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
    if (range != null) {
        column.addContent(
            thermostatRow(
                targetButton(context, content, range.first, true, adjust),
                targetButton(context, content, range.second, false, adjust),
            ),
        )
        column.addContent(controlRowSpacer())
        column.addContent(
            thermostatRow(
                tempButton(context, content, TAP_ACTION_RANGE_DOWN, adjust),
                currentReading(context, content, stackActivity = true),
                tempButton(context, content, TAP_ACTION_RANGE_UP, adjust),
            ),
        )
    } else {
        column.addContent(currentReading(context, content, stackActivity = false))
        column.addContent(controlRowSpacer())
        val target = content.targetTemperature?.takeIf { it.isFinite() && mode != "off" && pending == null }
        column.addContent(
            if (target != null) {
                thermostatRow(
                    tempButton(context, content, ThermostatTile.TAP_ACTION_DOWN, adjust),
                    thermostatText("${formatTemperature(target)}°", SINGLE_TARGET_TEXT_SP, targetColor(mode)),
                    tempButton(context, content, ThermostatTile.TAP_ACTION_UP, adjust),
                )
            } else {
                LayoutElementBuilders.Box.Builder()
                    .setHeight(DimensionBuilders.dp(THERMOSTAT_BUTTON_DP))
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .addContent(
                        thermostatText(thermostatModeLabel(context, mode), MODE_STATUS_TEXT_SP, targetColor(mode)),
                    )
                    .build()
            },
        )
    }
    return column.addContent(controlRowSpacer())
        .addContent(
            if (content.showPowerButton) {
                thermostatRow(
                    thermostatModeButton(context, content, mode, enabled),
                    powerButton(context, content, enabled),
                )
            } else {
                thermostatRow(thermostatModeButton(context, content, mode, enabled))
            },
        ).build()
}

private fun controlRowSpacer(): LayoutElement = LayoutElementBuilders.Spacer.Builder()
    .setHeight(DimensionBuilders.dp(2f))
    .build()

// The reading is a 48 dp refresh control in every layout.
private fun currentReading(context: Context, content: ThermostatTileContent, stackActivity: Boolean): LayoutElement {
    val current = formatTemperature(content.entity.climateControls?.currentTemperature) + content.temperatureUnit.trim()
    val action = content.entity.climateControls?.hvacAction
    val activity = if (content.interaction.pendingMode != null) {
        context.getString(commonR.string.state_pending)
    } else {
        action?.takeUnless {
            it == "off" && content.entity.rawState == "off"
        }?.let { getFriendlyHvacAction(context, it) }
    }
    val readingTextSize = if (current.length > READING_SHORT_TEXT_LENGTH) READING_SMALL_TEXT_SP else READING_TEXT_SP
    val temperature = thermostatText(current, readingTextSize, 0xFFFFFFFF.toInt())
    val reading = LayoutElementBuilders.Box.Builder()
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        .addContent(thermostatIcon(RESOURCE_REFRESH, REFRESH_ICON_DP, 0xFF548EE0.toInt()))
        .addContent(
            if (stackActivity && activity != null) {
                LayoutElementBuilders.Column.Builder()
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .addContent(temperature)
                    .addContent(thermostatText(activity, STACKED_ACTIVITY_TEXT_SP))
                    .build()
            } else {
                temperature
            },
        ).build()
    val refresh = thermostatControlButton(
        content,
        reading,
        MODIFIER_CLICK_REFRESH,
        listOfNotNull(current, activity, context.getString(commonR.string.refresh)).joinToString(", "),
        ThermostatButtonStyle(color = 0x00000000),
    )
    return if (!stackActivity && activity != null) {
        thermostatRow(refresh, thermostatText(activity, ACTIVITY_TEXT_SP))
    } else {
        refresh
    }
}

private fun targetButton(
    context: Context,
    content: ThermostatTileContent,
    value: Float,
    low: Boolean,
    enabled: Boolean,
): LayoutElement {
    val selected = if (low) content.interaction.lowSelected else content.interaction.highSelected
    val label = context.getString(if (low) commonR.string.state_heat else commonR.string.state_cool)
    val text = "${formatTemperature(value)}°"
    val description = context.getString(
        commonR.string.thermostat_tile_target_selection,
        label,
        text,
        context.getString(
            if (selected) commonR.string.thermostat_tile_selected else commonR.string.thermostat_tile_not_selected,
        ),
    )
    val background = if (low) {
        if (selected) 0xFF8F4952.toInt() else 0xFF3B252D.toInt()
    } else {
        if (selected) 0xFF224F70.toInt() else 0xFF222E4A.toInt()
    }
    val borderColor = if (low) 0xFFFFD4B3.toInt() else 0xFFA9DDFF.toInt()
    val textColor = when {
        low && selected -> 0xFFFFE0DF.toInt()
        low -> HEAT_COLOR
        else -> COOL_COLOR
    }
    val textSize = if (text.length > RANGE_TARGET_SHORT_TEXT_LENGTH) {
        RANGE_TARGET_SMALL_TEXT_SP
    } else {
        RANGE_TARGET_TEXT_SP
    }
    return thermostatControlButton(
        content,
        thermostatText(text, textSize, textColor),
        (if (low) TAP_ACTION_SELECT_LOW else TAP_ACTION_SELECT_HIGH).takeIf { enabled },
        description,
        ThermostatButtonStyle(
            color = background,
            cornerRadius = RANGE_TARGET_CORNER_DP,
            borderColor = borderColor.takeIf { selected },
        ),
    )
}

private fun tempButton(
    context: Context,
    content: ThermostatTileContent,
    action: String,
    enabled: Boolean,
): LayoutElement {
    val increase = action == ThermostatTile.TAP_ACTION_UP || action == TAP_ACTION_RANGE_UP
    val label = if (increase) "+" else "−"
    return thermostatControlButton(
        content,
        thermostatText(label, ADJUST_SYMBOL_TEXT_SP),
        action.takeIf { enabled },
        context.getString(
            if (increase) commonR.string.thermostat_tile_increase else commonR.string.thermostat_tile_decrease,
        ),
        ThermostatButtonStyle(color = THERMOSTAT_ADJUST_BUTTON_COLOR),
    )
}

private fun powerButton(context: Context, content: ThermostatTileContent, enabled: Boolean): LayoutElement =
    thermostatControlButton(
        content,
        thermostatIcon(
            RESOURCE_POWER,
            size = POWER_ICON_DP,
            tint = if (content.entity.rawState == "off") 0xFFED9292.toInt() else 0xFF45EDEE.toInt(),
        ),
        ThermostatTile.TAP_ACTION_TOGGLE.takeIf { enabled },
        context.getString(commonR.string.thermostat_tile_power_button_description),
        ThermostatButtonStyle(color = THERMOSTAT_MODE_BUTTON_COLOR),
    )

private fun targetColor(mode: String): Int = when (mode) {
    "heat" -> HEAT_COLOR
    "cool" -> COOL_COLOR
    else -> THERMOSTAT_TEXT_COLOR
}

private fun formatTemperature(value: Float?): String = when {
    value == null || !value.isFinite() -> "--"
    value % 1f == 0f -> value.toInt().toString()
    else -> value.toString()
}

private fun getFriendlyHvacAction(context: Context, hvacAction: String): String = when (hvacAction) {
    "heating" -> context.getString(commonR.string.climate_heating)
    "cooling" -> context.getString(commonR.string.climate_cooling)
    "idle" -> context.getString(commonR.string.state_idle)
    "off" -> context.getString(commonR.string.state_off)
    else -> hvacAction.replaceFirstChar { it.uppercase() }
}

private fun getNameArc(entityName: String): LayoutElement = LayoutElementBuilders.Arc.Builder()
    .setAnchorAngle(
        DimensionBuilders.DegreesProp.Builder(HALF_CIRCLE_DEGREES).build(),
    )
    .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_CENTER)
    .addContent(
        LayoutElementBuilders.ArcLine.Builder()
            .setLength(DimensionBuilders.DegreesProp.Builder(FULL_CIRCLE_DEGREES).build())
            .setThickness(DimensionBuilders.DpProp.Builder(NAME_ARC_THICKNESS_DP).build())
            .setColor(ColorBuilders.argb(0x00000000)) // Fully transparent
            .build(),
    )
    .addContent(
        LayoutElementBuilders.ArcText.Builder()
            .setText(entityName)
            .build(),
    )
    .build()

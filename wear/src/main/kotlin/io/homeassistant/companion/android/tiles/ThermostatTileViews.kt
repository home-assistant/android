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

internal const val RESOURCE_POWER = "power"
internal const val RESOURCE_HEAT = "mode:heat"
internal const val RESOURCE_COOL = "mode:cool"
internal const val RESOURCE_AUTO = "mode:auto"
internal const val RESOURCE_DRY = "mode:dry"
internal const val RESOURCE_FAN = "mode:fan_only"
private const val BUTTON_DP = 48f
private const val BUTTON_COLOR = 0xFF343C46.toInt()
private const val MODE_COLOR = 0xFF26313E.toInt()
private const val CONTROL_BUTTON_COLOR = 0xFF496AB5.toInt()
private const val CONTROL_MODE_COLOR = 0xFF355EA6.toInt()
private const val HEAT_COLOR = 0xFFFFAD70.toInt()
private const val COOL_COLOR = 0xFF8BCBFF.toInt()
private const val TEXT_COLOR = 0xFFE5E7EB.toInt()
private const val MODES_PER_PAGE = 4
private const val NAME_ARC_THICKNESS_DP = 30f
private const val FULL_CIRCLE_DEGREES = 360f
private const val HALF_CIRCLE_DEGREES = 180f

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
            getModeMenu(context, content)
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
            row(
                targetButton(context, content, range.first, true, adjust),
                targetButton(context, content, range.second, false, adjust),
            ),
        )
        column.addContent(controlRowSpacer())
        column.addContent(
            row(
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
                row(
                    tempButton(context, content, ThermostatTile.TAP_ACTION_DOWN, adjust),
                    tileText("${formatTemperature(target)}°", 30f, targetColor(mode)),
                    tempButton(context, content, ThermostatTile.TAP_ACTION_UP, adjust),
                )
            } else {
                LayoutElementBuilders.Box.Builder()
                    .setHeight(DimensionBuilders.dp(BUTTON_DP))
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .addContent(tileText(modeLabel(context, mode), 24f, targetColor(mode)))
                    .build()
            },
        )
    }
    return column.addContent(controlRowSpacer())
        .addContent(
            if (content.showPowerButton) {
                row(modeButton(context, content, mode, enabled), powerButton(context, content, enabled))
            } else {
                row(modeButton(context, content, mode, enabled))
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
    val temperature = tileText(current, if (current.length > 4) 14f else 17f, 0xFFFFFFFF.toInt())
    val reading = LayoutElementBuilders.Box.Builder()
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        .addContent(tileIcon(RESOURCE_REFRESH, 46f, 0xFF548EE0.toInt()))
        .addContent(
            if (stackActivity && activity != null) {
                LayoutElementBuilders.Column.Builder()
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .addContent(temperature)
                    .addContent(tileText(activity, 10f))
                    .build()
            } else {
                temperature
            },
        ).build()
    val refresh = controlButton(
        content,
        reading,
        MODIFIER_CLICK_REFRESH,
        listOfNotNull(current, activity, context.getString(commonR.string.refresh)).joinToString(", "),
        0x00000000,
    )
    return if (!stackActivity && activity != null) row(refresh, tileText(activity, 12f)) else refresh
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
        if (selected) 0xFFBF7278.toInt() else 0xFF3B252D.toInt()
    } else {
        if (selected) 0xFF285D85.toInt() else 0xFF222E4A.toInt()
    }
    val textColor = when {
        low && selected -> 0xFFFFE0DF.toInt()
        low -> HEAT_COLOR
        else -> COOL_COLOR
    }
    return controlButton(
        content,
        tileText(text, if (text.length > 3) 17f else 23f, textColor),
        (if (low) TAP_ACTION_SELECT_LOW else TAP_ACTION_SELECT_HIGH).takeIf { enabled },
        description,
        background,
        cornerRadius = 15f,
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
    return controlButton(
        content,
        tileText(label, 32f),
        action.takeIf { enabled },
        context.getString(
            if (increase) commonR.string.thermostat_tile_increase else commonR.string.thermostat_tile_decrease,
        ),
        CONTROL_BUTTON_COLOR,
    )
}

private fun powerButton(context: Context, content: ThermostatTileContent, enabled: Boolean): LayoutElement =
    controlButton(
        content,
        tileIcon(
            RESOURCE_POWER,
            size = 28f,
            tint = if (content.entity.rawState == "off") 0xFFED9292.toInt() else 0xFF45EDEE.toInt(),
        ),
        ThermostatTile.TAP_ACTION_TOGGLE.takeIf { enabled },
        context.getString(commonR.string.thermostat_tile_power_button_description),
        CONTROL_MODE_COLOR,
    )

private fun modeButton(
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
        .apply { if (clickable) addContent(tileText("▾", 18f, 0xFFFFFFFF.toInt())) }
        .build()
    return controlButton(
        content,
        icon,
        (TAP_ACTION_MODE_PAGE_PREFIX + "0").takeIf { clickable },
        context.getString(commonR.string.thermostat_tile_mode_description, modeLabel(context, mode)),
        CONTROL_MODE_COLOR,
    )
}

private fun getModeMenu(context: Context, content: ThermostatTileContent): LayoutElement {
    val modes = content.entity.climateControls?.hvacModes.orEmpty().distinct().filter { it.isNotBlank() }
    val pages = modes.chunked(MODES_PER_PAGE)
    val page = (content.modePage ?: 0).coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val column = LayoutElementBuilders.Column.Builder()
        .addContent(tileText(context.getString(commonR.string.thermostat_tile_choose_mode), 14f))
    pages.getOrNull(page).orEmpty().chunked(2).forEach { pair ->
        val buttons = pair.map { mode ->
            val label = modeLabel(context, mode)
            val iconAndLabel = LayoutElementBuilders.Column.Builder()
                .addContent(modeIcon(mode))
                .addContent(tileText(label, 10f))
                .build()
            controlButton(
                content,
                iconAndLabel,
                TAP_ACTION_MODE_PREFIX + mode,
                label,
                if (mode == content.entity.rawState) 0xFF526477.toInt() else MODE_COLOR,
                72f,
            )
        }
        column.addContent(row(*buttons.toTypedArray()))
    }
    val navigation = mutableListOf<LayoutElement>()
    if (page > 0) {
        navigation.add(
            controlButton(
                content,
                tileText("‹", 24f),
                TAP_ACTION_MODE_PAGE_PREFIX + (page - 1),
                context.getString(commonR.string.thermostat_tile_previous_modes),
                BUTTON_COLOR,
            ),
        )
    }
    val back = context.getString(commonR.string.back)
    navigation.add(controlButton(content, tileText(back, 12f), TAP_ACTION_MODE_BACK, back, BUTTON_COLOR, 64f))
    if (page + 1 < pages.size) {
        navigation.add(
            controlButton(
                content,
                tileText("›", 24f),
                TAP_ACTION_MODE_PAGE_PREFIX + (page + 1),
                context.getString(commonR.string.thermostat_tile_more_modes),
                BUTTON_COLOR,
            ),
        )
    }
    return column.addContent(row(*navigation.toTypedArray())).build()
}

private fun controlButton(
    content: ThermostatTileContent,
    child: LayoutElement,
    action: String?,
    description: String,
    color: Int,
    width: Float = BUTTON_DP,
    cornerRadius: Float = if (width == BUTTON_DP) BUTTON_DP / 2 else 16f,
): LayoutElement = LayoutElementBuilders.Box.Builder()
    .setWidth(DimensionBuilders.dp(width))
    .setHeight(DimensionBuilders.dp(BUTTON_DP))
    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
    .addContent(child)
    .setModifiers(
        ModifiersBuilders.Modifiers.Builder().apply {
            setBackground(
                ModifiersBuilders.Background.Builder()
                    .setColor(
                        ColorBuilders.argb(
                            if (action == null &&
                                color in listOf(BUTTON_COLOR, CONTROL_BUTTON_COLOR)
                            ) {
                                0xFF25272A.toInt()
                            } else {
                                color
                            },
                        ),
                    )
                    .setCorner(
                        ModifiersBuilders.Corner.Builder()
                            .setRadius(DimensionBuilders.dp(cornerRadius))
                            .build(),
                    ).build(),
            )
            setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(description).build())
            action?.let {
                setClickable(
                    Clickable.Builder().setId(it)
                        .setOnClick(
                            ActionBuilders.LoadAction.Builder().setRequestState(content.interactionState).build(),
                        )
                        .build(),
                )
            }
        }.build(),
    ).build()

private fun row(vararg children: LayoutElement): LayoutElement = LayoutElementBuilders.Row.Builder().apply {
    setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
    children.forEachIndexed { index, child ->
        if (index > 0) addContent(LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(2f)).build())
        addContent(child)
    }
}.build()

private fun tileText(text: String, size: Float, color: Int = TEXT_COLOR): LayoutElement =
    LayoutElementBuilders.Text.Builder()
        .setText(text)
        .setMaxLines(1)
        .setFontStyle(
            LayoutElementBuilders.FontStyle.Builder()
                .setSize(DimensionBuilders.sp(size))
                .setColor(ColorBuilders.argb(color))
                .build(),
        )
        .build()

private fun tileIcon(id: String, size: Float = 24f, tint: Int? = null): LayoutElement =
    LayoutElementBuilders.Image.Builder()
        .setResourceId(id).setWidth(DimensionBuilders.dp(size)).setHeight(DimensionBuilders.dp(size))
        .apply {
            tint?.let {
                setColorFilter(LayoutElementBuilders.ColorFilter.Builder().setTint(ColorBuilders.argb(it)).build())
            }
        }
        .build()

private fun modeIcon(mode: String, compact: Boolean = false): LayoutElement = when (mode) {
    "heat_cool" -> {
        val size = if (compact) 16f else 20f
        row(tileIcon(RESOURCE_HEAT, size), tileIcon(RESOURCE_COOL, size))
    }
    "heat" -> tileIcon(RESOURCE_HEAT)
    "cool" -> tileIcon(RESOURCE_COOL)
    "dry" -> tileIcon(RESOURCE_DRY)
    "fan_only" -> tileIcon(RESOURCE_FAN)
    "off" -> tileIcon(RESOURCE_POWER)
    else -> tileIcon(RESOURCE_AUTO)
}

private fun modeLabel(context: Context, mode: String): String = context.getString(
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

private fun targetColor(mode: String): Int = when (mode) {
    "heat" -> HEAT_COLOR
    "cool" -> COOL_COLOR
    else -> TEXT_COLOR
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

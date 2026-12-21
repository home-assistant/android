package io.homeassistant.companion.android.tiles

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ModifiersBuilders.Clickable

internal const val RESOURCE_POWER = "power"
internal const val RESOURCE_HEAT = "mode:heat"
internal const val RESOURCE_COOL = "mode:cool"
internal const val RESOURCE_AUTO = "mode:auto"
internal const val RESOURCE_DRY = "mode:dry"
internal const val RESOURCE_FAN = "mode:fan_only"
internal const val THERMOSTAT_BUTTON_DP = 48f
internal const val THERMOSTAT_NAV_BUTTON_COLOR = 0xFF343C46.toInt()
internal const val THERMOSTAT_ADJUST_BUTTON_COLOR = 0xFF496AB5.toInt()
internal const val THERMOSTAT_MODE_BUTTON_COLOR = 0xFF355EA6.toInt()
internal const val THERMOSTAT_TEXT_COLOR = 0xFFE5E7EB.toInt()
private const val ROUND_BUTTON_CORNER_DP = THERMOSTAT_BUTTON_DP / 2
private const val WIDE_BUTTON_CORNER_DP = 16f
private const val DEFAULT_ICON_DP = 24f
private const val SELECTION_BORDER_DP = 2f

internal data class ThermostatButtonStyle(
    val color: Int,
    val width: Float = THERMOSTAT_BUTTON_DP,
    val cornerRadius: Float = if (width == THERMOSTAT_BUTTON_DP) ROUND_BUTTON_CORNER_DP else WIDE_BUTTON_CORNER_DP,
    val borderColor: Int? = null,
)

internal fun thermostatControlButton(
    content: ThermostatTileContent,
    child: LayoutElement,
    action: String?,
    description: String,
    style: ThermostatButtonStyle,
): LayoutElement = LayoutElementBuilders.Box.Builder()
    .setWidth(DimensionBuilders.dp(style.width))
    .setHeight(DimensionBuilders.dp(THERMOSTAT_BUTTON_DP))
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
                                style.color in listOf(THERMOSTAT_NAV_BUTTON_COLOR, THERMOSTAT_ADJUST_BUTTON_COLOR)
                            ) {
                                0xFF25272A.toInt()
                            } else {
                                style.color
                            },
                        ),
                    )
                    .setCorner(
                        ModifiersBuilders.Corner.Builder()
                            .setRadius(DimensionBuilders.dp(style.cornerRadius))
                            .build(),
                    ).build(),
            )
            style.borderColor?.let {
                setBorder(
                    ModifiersBuilders.Border.Builder()
                        .setWidth(DimensionBuilders.dp(SELECTION_BORDER_DP))
                        .setColor(ColorBuilders.argb(it))
                        .build(),
                )
            }
            setSemantics(
                ModifiersBuilders.Semantics.Builder()
                    .setContentDescription(description)
                    .apply { if (action != null) setRole(ModifiersBuilders.SEMANTICS_ROLE_BUTTON) }
                    .build(),
            )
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

internal fun thermostatRow(vararg children: LayoutElement): LayoutElement = thermostatRow(children.asList())

internal fun thermostatRow(children: List<LayoutElement>): LayoutElement = LayoutElementBuilders.Row.Builder().apply {
    setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
    children.forEachIndexed { index, child ->
        if (index > 0) addContent(LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(2f)).build())
        addContent(child)
    }
}.build()

internal fun thermostatText(text: String, size: Float, color: Int = THERMOSTAT_TEXT_COLOR): LayoutElement =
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

internal fun thermostatIcon(id: String, size: Float = DEFAULT_ICON_DP, tint: Int? = null): LayoutElement =
    LayoutElementBuilders.Image.Builder()
        .setResourceId(id).setWidth(DimensionBuilders.dp(size)).setHeight(DimensionBuilders.dp(size))
        .apply {
            tint?.let {
                setColorFilter(LayoutElementBuilders.ColorFilter.Builder().setTint(ColorBuilders.argb(it)).build())
            }
        }
        .build()

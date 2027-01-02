package io.homeassistant.companion.android.widgets.grid

import android.os.Parcelable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.glance.GlanceTheme
import androidx.glance.color.ColorProvider as DayNightColorProvider
import androidx.glance.unit.ColorProvider
import io.homeassistant.companion.android.common.compose.theme.DarkHAColorScheme
import io.homeassistant.companion.android.common.compose.theme.LightHAColorScheme
import io.homeassistant.companion.android.common.data.integration.EntityExt
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.widgets.common.ThemedGlanceWidgetState
import kotlinx.collections.immutable.ImmutableList
import kotlinx.parcelize.Parcelize

@Parcelize
internal data object GridButtonState : Parcelable

internal sealed interface GridWidgetState : ThemedGlanceWidgetState {
    companion object {
        @Composable
        @ReadOnlyComposable
        fun GridWidgetState.getButtonColors(): GridButtonColors {
            return when (backgroundType) {
                WidgetBackgroundType.DYNAMICCOLOR -> GridButtonColors(
                    backgroundColor = GlanceTheme.colors.primaryContainer,
                    contentColor = GlanceTheme.colors.onPrimaryContainer,
                    activeBackgroundColor = GlanceTheme.colors.primary,
                    activeContentColor = GlanceTheme.colors.onPrimary,
                    nonInteractiveBackgroundColor = GlanceTheme.colors.surfaceVariant,
                    nonInteractiveContentColor = GlanceTheme.colors.onSurfaceVariant,
                )
                else -> GridButtonColors.Default
            }
        }
    }
}

internal object LoadingGridState : GridWidgetState

internal data class GridStateWithData(
    val serverId: Int,
    val label: String?,
    val items: ImmutableList<GridButtonData>,
    override val backgroundType: WidgetBackgroundType = WidgetBackgroundType.DAYNIGHT,
    override val textColor: String? = null,
) : GridWidgetState

internal data class GridButtonData(
    val id: String,
    val label: String,
    val icon: String,
    val state: String? = null,
    val isActive: Boolean = false,
) {
    /** Whether tapping this tile triggers a Home Assistant action. */
    val isInteractive: Boolean
        get() = id.substringBefore('.') in EntityExt.APP_PRESS_ACTION_DOMAINS
}

internal data class GridButtonColors(
    val backgroundColor: ColorProvider,
    val contentColor: ColorProvider,
    val activeBackgroundColor: ColorProvider = backgroundColor,
    val activeContentColor: ColorProvider = contentColor,
    val nonInteractiveBackgroundColor: ColorProvider = backgroundColor,
    val nonInteractiveContentColor: ColorProvider = contentColor,
) {
    companion object {
        val Default
            @Composable
            @ReadOnlyComposable
            get() = GridButtonColors(
                backgroundColor = GlanceTheme.colors.primary,
                contentColor = GlanceTheme.colors.onPrimary,
                nonInteractiveBackgroundColor = DayNightColorProvider(
                    day = LightHAColorScheme.colorFillDisabledNormalResting,
                    night = DarkHAColorScheme.colorFillDisabledNormalResting,
                ),
                nonInteractiveContentColor = DayNightColorProvider(
                    day = LightHAColorScheme.colorTextSecondary,
                    night = DarkHAColorScheme.colorTextSecondary,
                ),
            )
    }
}

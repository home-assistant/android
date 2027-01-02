package io.homeassistant.companion.android.widgets.common

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.toColorInt
import androidx.glance.GlanceTheme
import androidx.glance.color.ColorProviders
import androidx.glance.material.ColorProviders
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.util.compose.HomeAssistantGlanceTheme
import io.homeassistant.companion.android.util.compose.glanceHaLightColors

/**
 * Shared theme properties for Glance widgets supporting dynamic color, day/night, and transparent backgrounds.
 */
internal interface ThemedGlanceWidgetState {
    val backgroundType: WidgetBackgroundType
        get() = if (SdkVersion.isAtLeast(Build.VERSION_CODES.S)) {
            WidgetBackgroundType.DYNAMICCOLOR
        } else {
            WidgetBackgroundType.DAYNIGHT
        }
    val textColor: String?
        get() = null
}

/** Resolves the text color configured for a transparent widget background, falling back to the light surface color. */
internal fun ThemedGlanceWidgetState.resolveTransparentTextColor(): Color =
    Color(textColor?.toColorInt() ?: glanceHaLightColors.onSurface.toArgb())

/** Returns the Glance [ColorProviders] for this widget state's configured background type. */
@Composable
@ReadOnlyComposable
internal fun ThemedGlanceWidgetState.getColors(): ColorProviders = when (backgroundType) {
    WidgetBackgroundType.DYNAMICCOLOR -> GlanceTheme.colors
    WidgetBackgroundType.DAYNIGHT -> HomeAssistantGlanceTheme.colors
    WidgetBackgroundType.TRANSPARENT -> ColorProviders(
        glanceHaLightColors.copy(
            background = Color.Transparent,
            onSurface = resolveTransparentTextColor(),
        ),
    )
}

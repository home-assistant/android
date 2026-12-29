package io.homeassistant.companion.android.common.compose.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier

/**
 * A custom theme built on top of [androidx.compose.material3.MaterialTheme] with Home Assistant colors.
 *
 * @param darkTheme Whether to use the dark theme. Defaults to the system setting.
 * @param content The content of the theme.
 */
@Composable
fun HATheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colorScheme = if (darkTheme) DarkHAColorScheme else LightHAColorScheme
    val inverseColorScheme = if (darkTheme) LightHAColorScheme else DarkHAColorScheme
    CompositionLocalProvider(
        LocalHAColorScheme provides colorScheme,
        // MaterialTheme does not provide a content color outside of Material containers.
        LocalContentColor provides colorScheme.colorTextPrimary,
    ) {
        MaterialTheme(
            content = content,
            colorScheme = MaterialTheme.colorScheme.copy(
                // Override the surface so that Composable like Scaffold use the right background color without
                // manually injecting the color.
                surface = colorScheme.colorSurfaceDefault,
                background = colorScheme.colorSurfaceDefault,
                // Used by Scaffold and Surface to provide the content color inherited by ripples.
                onSurface = colorScheme.colorTextPrimary,
                onBackground = colorScheme.colorTextPrimary,
                // Used by ModalBottomSheetDefaults.containerColor
                surfaceContainerLow = colorScheme.colorSurfaceDefault,
                // Used by AlertDialog container (DialogTokens.ContainerColor)
                surfaceContainerHigh = colorScheme.colorSurfaceDefault,
                // Used for text selection
                primary = colorScheme.colorOnPrimaryNormal,
                // Used by Snackbar container (SnackbarTokens.ContainerColor)
                inverseSurface = inverseColorScheme.colorSurfaceLow,
                // Used by Snackbar text (SnackbarTokens.SupportingTextColor)
                inverseOnSurface = inverseColorScheme.colorTextPrimary,
                // Used by Snackbar action label (SnackbarTokens.ActionLabelTextColor)
                inversePrimary = colorScheme.colorOnPrimaryNormal,
            ),
        )
    }
}

/**
 * Small wrapper around [HATheme] for previews/screenshot tests which:
 * - applies the theme
 * - adds a container with a background color around the content
 * - applies the layout direction of the preview locale
 */
@Composable
fun HAThemeForPreview(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    HATheme {
        Box(
            modifier = modifier.background(LocalHAColorScheme.current.colorSurfaceDefault),
            content = content,
        )
    }
}

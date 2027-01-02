package io.homeassistant.companion.android.widgets.common

import androidx.compose.runtime.Composable
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.size
import androidx.glance.preview.ExperimentalGlancePreviewApi
import androidx.glance.preview.Preview
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import io.homeassistant.companion.android.util.compose.HomeAssistantGlanceTheme

@Composable
internal fun GlanceLoadingScreen(modifier: GlanceModifier = GlanceModifier) {
    Column(
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.semantics { testTag = "LoadingScreen" },
    ) {
        CircularProgressIndicator(
            color = GlanceTheme.colors.primary,
            modifier = GlanceModifier.size(HomeAssistantGlanceTheme.dimensions.iconSize),
        )
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Composable
@Preview
private fun LoadingPreview() {
    HomeAssistantGlanceTheme(GlanceTheme.colors) {
        GlanceLoadingScreen()
    }
}

package io.homeassistant.companion.android.modes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.composable.HASettingsCard
import io.homeassistant.companion.android.common.compose.composable.HASwitch
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.util.safeBottomWindowInsets

@Composable
internal fun HomeAssistantModeScreen(
    display: HomeAssistantModeViewModel.Display?,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val modifier = Modifier.fillMaxSize().windowInsetsPadding(safeBottomWindowInsets(applyHorizontal = false))
    if (display == null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) { HALoading() }
    } else {
        Column(modifier = modifier.verticalScroll(rememberScrollState()).padding(HADimens.SPACE4)) {
            ModeSwitch(display, enabled && !display.updating, onToggle)
        }
    }
}

@Composable
private fun ModeSwitch(display: HomeAssistantModeViewModel.Display, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    val colors = LocalHAColorScheme.current
    HASettingsCard(
        modifier = Modifier.toggleable(
            value = display.checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onToggle,
        ),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(HADimens.SPACE1)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE3),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(commonR.string.home_assistant_mode_title),
                    modifier = Modifier.weight(1f),
                    style = HATextStyle.Body,
                    color = colors.colorTextPrimary,
                    textAlign = TextAlign.Start,
                )
                HASwitch(checked = display.checked, onCheckedChange = null, enabled = enabled)
            }
            Text(
                text = stringResource(display.summary),
                style = HATextStyle.BodyMedium,
                color = colors.colorTextSecondary,
                textAlign = TextAlign.Start,
            )
        }
    }
}

@Preview
@Composable
private fun HomeAssistantModeScreenPreview() {
    HAThemeForPreview {
        HomeAssistantModeScreen(
            display = HomeAssistantModeViewModel.Display(
                checked = false,
                summary = commonR.string.home_assistant_mode_summary,
            ),
            enabled = true,
            onToggle = {},
        )
    }
}

package io.homeassistant.companion.android.modes

import androidx.annotation.StringRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.composable.HASettingsCard
import io.homeassistant.companion.android.common.compose.composable.HASwitch
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HARadius
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.util.plus
import io.homeassistant.companion.android.util.safeBottomPaddingValues
import io.homeassistant.companion.android.util.safeBottomWindowInsets

/**
 * The Modes screen: the switch that adds the mode for Home Assistant to Android's Modes and removes it.
 *
 * @param uiState what to show
 * @param enabled whether the switch can be used at all, `false` while the settings are locked
 * @param snackbarHostState shows the messages about a change that failed
 * @param onToggle called with the requested state when the user uses the switch
 */
@Composable
internal fun HomeAssistantModeScreen(
    uiState: HomeAssistantModeViewModel.UiState,
    enabled: Boolean,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onToggle: (Boolean) -> Unit,
) {
    Scaffold(
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(safeBottomPaddingValues(applyHorizontal = false)),
            )
        },
        contentWindowInsets = WindowInsets(),
    ) { contentPadding ->
        val modifier = Modifier
            .padding(contentPadding)
            .fillMaxSize()
        when (uiState) {
            HomeAssistantModeViewModel.UiState.Loading ->
                Box(
                    modifier = modifier.windowInsetsPadding(safeBottomWindowInsets(applyHorizontal = false)),
                    contentAlignment = Alignment.Center,
                ) { HALoading() }

            is HomeAssistantModeViewModel.UiState.Content ->
                Column(
                    // The space for the navigation bar is inside the scrolling content, so the content scrolls under it
                    modifier = modifier
                        .verticalScroll(rememberScrollState())
                        .padding(
                            PaddingValues(all = HADimens.SPACE4) + safeBottomPaddingValues(applyHorizontal = false),
                        ),
                ) {
                    ModeSwitch(
                        checked = uiState.checked,
                        summary = uiState.summary,
                        enabled = enabled && !uiState.updating,
                        onToggle = onToggle,
                    )
                }
        }
    }
}

@Composable
private fun ModeSwitch(checked: Boolean, @StringRes summary: Int, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    val colors = LocalHAColorScheme.current
    val interactionSource = remember { MutableInteractionSource() }
    HASettingsCard(
        // One accessibility node announcing the label and the on/off state together
        modifier = Modifier.clip(RoundedCornerShape(HARadius.XL))
            .toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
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
                    color = if (enabled) colors.colorTextPrimary else colors.colorTextDisabled,
                    textAlign = TextAlign.Start,
                )
                HASwitch(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = enabled,
                    interactionSource = interactionSource,
                )
            }
            Text(
                text = stringResource(summary),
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
            uiState = HomeAssistantModeViewModel.UiState.Content(
                checked = false,
                summary = commonR.string.home_assistant_mode_summary,
            ),
            enabled = true,
            onToggle = {},
        )
    }
}

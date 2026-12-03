package io.homeassistant.companion.android.modes

import androidx.compose.runtime.Composable
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.util.compose.HAPreviews

class HomeAssistantModeScreenScreenshotTest {

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Modes settings is loading`() {
        HAThemeForPreview {
            HomeAssistantModeScreen(uiState = HomeAssistantModeViewModel.UiState.Loading, enabled = true, onToggle = {})
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Modes settings with the mode not added`() {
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

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Modes settings with the mode added`() {
        HAThemeForPreview {
            HomeAssistantModeScreen(
                uiState = HomeAssistantModeViewModel.UiState.Content(
                    checked = true,
                    summary = commonR.string.home_assistant_mode_summary,
                ),
                enabled = true,
                onToggle = {},
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Modes settings while the mode is being changed`() {
        HAThemeForPreview {
            HomeAssistantModeScreen(
                uiState = HomeAssistantModeViewModel.UiState.Content(
                    checked = true,
                    summary = commonR.string.home_assistant_mode_summary,
                    updating = true,
                ),
                enabled = true,
                onToggle = {},
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Modes settings without access`() {
        HAThemeForPreview {
            HomeAssistantModeScreen(
                uiState = HomeAssistantModeViewModel.UiState.Content(
                    checked = false,
                    summary = commonR.string.home_assistant_mode_summary_no_access,
                ),
                enabled = true,
                onToggle = {},
            )
        }
    }
}

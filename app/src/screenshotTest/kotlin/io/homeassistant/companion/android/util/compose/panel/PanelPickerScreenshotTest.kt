package io.homeassistant.companion.android.util.compose.panel

import android.content.res.Configuration.UI_MODE_NIGHT_YES
import android.content.res.Configuration.UI_MODE_TYPE_NORMAL
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.LightningBolt
import io.github.timoptr.mdiicons.generated.Map
import io.github.timoptr.mdiicons.generated.ViewDashboard
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview

@Preview(name = "phoneLTR", device = "spec:width=411.4dp,height=923.4dp", group = "phone")
@Preview(name = "phoneRTL", device = "spec:width=411.4dp,height=923.4dp", group = "phone", locale = "ar")
@Preview(
    name = "tablet",
    device = "spec:width=1280dp,height=800dp,dpi=320,orientation=portrait",
    group = "tablet",
    uiMode = UI_MODE_NIGHT_YES or UI_MODE_TYPE_NORMAL,
)
private annotation class PanelPickerPreviews

class PanelPickerScreenshotTest {

    private val loaded = PanelDisplayState.Loaded(
        listOf(
            PanelDisplay(urlPath = "home", title = "Overview", icon = Mdi.ViewDashboard),
            PanelDisplay(urlPath = "energy", title = "Energy", icon = Mdi.LightningBolt),
            PanelDisplay(
                urlPath = "map",
                title = "A dashboard with a title that is too long to fit on a single line of the picker",
                icon = Mdi.Map,
            ),
        ),
    )

    @PreviewTest
    @PanelPickerPreviews
    @Composable
    fun `PanelPicker collapsed`() {
        HAThemeForPreview {
            Column(verticalArrangement = Arrangement.spacedBy(HADimens.SPACE4)) {
                CollapsedPicker(displayState = loaded, selectedUrlPath = null)
                CollapsedPicker(displayState = loaded, selectedUrlPath = "energy")
                CollapsedPicker(displayState = loaded, selectedUrlPath = "map")
                CollapsedPicker(displayState = PanelDisplayState.Loading, selectedUrlPath = "energy")
                CollapsedPicker(displayState = PanelDisplayState.Error, selectedUrlPath = "energy")
            }
        }
    }

    @PreviewTest
    @PanelPickerPreviews
    @Composable
    fun `PanelPicker expanded`() {
        ExpandedPicker(displayState = loaded, selectedUrlPath = "energy")
    }

    @PreviewTest
    @PanelPickerPreviews
    @Composable
    fun `PanelPicker expanded without panels`() {
        ExpandedPicker(displayState = PanelDisplayState.Loaded(emptyList()))
    }

    @PreviewTest
    @PanelPickerPreviews
    @Composable
    fun `PanelPicker expanded loading`() {
        ExpandedPicker(displayState = PanelDisplayState.Loading)
    }

    @PreviewTest
    @PanelPickerPreviews
    @Composable
    fun `PanelPicker expanded error`() {
        ExpandedPicker(displayState = PanelDisplayState.Error)
    }

    @Composable
    private fun CollapsedPicker(displayState: PanelDisplayState, selectedUrlPath: String?) {
        PanelPicker(displayState = displayState, selectedUrlPath = selectedUrlPath, onSelectionChanged = {})
    }

    @Composable
    private fun ExpandedPicker(displayState: PanelDisplayState, selectedUrlPath: String? = null) {
        HAThemeForPreview {
            PanelPicker(
                displayState = displayState,
                selectedUrlPath = selectedUrlPath,
                onSelectionChanged = {},
                onRetry = {},
                state = rememberPanelPickerState(isExpanded = true),
                modifier = Modifier.padding(HADimens.SPACE4),
            )
        }
    }
}

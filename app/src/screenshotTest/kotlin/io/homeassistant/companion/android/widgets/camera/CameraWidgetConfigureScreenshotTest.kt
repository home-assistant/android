package io.homeassistant.companion.android.widgets.camera

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.android.tools.screenshot.PreviewTest
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Video
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import io.homeassistant.companion.android.util.compose.HAPreviews
import io.homeassistant.companion.android.util.previewServer1
import io.homeassistant.companion.android.util.previewServer2

class CameraWidgetConfigureScreenshotTest {

    @PreviewTest
    @HAPreviews
    @Composable
    fun `CameraWidgetConfigureContent selected entity`() {
        HAThemeForPreview {
            CameraWidgetConfigureContent(
                state = previewConfigureState,
                snackbarHostState = remember { SnackbarHostState() },
                canNavigateBack = false,
                onNavigate = {},
                onServerSelected = {},
                onEntitySelected = {},
                onTapActionSelected = {},
                onActionClick = {},
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `CameraWidgetConfigureContent no selected entity`() {
        HAThemeForPreview {
            CameraWidgetConfigureContent(
                state = previewConfigureState.copy(
                    serversDropdownItems = previewConfigureState.serversDropdownItems.take(1),
                    selectedEntityId = null,
                    isUpdateWidget = false,
                ),
                snackbarHostState = remember { SnackbarHostState() },
                canNavigateBack = false,
                onNavigate = {},
                onServerSelected = {},
                onEntitySelected = {},
                onTapActionSelected = {},
                onActionClick = {},
            )
        }
    }
}

private val previewConfigureState = CameraWidgetConfigureState(
    selectedServerId = previewServer1.id,
    serversDropdownItems = listOf(previewServer1, previewServer2).map {
        HADropdownItem(key = it.id, label = it.friendlyName)
    },
    entityDisplayState = EntityDisplayState.Loaded(
        listOf(
            EntityDisplayWithContext(
                item = EntityDisplayWithoutContext(
                    entityId = "camera.front_door",
                    name = "Front Door",
                    icon = Mdi.Video,
                ),
                areaName = "Entrance",
            ),
        ),
    ),
    selectedEntityId = "camera.front_door",
    selectedTapAction = WidgetTapAction.REFRESH,
    isUpdateWidget = true,
)

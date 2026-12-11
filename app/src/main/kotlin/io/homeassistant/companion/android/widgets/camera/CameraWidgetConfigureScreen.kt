package io.homeassistant.companion.android.widgets.camera

import android.annotation.SuppressLint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.composable.HADropdownMenu
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState.Loaded
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import io.homeassistant.companion.android.util.compose.entity.EntityPicker
import io.homeassistant.companion.android.util.previewEntity1
import io.homeassistant.companion.android.util.previewServer1
import io.homeassistant.companion.android.util.previewServer2
import io.homeassistant.companion.android.widgets.configure.WidgetConfigureScaffold
import io.homeassistant.companion.android.widgets.configure.WidgetConfigureScreen
import io.homeassistant.companion.android.widgets.configure.formControlWidth

/**
 * Configuration screen of the camera widget, bound to its [CameraWidgetConfigureViewModel].
 *
 * @param canNavigateBack Whether leaving goes back to a previous screen, offering a back arrow
 * instead of a close button.
 */
@SuppressLint("ComposeViewModelForwarding")
@Composable
internal fun CameraWidgetConfigureScreen(
    viewModel: CameraWidgetConfigureViewModel,
    canNavigateBack: Boolean,
    onNavigate: () -> Unit,
    onActionClick: () -> Unit,
) {
    WidgetConfigureScreen(viewModel) { state, snackbarHostState ->
        CameraWidgetConfigureContent(
            state = state,
            snackbarHostState = snackbarHostState,
            canNavigateBack = canNavigateBack,
            onNavigate = onNavigate,
            onServerSelected = viewModel::onServerSelected,
            onEntitySelected = viewModel::onEntitySelected,
            onTapActionSelected = viewModel::onTapActionSelected,
            onActionClick = onActionClick,
        )
    }
}

/** Stateless configuration screen for the camera widget. */
@Composable
internal fun CameraWidgetConfigureContent(
    state: CameraWidgetConfigureState,
    snackbarHostState: SnackbarHostState,
    canNavigateBack: Boolean,
    onNavigate: () -> Unit,
    onServerSelected: (Int) -> Unit,
    onEntitySelected: (String?) -> Unit,
    onTapActionSelected: (WidgetTapAction) -> Unit,
    onActionClick: () -> Unit,
) {
    WidgetConfigureScaffold(
        title = commonR.string.select_entity_to_display,
        state = state,
        snackbarHostState = snackbarHostState,
        canNavigateBack = canNavigateBack,
        onNavigate = onNavigate,
        onServerSelected = onServerSelected,
        onActionClick = onActionClick,
    ) {
        EntityPicker(
            displayState = state.entityDisplayState,
            selectedEntityId = state.selectedEntityId,
            onSelectionChanged = onEntitySelected,
            modifier = Modifier.formControlWidth(),
        )
        AnimatedVisibility(visible = state.showConfiguration) {
            TapActionSection(
                selectedTapAction = state.selectedTapAction,
                onTapActionSelected = onTapActionSelected,
            )
        }
    }
}

@Composable
private fun TapActionSection(selectedTapAction: WidgetTapAction, onTapActionSelected: (WidgetTapAction) -> Unit) {
    val refreshLabel = stringResource(commonR.string.refresh)
    val openLabel = stringResource(commonR.string.widget_tap_action_open)
    val items = remember(refreshLabel, openLabel) {
        listOf(
            HADropdownItem(key = WidgetTapAction.REFRESH, label = refreshLabel),
            HADropdownItem(key = WidgetTapAction.OPEN, label = openLabel),
        )
    }

    HADropdownMenu(
        items = items,
        selectedKey = selectedTapAction,
        onItemSelected = onTapActionSelected,
        label = stringResource(commonR.string.widget_tap_action_label),
        modifier = Modifier.formControlWidth(),
    )
}

@Preview
@Composable
private fun CameraWidgetConfigureContentPreview() {
    HAThemeForPreview {
        CameraWidgetConfigureContent(
            state = CameraWidgetConfigureState(
                selectedServerId = previewServer1.id,
                serversDropdownItems = listOf(previewServer1, previewServer2).map {
                    HADropdownItem(key = it.id, label = it.friendlyName)
                },
                entityDisplayState = Loaded(
                    listOf(EntityDisplayWithContext(EntityDisplayWithoutContext(previewEntity1))),
                ),
                selectedEntityId = previewEntity1.entityId,
                selectedTapAction = WidgetTapAction.REFRESH,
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

package io.homeassistant.companion.android.widgets.grid.config

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.CeilingFan
import io.github.timoptr.mdiicons.generated.CeilingLight
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.composable.HAHorizontalDivider
import io.homeassistant.companion.android.common.compose.composable.HATextField
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.util.compose.entity.EntityPicker
import io.homeassistant.companion.android.util.previewServer1
import io.homeassistant.companion.android.util.previewServer2
import io.homeassistant.companion.android.widgets.configure.WidgetAppearanceSection
import io.homeassistant.companion.android.widgets.configure.WidgetConfigureScaffold
import io.homeassistant.companion.android.widgets.configure.WidgetConfigureScreen
import io.homeassistant.companion.android.widgets.configure.formControlWidth
import sh.calvin.reorderable.ReorderableColumn

/**
 * Configuration screen of the grid widget, bound to its [GridConfigurationViewModel].
 *
 * @param canNavigateBack Whether leaving goes back to a previous screen, offering a back arrow
 * instead of a close button.
 */
@SuppressLint("ComposeViewModelForwarding")
@Composable
internal fun GridWidgetConfigurationScreen(
    viewModel: GridConfigurationViewModel,
    canNavigateBack: Boolean,
    onNavigate: () -> Unit,
    onActionClick: () -> Unit,
) {
    WidgetConfigureScreen(viewModel) { state, snackbarHostState ->
        GridWidgetConfigurationContent(
            state = state,
            snackbarHostState = snackbarHostState,
            canNavigateBack = canNavigateBack,
            onNavigate = onNavigate,
            onServerSelected = viewModel::onServerSelected,
            onLabelChanged = viewModel::onLabelChanged,
            onItemAdded = viewModel::onItemAdded,
            onItemEdited = viewModel::onItemEdited,
            onItemMoved = viewModel::onItemMoved,
            onItemDeleted = viewModel::onItemDeleted,
            onBackgroundTypeSelected = viewModel::onBackgroundTypeSelected,
            onTextColorSelected = viewModel::onTextColorSelected,
            onActionClick = onActionClick,
        )
    }
}

/** Stateless configuration screen for the grid widget. */
@Composable
internal fun GridWidgetConfigurationContent(
    state: GridWidgetConfigureState,
    snackbarHostState: SnackbarHostState,
    canNavigateBack: Boolean,
    onNavigate: () -> Unit,
    onServerSelected: (Int) -> Unit,
    onLabelChanged: (String) -> Unit,
    onItemAdded: (String) -> Unit,
    onItemEdited: (Int, String) -> Unit,
    onItemMoved: (Int, Int) -> Unit,
    onItemDeleted: (Int) -> Unit,
    onBackgroundTypeSelected: (WidgetBackgroundType) -> Unit,
    onTextColorSelected: (String) -> Unit,
    onActionClick: () -> Unit,
) {
    WidgetConfigureScaffold(
        title = commonR.string.widget_grid_title,
        state = state,
        snackbarHostState = snackbarHostState,
        canNavigateBack = canNavigateBack,
        onNavigate = onNavigate,
        onServerSelected = onServerSelected,
        onActionClick = onActionClick,
    ) {
        HATextField(
            value = state.label,
            onValueChange = onLabelChanged,
            label = { Text(stringResource(commonR.string.widget_grid_name)) },
            maxLines = 1,
        )

        HAHorizontalDivider(modifier = Modifier.formControlWidth())

        WidgetAppearanceSection(
            selectedBackgroundType = state.selectedBackgroundType,
            dynamicColorAvailable = state.dynamicColorAvailable,
            textColorHex = state.textColorHex,
            onBackgroundTypeSelected = onBackgroundTypeSelected,
            onTextColorSelected = onTextColorSelected,
        )
        GridEntitiesSection(
            items = state.items,
            entityDisplayState = state.entityDisplayState,
            onItemAdded = onItemAdded,
            onItemEdited = onItemEdited,
            onItemMoved = onItemMoved,
            onItemDeleted = onItemDeleted,
        )
    }
}

@Composable
private fun GridEntitiesSection(
    items: List<GridItem>,
    entityDisplayState: EntityDisplayState<EntityDisplayWithContext>,
    onItemAdded: (String) -> Unit,
    onItemEdited: (Int, String) -> Unit,
    onItemMoved: (Int, Int) -> Unit,
    onItemDeleted: (Int) -> Unit,
) {
    val selectedEntityIds = remember(items) { items.mapTo(mutableSetOf()) { it.entityId } }

    Column(
        modifier = Modifier.formControlWidth(),
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE2),
    ) {
        Text(
            text = stringResource(commonR.string.widget_grid_entities),
            style = HATextStyle.BodyMedium,
            color = LocalHAColorScheme.current.colorTextPrimary,
            textAlign = TextAlign.Start,
        )

        ReorderableColumn(
            list = items,
            onSettle = onItemMoved,
            verticalArrangement = Arrangement.spacedBy(HADimens.SPACE2),
        ) { index, item, _ ->
            key(item.id) {
                val itemDisplayState = remember(entityDisplayState, selectedEntityIds, item.entityId) {
                    entityDisplayState.excludingEntityIds(selectedEntityIds - item.entityId)
                }
                ReorderableItem {
                    EntityPicker(
                        modifier = Modifier
                            .fillMaxWidth()
                            .longPressDraggableHandle(),
                        displayState = itemDisplayState,
                        selectedEntityId = item.entityId,
                        onSelectionChanged = { entityId ->
                            if (entityId != null) {
                                onItemEdited(index, entityId)
                            } else {
                                onItemDeleted(index)
                            }
                        },
                    )
                }
            }
        }

        val addDisplayState = remember(entityDisplayState, selectedEntityIds) {
            entityDisplayState.excludingEntityIds(selectedEntityIds)
        }
        EntityPicker(
            modifier = Modifier.fillMaxWidth(),
            displayState = addDisplayState,
            selectedEntityId = null,
            onSelectionChanged = { entityId ->
                entityId?.let(onItemAdded)
            },
        )
    }
}

private fun EntityDisplayState<EntityDisplayWithContext>.excludingEntityIds(
    excludedIds: Set<String>,
): EntityDisplayState<EntityDisplayWithContext> = when (this) {
    is EntityDisplayState.Loaded -> EntityDisplayState.Loaded(entities.filterNot { it.entityId in excludedIds })
    else -> this
}

@Preview
@Composable
private fun GridConfigurationPreview() {
    HAThemeForPreview {
        GridWidgetConfigurationContent(
            state = previewGridWidgetConfigureState,
            snackbarHostState = remember { SnackbarHostState() },
            canNavigateBack = false,
            onNavigate = {},
            onServerSelected = {},
            onLabelChanged = {},
            onItemAdded = {},
            onItemEdited = { _, _ -> },
            onItemMoved = { _, _ -> },
            onItemDeleted = {},
            onBackgroundTypeSelected = {},
            onTextColorSelected = {},
            onActionClick = {},
        )
    }
}

private val previewGridWidgetConfigureState = GridWidgetConfigureState(
    selectedServerId = previewServer1.id,
    serversDropdownItems = listOf(previewServer1, previewServer2).map {
        HADropdownItem(key = it.id, label = it.friendlyName)
    },
    entityDisplayState = EntityDisplayState.Loaded(
        listOf(
            EntityDisplayWithContext(
                item = EntityDisplayWithoutContext(
                    entityId = "light.test",
                    name = "Living room light",
                    icon = Mdi.CeilingLight,
                ),
                areaName = "Living room",
            ),
            EntityDisplayWithContext(
                item = EntityDisplayWithoutContext(
                    entityId = "fan.test",
                    name = "Bedroom fan",
                    icon = Mdi.CeilingFan,
                ),
            ),
        ),
    ),
    label = "Home lights",
    items = listOf(
        GridItem(label = "Living room light", icon = "mdi:ceiling-light", entityId = "light.test", id = 0),
        GridItem(label = "Bedroom fan", icon = "mdi:ceiling-fan", entityId = "fan.test", id = 1),
    ),
)

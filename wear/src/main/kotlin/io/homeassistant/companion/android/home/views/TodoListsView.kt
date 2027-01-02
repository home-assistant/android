package io.homeassistant.companion.android.home.views

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.tooling.preview.devices.WearDevices
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Cog
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.theme.WearAppTheme
import io.homeassistant.companion.android.theme.getFilledTonalButtonColors
import io.homeassistant.companion.android.theme.getSwitchButtonColors
import io.homeassistant.companion.android.todo.TodoListsUiState
import io.homeassistant.companion.android.todo.TodoLoadStatus
import io.homeassistant.companion.android.views.ThemeLazyColumn

/** The to-do lists (entities of the `todo` domain) of the server, to pick one to open, with the settings after them. */
@Composable
internal fun TodoListsView(
    state: TodoListsUiState,
    onSelectList: (entityId: String) -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    listState: ScalingLazyListState = rememberScalingLazyListState(),
) {
    WearAppTheme {
        ThemeLazyColumn(state = listState, verticalPadding = TODO_LIST_VERTICAL_PADDING) {
            item { TodoTitle(stringResource(commonR.string.todo_lists)) }
            when (state.status) {
                TodoLoadStatus.Loading -> item { TodoMessage(commonR.string.loading) }
                TodoLoadStatus.Error -> item { TodoLoadError(commonR.string.todo_lists_load_failed, onRetry) }
                TodoLoadStatus.Loaded -> {
                    if (state.lists.isEmpty()) item { TodoMessage(commonR.string.todo_lists_empty) }
                    items(state.lists, key = { it.entityId }) { list ->
                        Button(
                            modifier = todoRowModifier,
                            label = { Text(list.name) },
                            onClick = { onSelectList(list.entityId) },
                            colors = getFilledTonalButtonColors(),
                        )
                    }
                    item { SettingsButton(onOpenSettings) }
                }
            }
        }
    }
}

/** The settings of the to-do lists. */
@Composable
internal fun TodoListSettingsView(isKeepScreenOnEnabled: Boolean, onKeepScreenOnChange: (Boolean) -> Unit) {
    WearAppTheme {
        ThemeLazyColumn(verticalPadding = TODO_LIST_VERTICAL_PADDING) {
            item { TodoTitle(stringResource(commonR.string.settings)) }
            item {
                SwitchButton(
                    modifier = todoRowModifier,
                    checked = isKeepScreenOnEnabled,
                    onCheckedChange = onKeepScreenOnChange,
                    label = { Text(stringResource(commonR.string.keep_screen_on)) },
                    secondaryLabel = { Text(stringResource(commonR.string.todo_list_keep_screen_on_description)) },
                    colors = getSwitchButtonColors(),
                )
            }
        }
    }
}

/** The button to the settings, outlined to stand apart from the lists. */
@Composable
private fun SettingsButton(onClick: () -> Unit) {
    OutlinedButton(
        modifier = todoRowModifier,
        icon = { Icon(imageVector = Mdi.Cog.rememberImageVector(), contentDescription = null) },
        label = { Text(stringResource(commonR.string.settings)) },
        onClick = onClick,
    )
}

@Preview(device = WearDevices.LARGE_ROUND)
@Composable
private fun PreviewTodoListsViewEmpty() {
    TodoListsView(
        state = TodoListsUiState(status = TodoLoadStatus.Loaded),
        onSelectList = {},
        onRetry = {},
        onOpenSettings = {},
    )
}

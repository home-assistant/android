package io.homeassistant.companion.android.home.views

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Alphabetical
import io.github.timoptr.mdiicons.generated.AlphabeticalOff
import io.github.timoptr.mdiicons.generated.Clock
import io.github.timoptr.mdiicons.generated.ClockRemove
import io.github.timoptr.mdiicons.generated.FormatListChecks
import io.github.timoptr.mdiicons.generated.TimerCog
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay
import io.homeassistant.companion.android.database.wear.TodoListTile
import io.homeassistant.companion.android.theme.WearAppTheme
import io.homeassistant.companion.android.theme.getFilledTonalButtonColors
import io.homeassistant.companion.android.theme.getSwitchButtonColors
import io.homeassistant.companion.android.theme.wearColorScheme
import io.homeassistant.companion.android.tiles.TodoListTile.Companion.DEFAULT_REFRESH_INTERVAL
import io.homeassistant.companion.android.util.intervalToString
import io.homeassistant.companion.android.views.ListHeader
import io.homeassistant.companion.android.views.ThemeLazyColumn

@Composable
fun SetTodoListTileView(
    tile: TodoListTile?,
    entityItem: EntityDisplay?,
    onSelectEntity: () -> Unit,
    onSelectRefreshInterval: () -> Unit,
    onNameEnabled: (Boolean) -> Unit,
    onDueDateEnabled: (Boolean) -> Unit,
) {
    WearAppTheme {
        ThemeLazyColumn {
            item { ListHeader(commonR.string.todo_list_tile) }
            item {
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        Image(
                            imageVector = (entityItem?.icon ?: Mdi.FormatListChecks).rememberImageVector(),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(wearColorScheme.onSurface),
                        )
                    },
                    colors = getFilledTonalButtonColors(),
                    label = { Text(stringResource(id = commonR.string.choose_entity)) },
                    secondaryLabel = { Text((entityItem?.name ?: tile?.entityId).orEmpty()) },
                    onClick = onSelectEntity,
                )
            }
            item {
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        Image(
                            imageVector = Mdi.TimerCog.rememberImageVector(),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(wearColorScheme.onSurface),
                        )
                    },
                    colors = getFilledTonalButtonColors(),
                    label = { Text(stringResource(id = commonR.string.refresh_interval)) },
                    secondaryLabel = {
                        Text(
                            intervalToString(
                                LocalContext.current,
                                (tile?.refreshInterval ?: DEFAULT_REFRESH_INTERVAL.inWholeSeconds).toInt(),
                            ),
                        )
                    },
                    onClick = onSelectRefreshInterval,
                )
            }
            item { ShowNameSwitch(tile = tile, onNameEnabled = onNameEnabled) }
            item { ShowDueDateSwitch(tile = tile, onDueDateEnabled = onDueDateEnabled) }
        }
    }
}

@Composable
private fun ShowNameSwitch(tile: TodoListTile?, onNameEnabled: (Boolean) -> Unit) {
    val showName = tile?.showListName != false
    SwitchButton(
        modifier = Modifier.fillMaxWidth(),
        checked = showName,
        enabled = tile != null,
        onCheckedChange = onNameEnabled,
        label = { Text(stringResource(commonR.string.setting_entity_name_on_tile)) },
        icon = {
            Image(
                imageVector = (if (showName) Mdi.Alphabetical else Mdi.AlphabeticalOff).rememberImageVector(),
                contentDescription = null,
                colorFilter = ColorFilter.tint(wearColorScheme.onSurface),
            )
        },
        colors = getSwitchButtonColors(),
    )
}

@Composable
private fun ShowDueDateSwitch(tile: TodoListTile?, onDueDateEnabled: (Boolean) -> Unit) {
    val showDueDate = tile?.showDueDate != false
    SwitchButton(
        modifier = Modifier.fillMaxWidth(),
        checked = showDueDate,
        enabled = tile != null,
        onCheckedChange = onDueDateEnabled,
        label = { Text(stringResource(commonR.string.widget_todo_show_due_date)) },
        icon = {
            Image(
                imageVector = (if (showDueDate) Mdi.Clock else Mdi.ClockRemove).rememberImageVector(),
                contentDescription = null,
                colorFilter = ColorFilter.tint(wearColorScheme.onSurface),
            )
        },
        colors = getSwitchButtonColors(),
    )
}

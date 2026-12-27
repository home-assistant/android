package io.homeassistant.companion.android.settings.widgets.views

import android.appwidget.AppWidgetManager
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.Button
import androidx.compose.material.ExtendedFloatingActionButton
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Scaffold
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.MdiIcon
import io.github.timoptr.mdiicons.generated.CameraImage
import io.github.timoptr.mdiicons.generated.ClipboardList
import io.github.timoptr.mdiicons.generated.CodeBraces
import io.github.timoptr.mdiicons.generated.DotsGrid
import io.github.timoptr.mdiicons.generated.GestureTap
import io.github.timoptr.mdiicons.generated.PlayBoxMultiple
import io.github.timoptr.mdiicons.generated.Plus
import io.github.timoptr.mdiicons.generated.Shape
import io.github.timoptr.mdiicons.generated.Widgets
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.database.widget.WidgetEntity
import io.homeassistant.companion.android.settings.views.EmptyState
import io.homeassistant.companion.android.settings.widgets.ManageWidgetsViewModel
import io.homeassistant.companion.android.util.compose.MdcAlertDialog
import io.homeassistant.companion.android.util.plus
import io.homeassistant.companion.android.util.safeBottomPaddingValues
import io.homeassistant.companion.android.widgets.button.ButtonWidgetConfigureActivity
import io.homeassistant.companion.android.widgets.camera.CameraWidgetConfigureActivity
import io.homeassistant.companion.android.widgets.entity.EntityWidgetConfigureActivity
import io.homeassistant.companion.android.widgets.grid.config.GridWidgetConfigureActivity
import io.homeassistant.companion.android.widgets.mediaplayer.MediaPlayerControlsWidgetConfigureActivity
import io.homeassistant.companion.android.widgets.template.TemplateWidgetConfigureActivity
import io.homeassistant.companion.android.widgets.todo.TodoWidgetConfigureActivity

enum class WidgetType(val widgetIcon: MdiIcon) {
    BUTTON(Mdi.GestureTap),
    CAMERA(Mdi.CameraImage),
    STATE(Mdi.Shape),
    MEDIA(Mdi.PlayBoxMultiple),
    TEMPLATE(Mdi.CodeBraces),
    TODO(Mdi.ClipboardList),
    GRID(Mdi.DotsGrid),
    ;

    fun configureActivity() = when (this) {
        BUTTON -> ButtonWidgetConfigureActivity::class.java
        CAMERA -> CameraWidgetConfigureActivity::class.java
        MEDIA -> MediaPlayerControlsWidgetConfigureActivity::class.java
        STATE -> EntityWidgetConfigureActivity::class.java
        TEMPLATE -> TemplateWidgetConfigureActivity::class.java
        TODO -> TodoWidgetConfigureActivity::class.java
        GRID -> GridWidgetConfigureActivity::class.java
    }
}

@Composable
fun ManageWidgetsView(viewModel: ManageWidgetsViewModel, modifier: Modifier = Modifier) {
    var expandedAddWidget by remember { mutableStateOf(false) }
    Scaffold(
        modifier = modifier,
        floatingActionButton = {
            if (viewModel.supportsAddingWidgets) {
                ExtendedFloatingActionButton(
                    modifier = Modifier.padding(safeBottomPaddingValues(applyHorizontal = false)),
                    backgroundColor = MaterialTheme.colors.primary,
                    contentColor = MaterialTheme.colors.onPrimary,
                    icon = { Icon(Mdi.Plus.rememberImageVector(), contentDescription = null) },
                    text = { Text(stringResource(R.string.add_widget)) },
                    onClick = { expandedAddWidget = true },
                )
            }
        },
    ) { contentPadding ->
        if (expandedAddWidget) {
            val availableWidgets = listOf(
                stringResource(R.string.widget_button_image_description) to WidgetType.BUTTON,
                stringResource(R.string.widget_camera_description) to WidgetType.CAMERA,
                stringResource(R.string.widget_static_image_description) to WidgetType.STATE,
                stringResource(R.string.widget_media_player_description) to WidgetType.MEDIA,
                stringResource(R.string.template_widget) to WidgetType.TEMPLATE,
                stringResource(R.string.todo_widget) to WidgetType.TODO,
                stringResource(R.string.widget_grid_title) to WidgetType.GRID,
            ).sortedBy { it.first }

            MdcAlertDialog(
                onDismissRequest = { expandedAddWidget = false },
                title = { Text(stringResource(R.string.add_widget)) },
                content = {
                    LazyColumn {
                        items(availableWidgets, key = { (key) -> key }) { (key, widgetType) ->
                            PopupWidgetRow(widgetLabel = key, widgetType = widgetType) {
                                expandedAddWidget = false
                            }
                        }
                    }
                },
                onCancel = { expandedAddWidget = false },
                contentPadding = PaddingValues(all = 0.dp),
            )
        }
        LazyColumn(
            contentPadding = PaddingValues(all = 16.dp) + safeBottomPaddingValues(applyHorizontal = false),
            modifier = Modifier
                .padding(contentPadding)
                .fillMaxWidth(),
        ) {
            val hasNoWidgets = listOf(
                viewModel.buttonWidgetList.value,
                viewModel.staticWidgetList.value,
                viewModel.mediaWidgetList.value,
                viewModel.templateWidgetList.value,
                viewModel.cameraWidgetList.value,
                viewModel.todoWidgetList.value,
                viewModel.gridWidgetList.value,
            ).all { it.isEmpty() }
            if (hasNoWidgets) {
                item {
                    EmptyState(
                        icon = Mdi.Widgets,
                        title = stringResource(R.string.no_widgets),
                        subtitle = stringResource(R.string.no_widgets_summary),
                    )
                }
            }
            widgetItems(
                viewModel.buttonWidgetList.value,
                widgetType = WidgetType.BUTTON,
                title = R.string.button_widgets,
                widgetLabel = { item ->
                    val label = item.label
                    if (!label.isNullOrEmpty()) label else "${item.domain}.${item.service}"
                },
            )
            widgetItems(
                viewModel.cameraWidgetList.value,
                widgetType = WidgetType.CAMERA,
                title = R.string.camera_widgets,
                widgetLabel = { item -> item.entityId },
            )
            widgetItems(
                viewModel.staticWidgetList.value,
                widgetType = WidgetType.STATE,
                title = R.string.entity_state_widgets,
                widgetLabel = { item ->
                    val label = item.label
                    if (!label.isNullOrEmpty()) {
                        label
                    } else {
                        "${item.entityId} ${item.stateSeparator} ${item.attributeIds.orEmpty()}"
                    }
                },
            )
            widgetItems(
                viewModel.mediaWidgetList.value,
                widgetType = WidgetType.MEDIA,
                title = R.string.media_player_widgets,
                widgetLabel = { item ->
                    val label = item.label
                    if (!label.isNullOrEmpty()) label else item.entityId
                },
            )
            widgetItems(
                viewModel.templateWidgetList.value,
                widgetType = WidgetType.TEMPLATE,
                title = R.string.template_widgets,
                widgetLabel = { item -> item.template },
            )
            widgetItems(
                viewModel.todoWidgetList.value,
                widgetType = WidgetType.TODO,
                title = R.string.todo_widgets,
                widgetLabel = { item -> item.entityId },
            )
            widgetItems(
                viewModel.gridWidgetList.value,
                widgetType = WidgetType.GRID,
                title = R.string.grid_widgets,
                widgetLabel = { item -> item.label ?: stringResource(R.string.widget_grid_untitled) },
            )
        }
    }
}

private fun <T : WidgetEntity<T>> LazyListScope.widgetItems(
    widgetList: List<T>,
    @StringRes title: Int,
    widgetLabel: @Composable (T) -> String,
    widgetType: WidgetType,
) {
    if (widgetList.isNotEmpty()) {
        item {
            Text(stringResource(id = title))
        }
        items(widgetList, key = { "$widgetType-${it.id}" }) { item ->
            WidgetRow(widgetLabel = widgetLabel(item), widgetId = item.id, widgetType = widgetType)
        }
    }
}

@Composable
private fun PopupWidgetRow(
    widgetLabel: String,
    widgetType: WidgetType,
    modifier: Modifier = Modifier,
    onClickCallback: () -> Unit,
) {
    val context = LocalContext.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clickable {
                val intent = Intent(context, widgetType.configureActivity()).apply {
                    putExtra(ManageWidgetsViewModel.CONFIGURE_REQUEST_LAUNCHER, true)
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                context.startActivity(intent)
                onClickCallback()
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                imageVector = widgetType.widgetIcon.rememberImageVector(),
                colorFilter = ColorFilter.tint(MaterialTheme.colors.onSurface),
                contentDescription = widgetLabel,
            )
            Text(text = widgetLabel, modifier = Modifier.padding(start = 16.dp))
        }
    }
}

@Composable
private fun WidgetRow(widgetLabel: String, widgetId: Int, widgetType: WidgetType, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(modifier = modifier) {
        Button(onClick = {
            val intent = Intent(context, widgetType.configureActivity()).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            }
            context.startActivity(intent)
        }) {
            Text(widgetLabel)
        }
    }
}

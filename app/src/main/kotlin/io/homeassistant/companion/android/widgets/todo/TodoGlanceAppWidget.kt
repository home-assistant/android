package io.homeassistant.companion.android.widgets.todo

import android.content.Context
import android.graphics.Color
import android.text.format.DateFormat
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.CheckBox
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.components.Scaffold
import androidx.glance.appwidget.components.SquareIconButton
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.preview.ExperimentalGlancePreviewApi
import androidx.glance.preview.Preview
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextDecoration
import androidx.glance.unit.ColorProvider
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Clock as MdiClock
import io.github.timoptr.mdiicons.toBitmap
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HASize
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.util.compose.HomeAssistantGlanceTheme
import io.homeassistant.companion.android.util.compose.HomeAssistantGlanceTypography
import io.homeassistant.companion.android.util.compose.glanceStringResource
import io.homeassistant.companion.android.widgets.todo.TodoState.Companion.getColors
import io.homeassistant.companion.android.widgets.todo.TodoState.Companion.getSecondaryTextColor
import io.homeassistant.companion.android.widgets.todo.TodoState.Companion.getWarningColor
import java.time.Instant as JavaInstant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * Glance widget for managing and displaying a Todo List.
 *
 * This widget tries to follow guidelines from https://developer.android.com/design/ui/mobile/guides/widgets/widget_quality_guide
 *
 * This widget display a list from a specified `entity_id` of `todo` domain.
 * It provides functionality to add new items, refresh the list, and toggle the completion status of tasks.
 * The widget's `todo` entity and theme can be set via the [TodoWidgetConfigureActivity].
 *
 * ### Limitations:
 * - No error messages are displayed except for the out-of-sync indicator.
 * - No loading information is shown for toggle actions.
 * - No information when the widget is not up to date because out of composition.
 *
 */
class TodoGlanceAppWidget : GlanceAppWidget() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface TodoGlanceWidgetEntryPoint {
        fun stateUpdater(): TodoWidgetStateUpdater
        fun clock(): Clock
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val manager = GlanceAppWidgetManager(context)
        val widgetId = manager.getAppWidgetId(id)

        provideContent {
            val entryPoints = remember { EntryPoints.get(context, TodoGlanceWidgetEntryPoint::class.java) }
            val flow = remember { entryPoints.stateUpdater().stateFlow(widgetId) }
            val clock = remember { entryPoints.clock() }

            val state by flow.collectAsState(LoadingTodoState)

            HomeAssistantGlanceTheme(
                colors = state.getColors(),
            ) {
                ScreenForState(state = state, clock = clock)
            }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val state = previewTodoState(context)
        provideContent {
            HomeAssistantGlanceTheme(
                colors = state.getColors(),
            ) {
                ScreenForState(state)
            }
        }
    }
}

/**
 * Sample state shown in the widget picker preview and in IDE previews.
 */
@VisibleForTesting
internal fun previewTodoState(context: Context): TodoStateWithData = TodoStateWithData(
    backgroundType = WidgetBackgroundType.DYNAMICCOLOR,
    textColor = null,
    serverId = 1,
    listEntityId = "",
    listName = context.getString(commonR.string.widget_todo_preview_list_name),
    todoItems = listOf(
        TodoItemState(null, context.getString(commonR.string.widget_todo_preview_item_first), true),
        TodoItemState(null, context.getString(commonR.string.widget_todo_preview_item_second), false),
        TodoItemState(null, context.getString(commonR.string.widget_todo_preview_item_third), false),
    ),
    outOfSync = false,
    showComplete = true,
    showDueDate = true,
)

@Composable
private fun GlanceModifier.todoWidgetBackground(): GlanceModifier {
    return this.appWidgetBackground().fillMaxSize().background(
        GlanceTheme
            .colors.widgetBackground,
    )
}

@Composable
@VisibleForTesting
internal fun ScreenForState(state: TodoState, clock: Clock = Clock.System) {
    when (state) {
        LoadingTodoState -> LoadingScreen()
        EmptyTodoState -> EmptyScreen()
        is TodoStateWithData -> Screen(state = state, clock = clock)
    }
}

@Composable
private fun LoadingScreen() {
    Column(
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = GlanceModifier.todoWidgetBackground().semantics { testTag = "LoadingScreen" },
    ) {
        CircularProgressIndicator(
            color = GlanceTheme.colors.primary,
            modifier = GlanceModifier.size(HomeAssistantGlanceTheme.dimensions.iconSize),
        )
    }
}

@Composable
private fun EmptyScreen() {
    Column(
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = GlanceModifier.todoWidgetBackground().semantics { testTag = "EmptyScreen" },
    ) {
        Image(
            provider = ImageProvider(R.drawable.app_icon_launch),
            contentDescription = null,
            modifier = GlanceModifier.padding(bottom = 8.dp).size(HomeAssistantGlanceTheme.dimensions.iconSize),
        )
        Text(
            text = glanceStringResource(commonR.string.widget_no_configuration),
            style = HomeAssistantGlanceTypography.titleSmall.copy(textAlign = TextAlign.Center),
            modifier = GlanceModifier.padding(horizontal = 8.dp),
        )
    }
}

@Composable
private fun Screen(state: TodoStateWithData, clock: Clock) {
    Scaffold(
        titleBar = {
            TitleBar(
                listName = state.listName,
                serverId = state.serverId,
                listEntityId = state.listEntityId,
                outOfSync = state.outOfSync,
            )
        },
        // We manually set the padding on each item since the checkbox comes with an embedded padding that
        // we cannot modify.
        horizontalPadding = 0.dp,
        modifier = GlanceModifier.todoWidgetBackground().semantics { testTag = "Screen" },
    ) {
        if (state.hasDisplayableItems()) {
            ListContent(
                todoItems = state.todoItems,
                displayComplete = state.showComplete,
                showDueDate = state.showDueDate,
                now = clock.now(),
                dueDateColors = DueDateColors(
                    secondary = state.getSecondaryTextColor(),
                    warning = state.getWarningColor(LocalContext.current),
                ),
            )
        } else {
            EmptyContent()
        }
    }
}

private data class DueDateColors(val secondary: ColorProvider, val warning: ColorProvider)

@Composable
private fun EmptyContent() {
    Text(
        text = glanceStringResource(commonR.string.widget_todo_empty),
        style = HomeAssistantGlanceTypography.bodyMedium,
        modifier = GlanceModifier.padding(all = 16.dp),
    )
}

@Composable
private fun ListContent(
    todoItems: List<TodoItemState>,
    displayComplete: Boolean,
    showDueDate: Boolean,
    now: Instant,
    dueDateColors: DueDateColors,
) {
    val context = LocalContext.current
    val locale = context.resources.configuration.locales[0]
    val is24Hour = DateFormat.is24HourFormat(context)
    val nowZoned = JavaInstant.ofEpochSecond(now.epochSeconds, now.nanosecondsOfSecond.toLong())
        .atZone(ZoneId.systemDefault())
    val clockIconProvider = remember(context) {
        lazy(LazyThreadSafetyMode.NONE) {
            ImageProvider(Mdi.MdiClock.toBitmap(context, HASize.M.value.toInt(), Color.WHITE))
        }
    }

    LazyColumn {
        if (todoItems.any { !it.done }) {
            todoItems.filter { !it.done }.forEach { todoItem ->
                val dueDate = if (showDueDate) {
                    TodoDueDateFormatter.format(
                        due = todoItem.due,
                        isCompleted = false,
                        now = nowZoned,
                        locale = locale,
                        is24Hour = is24Hour,
                    )
                } else {
                    null
                }
                item {
                    TodoItem(
                        todoItem = todoItem,
                        dueDate = dueDate,
                        clockIconProvider = dueDate?.let { clockIconProvider.value },
                        dueDateColors = dueDateColors,
                    )
                }
            }
        }
        if (displayComplete && todoItems.any { it.done }) {
            todoItems.filter { it.done }.forEach { todoItem ->
                val dueDate = if (showDueDate) {
                    TodoDueDateFormatter.format(
                        due = todoItem.due,
                        isCompleted = true,
                        now = nowZoned,
                        locale = locale,
                        is24Hour = is24Hour,
                    )
                } else {
                    null
                }
                item {
                    TodoItem(
                        todoItem = todoItem,
                        dueDate = dueDate,
                        clockIconProvider = dueDate?.let { clockIconProvider.value },
                        dueDateColors = dueDateColors,
                    )
                }
            }
        }
    }
}

@Composable
private fun TitleBar(listName: String?, serverId: Int, listEntityId: String, outOfSync: Boolean) {
    Row(
        // Try to align the paddings with Google Calendar widget
        modifier = GlanceModifier.padding(top = 12.dp, end = 12.dp, start = 16.dp).fillMaxWidth(),
        verticalAlignment = Alignment.Vertical.CenterVertically,
    ) {
        Text(
            text = listName ?: glanceStringResource(commonR.string.widget_todo_label),
            style = HomeAssistantGlanceTypography.titleLarge,
            maxLines = 1,
            modifier = GlanceModifier.padding(end = 4.dp).defaultWeight(),
        )
        CircleIconButton(
            modifier = GlanceModifier.size(HomeAssistantGlanceTheme.dimensions.iconSize).semantics {
                testTag = "Refresh"
            },
            contentColor = GlanceTheme.colors.primary,
            imageProvider = if (outOfSync) {
                ImageProvider(
                    R.drawable.ic_sync_problem,
                )
            } else {
                ImageProvider(R.drawable.ic_refresh)
            },
            contentDescription = LocalContext.current.getString(commonR.string.widget_todo_refresh),
            backgroundColor = GlanceTheme.colors.widgetBackground,
            onClick = actionRefreshTodo(),
        )
        SquareIconButton(
            modifier = GlanceModifier.size(HomeAssistantGlanceTheme.dimensions.iconSize).semantics { testTag = "Add" },
            imageProvider = ImageProvider(R.drawable.ic_plus),
            contentDescription = LocalContext.current.getString(commonR.string.widget_todo_add),
            backgroundColor = GlanceTheme.colors.primary,
            onClick = actionOpenTodolist(listEntityId, serverId),
        )
    }
}

@Composable
private fun TodoItem(
    todoItem: TodoItemState,
    dueDate: FormattedDueDate?,
    clockIconProvider: ImageProvider?,
    dueDateColors: DueDateColors,
) {
    var textStyle = HomeAssistantGlanceTypography.bodySmall
    if (todoItem.done) textStyle = textStyle.copy(textDecoration = TextDecoration.LineThrough)
    val toggleAction = actionToggleTodo(todoItem)
    val checkboxDescription = if (dueDate != null) "${todoItem.name}, ${dueDate.text}" else todoItem.name

    Row(
        verticalAlignment = Alignment.Vertical.CenterVertically,
        // The checkbox comes with an embedded padding that we cannot modify of 6.5.dp we add 9.5.dp to align with the rest of the screen at 16dp.
        // 4.dp at the end is to avoid that the scrollbar go over the text
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .padding(start = 9.5.dp, end = 4.dp),
    ) {
        CheckBox(
            checked = todoItem.done,
            onCheckedChange = toggleAction,
            text = "",
            modifier = GlanceModifier.semantics { contentDescription = checkboxDescription },
        )
        Column(
            modifier = GlanceModifier
                .defaultWeight()
                .clickable(toggleAction)
                .padding(start = 4.dp),
        ) {
            Text(
                text = todoItem.name,
                style = textStyle,
            )
            if (dueDate != null && clockIconProvider != null) {
                DueDateRow(
                    dueDate = dueDate,
                    done = todoItem.done,
                    clockIconProvider = clockIconProvider,
                    dueDateColors = dueDateColors,
                )
            }
        }
    }
}

@Composable
private fun DueDateRow(
    dueDate: FormattedDueDate,
    done: Boolean,
    clockIconProvider: ImageProvider,
    dueDateColors: DueDateColors,
) {
    val color = if (dueDate.isOverdue) {
        dueDateColors.warning
    } else {
        dueDateColors.secondary
    }
    var textStyle = HomeAssistantGlanceTypography.labelSmall.copy(color = color)
    if (done) textStyle = textStyle.copy(textDecoration = TextDecoration.LineThrough)

    Row(
        verticalAlignment = Alignment.Vertical.CenterVertically,
        modifier = GlanceModifier.padding(top = 4.dp),
    ) {
        Image(
            provider = clockIconProvider,
            contentDescription = null,
            colorFilter = ColorFilter.tint(color),
            modifier = GlanceModifier.size(HASize.M),
        )
        Text(
            text = dueDate.text,
            style = textStyle,
            maxLines = 1,
            modifier = GlanceModifier.padding(start = 4.dp),
        )
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview(250, 320)
@Composable
private fun ScreenPreview() {
    HomeAssistantGlanceTheme {
        ScreenForState(previewTodoState(LocalContext.current))
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview(250, 420)
@Composable
private fun ScreenPreviewWithDueDates() {
    val now = Clock.System.now()
    val today = LocalDate.now(ZoneId.systemDefault())
    val inTwoHours = JavaInstant.ofEpochMilli((now + 2.hours).toEpochMilliseconds())
        .atZone(ZoneId.systemDefault())
        .toOffsetDateTime()
        .toString()
    val state = TodoStateWithData(
        backgroundType = WidgetBackgroundType.DAYNIGHT,
        textColor = null,
        serverId = 1,
        listEntityId = "",
        listName = "Tasks",
        todoItems = listOf(
            TodoItemState(null, "Task without deadline", false),
            TodoItemState(null, "Task with passed deadline", false, due = today.minusDays(2).toString()),
            TodoItemState(null, "Task with deadline today", false, due = today.toString()),
            TodoItemState(null, "Task with future deadline", false, due = today.plusMonths(1).toString()),
            TodoItemState(null, "Task with time deadline", false, due = inTwoHours),
            TodoItemState(null, "Completed task", true, due = today.minusDays(1).toString()),
        ),
        outOfSync = false,
        showComplete = true,
        showDueDate = true,
    )
    HomeAssistantGlanceTheme(colors = state.getColors()) {
        ScreenForState(state)
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview
@Composable
private fun ScreenPreviewEmptyItems() {
    HomeAssistantGlanceTheme {
        ScreenForState(
            TodoStateWithData(
                backgroundType = WidgetBackgroundType.DYNAMICCOLOR,
                textColor = null,
                serverId = 1,
                listEntityId = "",
                listName = "Test",
                todoItems = emptyList(),
                outOfSync = false,
                showComplete = true,
                showDueDate = true,
            ),
        )
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview
@Composable
private fun ScreenPreviewOutOfSync() {
    HomeAssistantGlanceTheme {
        ScreenForState(
            TodoStateWithData(
                backgroundType = WidgetBackgroundType.DYNAMICCOLOR,
                textColor = null,
                serverId = 1,
                listEntityId = "",
                listName = "Test",
                todoItems = emptyList(),
                outOfSync = true,
                showComplete = true,
                showDueDate = true,
            ),
        )
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview
@Composable
private fun ScreenPreviewEmpty() {
    HomeAssistantGlanceTheme {
        ScreenForState(EmptyTodoState)
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview
@Composable
private fun ScreenPreviewLoading() {
    HomeAssistantGlanceTheme {
        ScreenForState(LoadingTodoState)
    }
}

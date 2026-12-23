package io.homeassistant.companion.android.home.views

import android.app.Activity
import android.app.RemoteInput
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.HorizontalPageIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.input.RemoteInputIntentHelper
import androidx.wear.tooling.preview.devices.WearDevices
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.AlertCircleOutline
import io.github.timoptr.mdiicons.generated.Cog
import io.github.timoptr.mdiicons.generated.DeleteSweep
import io.github.timoptr.mdiicons.generated.Plus
import io.github.timoptr.mdiicons.generated.Refresh
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.common.util.TodoDueDateFormatter
import io.homeassistant.companion.android.theme.WearAppTheme
import io.homeassistant.companion.android.theme.getFilledTonalButtonColors
import io.homeassistant.companion.android.theme.getSwitchButtonColors
import io.homeassistant.companion.android.todo.DisplayedTodoItem
import io.homeassistant.companion.android.todo.TodoListUiState
import io.homeassistant.companion.android.todo.TodoListsUiState
import io.homeassistant.companion.android.todo.TodoLoadStatus
import io.homeassistant.companion.android.todo.withUniqueKeys
import io.homeassistant.companion.android.util.KeepScreenOn
import io.homeassistant.companion.android.views.ThemeLazyColumn
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Instant

private const val REMOTE_INPUT_KEY = "todo_item"

/** The page of a list with its open items, the completed ones are on the page after it. */
const val OPEN_PAGE = 0
const val COMPLETED_PAGE = 1

// Items and actions share one width, a little narrower than the screen so they stay clear of its round edge
private const val ROW_WIDTH_FRACTION = 0.9f
private val rowModifier = Modifier.fillMaxWidth(ROW_WIDTH_FRACTION)

// The lists start right below the time, where the round screen leaves less width for the title
private val LIST_VERTICAL_PADDING = 26.dp
private const val TITLE_WIDTH_FRACTION = 0.6f

private val LOAD_ERROR_SPACING = 4.dp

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
        ThemeLazyColumn(state = listState, verticalPadding = LIST_VERTICAL_PADDING) {
            item { Title(stringResource(commonR.string.todo_lists)) }
            when (state.status) {
                TodoLoadStatus.Loading -> item { Message(commonR.string.loading) }
                TodoLoadStatus.Error -> item { LoadError(commonR.string.todo_lists_load_failed, onRetry) }
                TodoLoadStatus.Loaded -> {
                    if (state.lists.isEmpty()) item { Message(commonR.string.todo_lists_empty) }
                    items(state.lists, key = { it.entityId }) { list ->
                        Button(
                            modifier = rowModifier,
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
        ThemeLazyColumn(verticalPadding = LIST_VERTICAL_PADDING) {
            item { Title(stringResource(commonR.string.settings)) }
            item {
                SwitchButton(
                    modifier = rowModifier,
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

/**
 * The items of one to-do list below its name, on two pages with dots to tell there is a second one. The first page has the open
 * items and a button after them to add an item with the keyboard or voice input of the watch. The second page, shown
 * once an item is completed, has the completed items and a button to clear them. Items with a due date show it below
 * their summary, formatted relative to [now]. A tap completes or reopens an item, a long press asks to remove it, so a
 * slip of the finger does not remove anything. An item that was ticked, here or elsewhere, stays on its page for a moment, ticked, before it
 * slides out to the other page and the dots pulse. The watch ticks on a tap with [hapticFeedback]. The pages start at [initialPage].
 * The screen stays on while the items show with [keepScreenOn].
 */
@Composable
internal fun TodoListView(
    state: TodoListUiState,
    onSetCompleted: (TodoItem, Boolean) -> Unit,
    onAddItem: (String) -> Unit,
    onRemoveItem: (TodoItem) -> Unit,
    onClearCompleted: () -> Unit,
    onRetry: () -> Unit,
    initialPage: Int = OPEN_PAGE,
    now: Instant = Clock.System.now(),
    hapticFeedback: Boolean = false,
    keepScreenOn: Boolean = false,
    listState: ScalingLazyListState = rememberScalingLazyListState(),
) {
    val moves = rememberItemMoves()
    val dotsScale = rememberPulse(moves.moved)
    LaunchedEffect(state.items) { moves.follow(state.items) }
    val (open, completed) = state.items.partition { !moves.isOnCompletedPage(it) }
    var itemToRemove by remember { mutableStateOf<TodoItem?>(null) }
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val is24Hour = DateFormat.is24HourFormat(context)
    val setCompleted: (DisplayedTodoItem, Boolean) -> Unit = { entry, isCompleted ->
        if (hapticFeedback) {
            haptic.performHapticFeedback(
                if (isCompleted) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff,
            )
        }
        onSetCompleted(entry.item, isCompleted)
    }

    // A list that did not load is not worth the battery
    if (keepScreenOn && state.status == TodoLoadStatus.Loaded) KeepScreenOn()

    WearAppTheme {
        TodoListPages(
            state = state,
            open = open,
            completed = completed,
            initialPage = initialPage,
            listState = listState,
            dotsScale = { dotsScale.value },
            row = { entry ->
                TodoListEntryRow(
                    entry = entry,
                    isLeaving = moves.isLeaving(entry),
                    now = now,
                    locale = locale,
                    is24Hour = is24Hour,
                    onSetCompleted = { next -> setCompleted(entry, next) },
                    onLongClick = { itemToRemove = it },
                )
            },
            onAddItem = onAddItem,
            onClearCompleted = onClearCompleted,
            onRetry = onRetry,
        )
        RemoveItemDialog(
            item = itemToRemove,
            onConfirm = {
                itemToRemove?.let(onRemoveItem)
                itemToRemove = null
            },
            onDismiss = { itemToRemove = null },
        )
    }
}

@Composable
private fun TodoListEntryRow(
    entry: DisplayedTodoItem,
    isLeaving: Boolean,
    now: Instant,
    locale: Locale,
    is24Hour: Boolean,
    onSetCompleted: (Boolean) -> Unit,
    onLongClick: (TodoItem) -> Unit,
) {
    val item = entry.item
    val checked = entry.isCompleted
    val dueDate = remember(item.due, checked, now, locale, is24Hour) {
        TodoDueDateFormatter.format(
            due = item.due,
            isCompleted = checked,
            now = now,
            locale = locale,
            is24Hour = is24Hour,
        )
    }
    LeavingItem(leaving = isLeaving) {
        TodoItemRow(
            item = item,
            checked = checked,
            onSetCompleted = { _, next -> onSetCompleted(next) },
            onLongClick = onLongClick,
            modifier = rowModifier,
            dueDate = dueDate,
        )
    }
}

@Composable
private fun TodoListPages(
    state: TodoListUiState,
    open: List<DisplayedTodoItem>,
    completed: List<DisplayedTodoItem>,
    initialPage: Int,
    listState: ScalingLazyListState,
    dotsScale: () -> Float,
    row: @Composable (DisplayedTodoItem) -> Unit,
    onAddItem: (String) -> Unit,
    onClearCompleted: () -> Unit,
    onRetry: () -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = initialPage) { if (completed.isEmpty()) 1 else 2 }
    Box(modifier = Modifier.fillMaxSize()) {
        HorizontalPager(state = pagerState) { page ->
            if (page == OPEN_PAGE) {
                ThemeLazyColumn(state = listState, verticalPadding = LIST_VERTICAL_PADDING) {
                    state.name?.let { name -> item { Title(name) } }
                    when (state.status) {
                        TodoLoadStatus.Loading -> item { Message(commonR.string.loading) }
                        TodoLoadStatus.Error -> item { LoadError(commonR.string.todo_list_items_load_failed, onRetry) }
                        TodoLoadStatus.Loaded -> {
                            if (state.hasActionError) item { ActionError() }
                            items(open, key = { "open.${it.key}" }) { entry -> row(entry) }
                            item { AddItemButton(onAddItem = onAddItem) }
                        }
                    }
                }
            } else {
                ThemeLazyColumn(verticalPadding = LIST_VERTICAL_PADDING) {
                    state.name?.let { name -> item { Title(name) } }
                    if (state.hasActionError) item { ActionError() }
                    items(completed, key = { "done.${it.key}" }) { entry -> row(entry) }
                    item { ClearCompletedButton(onClearCompleted) }
                }
            }
        }
        if (pagerState.pageCount > 1) {
            HorizontalPageIndicator(
                pagerState = pagerState,
                modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer {
                    val scale = dotsScale()
                    scaleX = scale
                    scaleY = scale
                },
            )
        }
    }
}

/** Asks whether to remove [item], it shows while there is one. */
@Composable
private fun RemoveItemDialog(item: TodoItem?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    // The dialog keeps its text while it fades out after the item was cleared
    var shownItem by remember { mutableStateOf(item) }
    if (item != null) shownItem = item
    AlertDialog(
        visible = item != null,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(commonR.string.todo_list_remove_item_confirm, shownItem?.summary.orEmpty())) },
        confirmButton = { AlertDialogDefaults.ConfirmButton(onClick = onConfirm) },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = onDismiss) },
    )
}

/** A text in place of the lists or the items while there are none to show. */
@Composable
private fun Message(@StringRes text: Int) {
    Text(text = stringResource(text), textAlign = TextAlign.Center)
}

/** Tells that the server did not accept the last change. */
@Composable
private fun ActionError() {
    Text(
        text = stringResource(commonR.string.todo_list_action_failed),
        color = MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Center,
    )
}

/** A title on a single line, more compact than a list header to leave the room to the items. */
@Composable
private fun Title(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth(TITLE_WIDTH_FRACTION).semantics { heading() },
        color = MaterialTheme.colorScheme.onBackground,
        style = MaterialTheme.typography.titleSmall,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Tells with [message] what could not be loaded, with a button to try again. */
@Composable
private fun LoadError(@StringRes message: Int, onRetry: () -> Unit) {
    Column(
        modifier = rowModifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LOAD_ERROR_SPACING),
    ) {
        Icon(
            imageVector = Mdi.AlertCircleOutline.rememberImageVector(),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
        )
        Text(
            text = stringResource(message),
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        FilledIconButton(onClick = onRetry) {
            Icon(
                imageVector = Mdi.Refresh.rememberImageVector(),
                contentDescription = stringResource(commonR.string.refresh),
            )
        }
    }
}

/** The button to the settings, outlined to stand apart from the lists. */
@Composable
private fun SettingsButton(onClick: () -> Unit) {
    OutlinedButton(
        modifier = rowModifier,
        icon = { Icon(imageVector = Mdi.Cog.rememberImageVector(), contentDescription = null) },
        label = { Text(stringResource(commonR.string.settings)) },
        onClick = onClick,
    )
}

/** The button asking for the text of a new item with the keyboard or the voice input. */
@Composable
private fun AddItemButton(onAddItem: (String) -> Unit) {
    val addLabel = stringResource(commonR.string.todo_list_new_item_hint)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            RemoteInput.getResultsFromIntent(result.data)?.getCharSequence(REMOTE_INPUT_KEY)?.let {
                onAddItem(it.toString())
            }
        }
    }
    // Filled in the primary color, the main action of the list stands apart from the items
    Button(
        modifier = rowModifier,
        icon = { Icon(imageVector = Mdi.Plus.rememberImageVector(), contentDescription = null) },
        label = { Text(stringResource(commonR.string.todo_list_add_item)) },
        onClick = {
            val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
            RemoteInputIntentHelper.putRemoteInputsExtra(
                intent,
                listOf(RemoteInput.Builder(REMOTE_INPUT_KEY).setLabel(addLabel).build()),
            )
            launcher.launch(intent)
        },
    )
}

/** Filled in the primary color like the add button, the action of the completed page stands apart from the items. */
@Composable
private fun ClearCompletedButton(onClearCompleted: () -> Unit) {
    Button(
        modifier = rowModifier,
        icon = { Icon(imageVector = Mdi.DeleteSweep.rememberImageVector(), contentDescription = null) },
        label = { Text(stringResource(commonR.string.todo_list_clear_completed)) },
        onClick = onClearCompleted,
    )
}

@Preview(device = WearDevices.LARGE_ROUND)
@Composable
private fun PreviewTodoListView() {
    val previewNow = LocalDateTime.of(2026, 9, 17, 12, 0)
        .atZone(ZoneId.systemDefault())
        .toInstant()
        .let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }
    TodoListView(
        state = TodoListUiState(
            entityId = "todo.groceries",
            name = "Groceries",
            items = listOf(
                TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS, due = "2026-09-16"),
                TodoItem("2", "Bread", TodoItem.NEEDS_ACTION_STATUS, due = "2026-09-17T14:00:00"),
                TodoItem("3", "Eggs", TodoItem.COMPLETED_STATUS),
            ).withUniqueKeys(),
            status = TodoLoadStatus.Loaded,
        ),
        onSetCompleted = { _, _ -> },
        onAddItem = {},
        onRemoveItem = {},
        onClearCompleted = {},
        onRetry = {},
        now = previewNow,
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

package io.homeassistant.companion.android.home.views

import android.app.Activity
import android.app.RemoteInput
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.tooling.preview.Preview
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.HorizontalPageIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.input.RemoteInputIntentHelper
import androidx.wear.tooling.preview.devices.WearDevices
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.CheckboxBlankCircleOutline
import io.github.timoptr.mdiicons.generated.CheckboxMarkedCircle
import io.github.timoptr.mdiicons.generated.DeleteSweep
import io.github.timoptr.mdiicons.generated.Plus
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.home.TodoListViewModel
import io.homeassistant.companion.android.theme.WearAppTheme
import io.homeassistant.companion.android.theme.getFilledTonalButtonColors
import io.homeassistant.companion.android.views.ThemeLazyColumn

private const val REMOTE_INPUT_KEY = "todo_item"

/** The page of a list with its open items, the completed ones are on the page after it. */
const val OPEN_PAGE = 0
const val COMPLETED_PAGE = 1

// Items and actions share one width, a little narrower than the screen so they stay clear of its round edge
private const val ROW_WIDTH_FRACTION = 0.9f
private val rowModifier = Modifier.fillMaxWidth(ROW_WIDTH_FRACTION)

/** The to-do lists (entities of the `todo` domain) of the server, to pick one to open. */
@Composable
fun TodoListsView(
    lists: List<TodoListViewModel.TodoList>,
    status: TodoListViewModel.ListsStatus,
    onSelectList: (entityId: String) -> Unit,
    onRetry: () -> Unit,
    listState: ScalingLazyListState = rememberScalingLazyListState(),
) {
    WearAppTheme {
        ThemeLazyColumn(state = listState, curvedTitle = stringResource(commonR.string.todo_lists)) {
            if (lists.isEmpty()) {
                item {
                    when (status) {
                        TodoListViewModel.ListsStatus.Loading -> Text(
                            text = stringResource(commonR.string.loading),
                            textAlign = TextAlign.Center,
                        )
                        TodoListViewModel.ListsStatus.Error -> Button(
                            modifier = rowModifier,
                            label = { Text(stringResource(commonR.string.todo_lists_load_failed)) },
                            secondaryLabel = { Text(stringResource(commonR.string.refresh)) },
                            onClick = onRetry,
                            colors = getFilledTonalButtonColors(),
                        )
                        TodoListViewModel.ListsStatus.Loaded -> Text(
                            text = stringResource(commonR.string.todo_lists_empty),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                items(lists, key = { it.entityId }) { list ->
                    Button(
                        modifier = rowModifier,
                        label = { Text(list.name) },
                        onClick = { onSelectList(list.entityId) },
                        colors = getFilledTonalButtonColors(),
                    )
                }
            }
        }
    }
}

/**
 * The items of one to-do list on two pages, with dots to tell there is a second one. The first page has the open
 * items and a button after them to add an item with the keyboard or voice input of the watch. The second page, shown
 * once an item is completed, has the completed items and a button to clear them. A tap completes or reopens an item,
 * a long press asks to remove it, so a slip of the finger does not remove anything. The pages start at
 * [initialPage].
 */
@Composable
fun TodoListView(
    state: TodoListViewModel.UiState,
    onSetCompleted: (TodoItem, Boolean) -> Unit,
    onAddItem: (String) -> Unit,
    onRemoveItem: (TodoItem) -> Unit,
    onClearCompleted: () -> Unit,
    onRetry: () -> Unit,
    initialPage: Int = OPEN_PAGE,
    listState: ScalingLazyListState = rememberScalingLazyListState(),
) {
    val (open, completed) = state.items.partition { it.status != TodoItem.COMPLETED_STATUS }
    val pagerState = rememberPagerState(initialPage = initialPage) { if (completed.isEmpty()) 1 else 2 }
    var itemToRemove by remember { mutableStateOf<TodoItem?>(null) }
    val askToRemove: (TodoItem) -> Unit = { itemToRemove = it }

    WearAppTheme {
        Box(modifier = Modifier.fillMaxSize()) {
            HorizontalPager(state = pagerState) { page ->
                if (page == OPEN_PAGE) {
                    ThemeLazyColumn(state = listState) {
                        statusItems(state, onRetry)
                        items(open, key = { "open.${it.uid ?: it.summary}" }) { item ->
                            TodoItemRow(item, checked = false, onSetCompleted, onLongClick = askToRemove)
                        }
                        item { AddItemButton(onAddItem = onAddItem) }
                    }
                } else {
                    CompletedPage(completed, onSetCompleted, onClearCompleted, onLongClick = askToRemove)
                }
            }
            if (pagerState.pageCount > 1) {
                HorizontalPageIndicator(pagerState = pagerState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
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

/** The completed items, with a button after them to clear them. */
@Composable
private fun CompletedPage(
    completed: List<TodoItem>,
    onSetCompleted: (TodoItem, Boolean) -> Unit,
    onClearCompleted: () -> Unit,
    onLongClick: (TodoItem) -> Unit,
) {
    ThemeLazyColumn {
        items(completed, key = { "done.${it.uid ?: it.summary}" }) { item ->
            TodoItemRow(item, checked = true, onSetCompleted, onLongClick)
        }
        item { ClearCompletedButton(onClearCompleted) }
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

/** What the user should know about the list: a change the server refused, or a list that did not load. */
private fun ScalingLazyListScope.statusItems(state: TodoListViewModel.UiState, onRetry: () -> Unit) {
    if (state.hasActionError) {
        item {
            Text(text = stringResource(commonR.string.todo_list_action_failed), textAlign = TextAlign.Center)
        }
    }
    if (state.hasLoadError) {
        refreshStatusItems(commonR.string.todo_lists_load_failed, onRetry)
    }
}

/** A status of the list with a way to try again. */
private fun ScalingLazyListScope.refreshStatusItems(@StringRes status: Int, onRetry: () -> Unit) {
    item { Text(text = stringResource(status), textAlign = TextAlign.Center) }
    item {
        Button(
            modifier = rowModifier,
            label = { Text(stringResource(commonR.string.refresh)) },
            onClick = onRetry,
            colors = getFilledTonalButtonColors(),
        )
    }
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

/**
 * An item as a chip with a round checkbox in front of it, as on the to-do list tile: empty while it is open, ticked
 * and struck through once it is completed. A tap completes or reopens it, a long press calls [onLongClick].
 */
@Composable
private fun TodoItemRow(
    item: TodoItem,
    checked: Boolean,
    onSetCompleted: (TodoItem, Boolean) -> Unit,
    onLongClick: (TodoItem) -> Unit,
) {
    Button(
        modifier = rowModifier,
        onClick = { onSetCompleted(item, !checked) },
        onLongClick = { onLongClick(item) },
        onLongClickLabel = stringResource(commonR.string.todo_list_remove_item),
        colors = getFilledTonalButtonColors(),
        icon = {
            Icon(
                imageVector = (if (checked) Mdi.CheckboxMarkedCircle else Mdi.CheckboxBlankCircleOutline)
                    .rememberImageVector(),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        label = {
            Text(
                text = item.summary.orEmpty(),
                maxLines = 3,
                textDecoration = if (checked) TextDecoration.LineThrough else null,
            )
        },
    )
}

@Preview(device = WearDevices.LARGE_ROUND)
@Composable
private fun PreviewTodoListView() {
    TodoListView(
        state = TodoListViewModel.UiState(
            entityId = "todo.groceries",
            items = listOf(
                TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS),
                TodoItem("2", "Bread", TodoItem.NEEDS_ACTION_STATUS),
                TodoItem("3", "Eggs", TodoItem.COMPLETED_STATUS),
            ),
        ),
        onSetCompleted = { _, _ -> },
        onAddItem = {},
        onRemoveItem = {},
        onClearCompleted = {},
        onRetry = {},
    )
}

@Preview(device = WearDevices.LARGE_ROUND)
@Composable
private fun PreviewTodoListsViewEmpty() {
    TodoListsView(
        lists = emptyList(),
        status = TodoListViewModel.ListsStatus.Loaded,
        onSelectList = {},
        onRetry = {},
    )
}

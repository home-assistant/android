package io.homeassistant.companion.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.wear.CachedTodoList
import io.homeassistant.companion.android.home.TodoListViewModel
import io.homeassistant.companion.android.home.views.TodoListView
import io.homeassistant.companion.android.home.views.TodoListsView

// A round screen larger than a watch, so the whole scrolling list is rendered,
// a real watch face only shows its first rows
private const val ROUND_DEVICE = "spec:width=460dp,height=460dp,isRound=true,dpi=320"

// The list starts at its title, near the top of the screen, instead of with its second row in the middle
private const val TITLE_SCROLL_OFFSET_PX = 330

@Composable
private fun titleAtTop() = rememberScalingLazyListState(
    initialCenterItemIndex = 0,
    initialCenterItemScrollOffset = TITLE_SCROLL_OFFSET_PX,
)

class TodoListViewPreviewsTest {

    private val groceries = CachedTodoList(serverId = 1, entityId = "todo.groceries", name = "Groceries")
    private val chores = CachedTodoList(serverId = 1, entityId = "todo.chores", name = "Chores")

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListsView() {
        TodoListsView(
            lists = listOf(groceries, chores),
            status = TodoListViewModel.ListsStatus.Loaded,
            onSelectList = {},
            onRetry = {},
            listState = titleAtTop(),
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListsViewError() {
        TodoListsView(
            lists = emptyList(),
            status = TodoListViewModel.ListsStatus.Error,
            onSelectList = {},
            onRetry = {},
            listState = titleAtTop(),
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListWithCompletedItems() {
        TodoListView(
            listName = "Groceries",
            state = TodoListViewModel.UiState(
                entityId = groceries.entityId,
                items = listOf(
                    TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
                    TodoItem(uid = "2", summary = "Bread", status = TodoItem.NEEDS_ACTION_STATUS),
                    TodoItem(uid = "3", summary = "Eggs", status = TodoItem.COMPLETED_STATUS),
                ),
            ),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            listState = titleAtTop(),
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListCompletedExpanded() {
        TodoListView(
            listName = "Groceries",
            state = TodoListViewModel.UiState(
                entityId = groceries.entityId,
                items = listOf(
                    TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
                    TodoItem(uid = "3", summary = "Eggs", status = TodoItem.COMPLETED_STATUS),
                ),
            ),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            initiallyShowCompleted = true,
            listState = titleAtTop(),
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListOffline() {
        TodoListView(
            listName = "Groceries",
            state = TodoListViewModel.UiState(
                entityId = groceries.entityId,
                items = listOf(TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)),
                isOffline = true,
            ),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            listState = titleAtTop(),
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListPendingChanges() {
        TodoListView(
            listName = "Groceries",
            state = TodoListViewModel.UiState(
                entityId = groceries.entityId,
                items = listOf(
                    TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
                    TodoItem(uid = null, summary = "Butter", status = TodoItem.NEEDS_ACTION_STATUS),
                ),
                isOffline = true,
                pendingChanges = 2,
            ),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            listState = titleAtTop(),
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListEmpty() {
        TodoListView(
            listName = "Groceries",
            state = TodoListViewModel.UiState(entityId = groceries.entityId),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            listState = titleAtTop(),
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListLoadError() {
        TodoListView(
            listName = "Groceries",
            state = TodoListViewModel.UiState(entityId = groceries.entityId, hasLoadError = true),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            listState = titleAtTop(),
        )
    }
}

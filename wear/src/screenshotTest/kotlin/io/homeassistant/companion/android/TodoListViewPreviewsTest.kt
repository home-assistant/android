package io.homeassistant.companion.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.home.TodoListViewModel
import io.homeassistant.companion.android.home.views.COMPLETED_PAGE
import io.homeassistant.companion.android.home.views.TodoListView
import io.homeassistant.companion.android.home.views.TodoListsView

// A large round watch of 466 by 466 pixels at 320 dpi, so the screenshots show what such a watch shows
private const val ROUND_DEVICE = "spec:width=233dp,height=233dp,isRound=true,dpi=320"

class TodoListViewPreviewsTest {

    private val groceries = TodoListViewModel.TodoList(entityId = "todo.groceries", name = "Groceries")
    private val chores = TodoListViewModel.TodoList(entityId = "todo.chores", name = "Chores")

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListsView() {
        TodoListsView(
            lists = listOf(groceries, chores),
            status = TodoListViewModel.ListsStatus.Loaded,
            onSelectList = {},
            onRetry = {},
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
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListWithCompletedItems() {
        TodoListView(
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
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListCompletedPage() {
        TodoListView(
            state = TodoListViewModel.UiState(
                entityId = groceries.entityId,
                items = listOf(
                    TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
                    TodoItem(uid = "3", summary = "Eggs", status = TodoItem.COMPLETED_STATUS),
                    TodoItem(uid = "4", summary = "Butter", status = TodoItem.COMPLETED_STATUS),
                ),
            ),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            initialPage = COMPLETED_PAGE,
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListEmpty() {
        TodoListView(
            state = TodoListViewModel.UiState(entityId = groceries.entityId),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListLoadError() {
        TodoListView(
            state = TodoListViewModel.UiState(entityId = groceries.entityId, hasLoadError = true),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
        )
    }
}

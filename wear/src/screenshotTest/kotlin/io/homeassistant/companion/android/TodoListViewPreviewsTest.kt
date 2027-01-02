package io.homeassistant.companion.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.common.data.todo.TodoList
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.home.views.COMPLETED_PAGE
import io.homeassistant.companion.android.home.views.TodoListSettingsView
import io.homeassistant.companion.android.home.views.TodoListView
import io.homeassistant.companion.android.home.views.TodoListsView
import io.homeassistant.companion.android.todo.TodoListUiState
import io.homeassistant.companion.android.todo.TodoListsUiState
import io.homeassistant.companion.android.todo.TodoLoadStatus
import io.homeassistant.companion.android.todo.withUniqueKeys
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Instant

// A large round watch of 466 by 466 pixels at 320 dpi, so the screenshots show what such a watch shows
private const val ROUND_DEVICE = "spec:width=233dp,height=233dp,isRound=true,dpi=320"

private val previewNow: Instant = LocalDateTime.of(2026, 9, 17, 12, 0)
    .atZone(ZoneId.systemDefault())
    .toInstant()
    .let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }

class TodoListViewPreviewsTest {

    private val groceries = TodoList(entityId = "todo.groceries", name = "Groceries")
    private val chores = TodoList(entityId = "todo.chores", name = "Chores")

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListsView() {
        TodoListsView(
            state = TodoListsUiState(lists = listOf(groceries, chores), status = TodoLoadStatus.Loaded),
            onSelectList = {},
            onRetry = {},
            onOpenSettings = {},
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListsViewError() {
        TodoListsView(
            state = TodoListsUiState(status = TodoLoadStatus.Error),
            onSelectList = {},
            onRetry = {},
            onOpenSettings = {},
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListSettings() {
        TodoListSettingsView(isKeepScreenOnEnabled = true, onKeepScreenOnChange = {})
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListWithCompletedItems() {
        TodoListView(
            state = TodoListUiState(
                entityId = groceries.entityId,
                name = groceries.name,
                items = listOf(
                    TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS, due = "2026-09-16"),
                    TodoItem(
                        uid = "2",
                        summary = "Bread",
                        status = TodoItem.NEEDS_ACTION_STATUS,
                        due = "2026-09-17T14:00:00",
                    ),
                    TodoItem(uid = "3", summary = "Eggs", status = TodoItem.COMPLETED_STATUS, due = "2026-09-16"),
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

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListCompletedPage() {
        TodoListView(
            state = TodoListUiState(
                entityId = groceries.entityId,
                name = groceries.name,
                items = listOf(
                    TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
                    TodoItem(uid = "3", summary = "Eggs", status = TodoItem.COMPLETED_STATUS, due = "2026-09-16"),
                    TodoItem(uid = "4", summary = "Butter", status = TodoItem.COMPLETED_STATUS),
                ).withUniqueKeys(),
                status = TodoLoadStatus.Loaded,
            ),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            initialPage = COMPLETED_PAGE,
            now = previewNow,
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListEmpty() {
        TodoListView(
            state = TodoListUiState(entityId = groceries.entityId, name = groceries.name, status = TodoLoadStatus.Loaded),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            now = previewNow,
        )
    }

    @PreviewTest
    @Preview(device = ROUND_DEVICE, showBackground = true, backgroundColor = 0xFF000000)
    @Composable
    private fun PreviewTodoListLoadError() {
        TodoListView(
            state = TodoListUiState(entityId = groceries.entityId, name = groceries.name, status = TodoLoadStatus.Error),
            onSetCompleted = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onClearCompleted = {},
            onRetry = {},
            now = previewNow,
        )
    }
}

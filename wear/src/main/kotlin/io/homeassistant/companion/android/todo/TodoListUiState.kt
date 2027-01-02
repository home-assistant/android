package io.homeassistant.companion.android.todo

import androidx.compose.runtime.Immutable
import io.homeassistant.companion.android.common.data.todo.TodoList
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem

/** Where the loading of what a screen shows stands. */
internal sealed interface TodoLoadStatus {
    data object Loading : TodoLoadStatus

    data object Loaded : TodoLoadStatus

    /** Loading failed or the updates stopped. What was loaded before is dropped, it may be out of date. */
    data object Error : TodoLoadStatus
}

/** The to-do lists of the server. */
@Immutable
internal data class TodoListsUiState(
    val lists: List<TodoList> = emptyList(),
    val status: TodoLoadStatus = TodoLoadStatus.Loading,
)

/**
 * The list [entityId] that is open, null when none is, and its [name] once known. [hasActionError] when the last change
 * was not accepted.
 */
@Immutable
internal data class TodoListUiState(
    val entityId: String? = null,
    val name: String? = null,
    val items: List<DisplayedTodoItem> = emptyList(),
    val status: TodoLoadStatus = TodoLoadStatus.Loading,
    val hasActionError: Boolean = false,
)

/** A [TodoItem] paired with a display [key] that is unique within its list. */
@Immutable
internal data class DisplayedTodoItem(val key: String, val item: TodoItem) {
    val isCompleted: Boolean = item.status == TodoItem.COMPLETED_STATUS
}

/**
 * Pairs each item with a display key that is unique within the list, even when UID-less items share a summary. Every
 * key ends with its occurrence, so a summary that itself ends like one, `Milk#1`, cannot match the key of another.
 */
internal fun List<TodoItem>.withUniqueKeys(): List<DisplayedTodoItem> {
    val seen = mutableMapOf<String, Int>()
    return map { item ->
        val base = item.uid?.let { "uid:$it" } ?: "summary:${item.summary.orEmpty()}"
        val occurrence = seen.getOrDefault(base, 0)
        seen[base] = occurrence + 1
        DisplayedTodoItem(key = "$base#$occurrence", item = item)
    }
}

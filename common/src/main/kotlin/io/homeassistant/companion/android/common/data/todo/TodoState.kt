package io.homeassistant.companion.android.common.data.todo

import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem

/** A to-do list of a server. */
data class TodoList(val entityId: String, val name: String)

/** Where the observation of the to-do lists of a server stands, see [TodoManager.observeLists]. */
sealed interface TodoListsState {
    /** The lists are being retrieved. */
    data object Loading : TodoListsState

    /** The lists of the server at this moment. */
    data class Loaded(val lists: List<TodoList>) : TodoListsState

    /** The lists could not be retrieved. */
    data object Error : TodoListsState
}

/** Where the observation of the items of a to-do list stands, see [TodoManager.observeItems]. */
sealed interface TodoItemsState {
    /** The items are being retrieved. */
    data object Loading : TodoItemsState

    /** The items of the list at this moment, as the server has them. */
    data class Loaded(val items: List<TodoItem>) : TodoItemsState

    /** The items could not be retrieved, or the list does not exist (anymore). */
    data object Error : TodoItemsState
}

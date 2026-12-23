package io.homeassistant.companion.android.common.data.todo

import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.TODO_DOMAIN
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.webSocketRepositoryOrNull
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

private const val ADD_ITEM_ACTION = "add_item"
private const val REMOVE_ITEM_ACTION = "remove_item"
private const val REMOVE_COMPLETED_ACTION = "remove_completed_items"
private const val KEY_ENTITY_ID = "entity_id"
private const val KEY_ITEM = "item"

/** What Home Assistant identifies an item by: its uid, or its summary when it has none. */
private fun TodoItem.key(): String? = uid ?: summary

/**
 * Reads the to-do lists of a server and changes them, for every screen that shows them (the Wear OS to-do lists app,
 * and later the widget and the tile).
 *
 * The server holds the state of a list, and a list can be used by several people at once, so this manager keeps no
 * copy of it: [observeItems] shows what the server has, and the changes ([setCompleted], [addItem], [removeItem] and
 * [clearCompleted]) only send the action to the server. Whoever observes the list sees the result of a change when
 * the server reports it, the same way it sees a change made by someone else.
 */
class TodoManager @Inject constructor(
    private val serverManager: ServerManager,
    private val entitiesForDisplayManager: EntitiesForDisplayManager,
) {

    // Changes reach the server one at a time, in the order they were called, so a quick tick and untick of the same
    // item cannot end up swapped.
    private val changeMutex = Mutex()

    /**
     * Observes the to-do lists of the server, with the name Home Assistant displays for each of them.
     *
     * Emits [TodoListsState.Loading] first, then a [TodoListsState.Loaded] each time the lists or their names change.
     * The flow completes when the updates can no longer be followed (for instance when the connection to the server
     * is unavailable), so the last emission may be out of date; observe again to retry.
     */
    fun observeLists(serverId: Int): Flow<TodoListsState> {
        return entitiesForDisplayManager
            .observeInContext(serverId, EntityFilter(domains = setOf(TODO_DOMAIN)))
            .map { state ->
                when (state) {
                    EntityDisplayState.Loading -> TodoListsState.Loading
                    EntityDisplayState.Error -> TodoListsState.Error
                    is EntityDisplayState.Loaded -> TodoListsState.Loaded(
                        state.entities.map { TodoList(entityId = it.entityId, name = it.name) },
                    )
                }
            }
            .distinctUntilChanged()
    }

    /**
     * Observes the items of the to-do list [entityId], emitted again each time one of them changes, whoever changed it.
     *
     * Emits [TodoItemsState.Loading] first. [TodoItemsState.Error] means the items could not be read, or that the list
     * is gone. The flow completes when the updates can not be followed, so the last emission may be out of date;
     * observe again to retry.
     */
    fun observeItems(serverId: Int, entityId: String): Flow<TodoItemsState> = flow {
        emit(TodoItemsState.Loading)

        val webSocketRepository = serverManager.webSocketRepositoryOrNull(serverId)
        if (webSocketRepository == null) {
            emit(TodoItemsState.Error)
            return@flow
        }

        // The subscription can be shared with another collector, in which case it does not send the current items
        emit(webSocketRepository.fetchItems(entityId))
        emitAll(webSocketRepository.getTodoUpdates(entityId).map { TodoItemsState.Loaded(it.items) })
    }.distinctUntilChanged()

    /**
     * Ticks ([completed] true) or unticks the [item] of the list on the server.
     *
     * @return true if the server accepted the change, false if it refused it, could not be reached, or the item has
     * neither uid nor summary to identify it by
     */
    suspend fun setCompleted(serverId: Int, entityId: String, item: TodoItem, completed: Boolean): Boolean {
        val key = item.key() ?: return false
        val status = if (completed) TodoItem.COMPLETED_STATUS else TodoItem.NEEDS_ACTION_STATUS
        return change(entityId) {
            serverManager.webSocketRepository(serverId).updateTodo(
                entityId = entityId,
                todoItem = key,
                newName = null,
                status = status,
            )
        }
    }

    /**
     * Adds an item with the given [summary] to the list on the server.
     *
     * @return true if the server accepted the change, false if it refused it, could not be reached, or the summary is
     * blank
     */
    suspend fun addItem(serverId: Int, entityId: String, summary: String): Boolean {
        if (summary.isBlank()) return false
        return callTodoAction(
            serverId = serverId,
            action = ADD_ITEM_ACTION,
            data = mapOf(KEY_ENTITY_ID to entityId, KEY_ITEM to summary.trim()),
        )
    }

    /**
     * Removes the [item] from the list on the server.
     *
     * @return true if the server accepted the change, false if it refused it, could not be reached, or the item has
     * neither uid nor summary to identify it by
     */
    suspend fun removeItem(serverId: Int, entityId: String, item: TodoItem): Boolean {
        val key = item.key() ?: return false
        return callTodoAction(
            serverId = serverId,
            action = REMOVE_ITEM_ACTION,
            data = mapOf(KEY_ENTITY_ID to entityId, KEY_ITEM to key),
        )
    }

    /**
     * Removes the ticked items from the list on the server.
     *
     * @return true if the server accepted the change, false if it refused it or could not be reached
     */
    suspend fun clearCompleted(serverId: Int, entityId: String): Boolean {
        return callTodoAction(
            serverId = serverId,
            action = REMOVE_COMPLETED_ACTION,
            data = mapOf(KEY_ENTITY_ID to entityId),
        )
    }

    private suspend fun callTodoAction(serverId: Int, action: String, data: Map<String, Any>): Boolean {
        return change(data[KEY_ENTITY_ID].toString()) {
            serverManager.integrationRepository(serverId).callAction(TODO_DOMAIN, action, data)
            true
        }
    }

    /** Sends the change once the changes before it are done. A failure is reported as false, not thrown. */
    private suspend fun change(entityId: String, send: suspend () -> Boolean): Boolean = changeMutex.withLock {
        try {
            send()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Unable to change to-do list $entityId")
            false
        }
    }

    private suspend fun WebSocketRepository.fetchItems(entityId: String): TodoItemsState = try {
        val items = getTodos(entityId)?.response?.get(entityId)?.items
        if (items == null) TodoItemsState.Error else TodoItemsState.Loaded(items)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "Unable to load to-do list $entityId")
        TodoItemsState.Error
    }
}

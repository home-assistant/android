@file:OptIn(ExperimentalCoroutinesApi::class)

package io.homeassistant.companion.android.common.data.todo

import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.wear.CachedTodoItem
import io.homeassistant.companion.android.database.wear.CachedTodoList
import io.homeassistant.companion.android.database.wear.TodoCacheDao
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import timber.log.Timber

/** The id of the active server, null when there is none. */
internal suspend fun ServerManager.activeServerId(): Int? = getServer()?.id

// Follows the servers, so what is observed switches when the active server changes or goes away
private fun ServerManager.observeActiveServerId(): Flow<Int?> =
    serversFlow.map { activeServerId() }.distinctUntilChanged()

private fun CachedTodoItem.toTodoItem() = TodoItem(uid = uid, summary = summary, status = status)

/**
 * The to-do lists of the active server as they are kept on the device. Reading never needs the server, and a change
 * shows right away and is queued until [TodoSynchronizer] has sent it, so the lists can be used without a connection.
 * Saving a change also plans the sending, so it does not depend on the screen that made it staying around.
 */
@Suppress("TooManyFunctions")
class TodoRepository @Inject constructor(
    private val serverManager: ServerManager,
    private val dao: TodoCacheDao,
    private val syncScheduler: TodoSyncScheduler,
) {

    private fun observeActiveServerId() = serverManager.observeActiveServerId()

    // The change is saved already, so planning its sending must not be cut short with the screen that made it, and
    // must not fail it either: the next change or refresh plans the sending again
    private suspend fun planSending() = withContext(NonCancellable) {
        try {
            syncScheduler.scheduleForChange()
        } catch (e: Exception) {
            Timber.w(e, "Unable to plan the sending of the to-do changes")
        }
    }

    /** The to-do lists the server had when it was last reachable. */
    fun observeLists(): Flow<List<CachedTodoList>> = observeActiveServerId()
        .flatMapLatest { serverId -> if (serverId == null) flowOf(emptyList()) else dao.observeLists(serverId) }

    /** Keeps the lists, given with their name by entity id, so they can be shown without the server. */
    suspend fun saveLists(namesByEntityId: Map<String, String>) {
        val serverId = serverManager.activeServerId() ?: return
        dao.replaceLists(serverId, namesByEntityId.map { (entityId, name) -> CachedTodoList(serverId, entityId, name) })
    }

    /** The name kept for the list, null when it was never seen. */
    suspend fun listName(entityId: String): String? =
        serverManager.activeServerId()?.let { dao.getListName(it, entityId) }

    /** The items of the list, with the changes that are waiting to be sent. */
    fun observeItems(entityId: String): Flow<List<TodoItem>> = observeActiveServerId()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(emptyList()) else dao.observeItems(serverId, entityId)
        }
        .map { items -> items.map { it.toTodoItem() } }

    /** The items of the list once, for what cannot observe them. */
    suspend fun getItems(entityId: String): List<TodoItem> =
        serverManager.activeServerId()?.let { serverId -> dao.getItems(serverId, entityId).map { it.toTodoItem() } }
            .orEmpty()

    /** How many changes of the list wait to be sent to the server. */
    fun observePendingCount(entityId: String): Flow<Int> = observeActiveServerId()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(0) else dao.observeOperationCount(serverId, entityId)
        }

    /** Whether the items of the list were ever loaded from the server, so an empty list is really empty. */
    fun observeHasLoaded(entityId: String): Flow<Boolean> = observeActiveServerId()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(false) else dao.observeItemsSynced(serverId, entityId).map { it == true }
        }

    /** [observeHasLoaded] once. */
    suspend fun hasLoaded(entityId: String): Boolean =
        serverManager.activeServerId()?.let { dao.getItemsSynced(it, entityId) } == true

    /** Ticks or unticks the item identified by [itemKey], its uid or its summary when it has none. */
    suspend fun setCompleted(entityId: String, itemKey: String, completed: Boolean) {
        val serverId = serverManager.activeServerId() ?: return
        val status = if (completed) TodoItem.COMPLETED_STATUS else TodoItem.NEEDS_ACTION_STATUS
        dao.changeStatus(serverId, entityId, itemKey, status)
        planSending()
    }

    /** Removes the item identified by [itemKey], its uid or its summary when it has none. */
    suspend fun removeItem(entityId: String, itemKey: String) {
        val serverId = serverManager.activeServerId() ?: return
        dao.deleteItem(serverId, entityId, itemKey)
        planSending()
    }

    /** Removes the items that are ticked. */
    suspend fun clearCompleted(entityId: String) {
        val serverId = serverManager.activeServerId() ?: return
        dao.deleteCompleted(serverId, entityId, TodoItem.COMPLETED_STATUS)
        planSending()
    }
}

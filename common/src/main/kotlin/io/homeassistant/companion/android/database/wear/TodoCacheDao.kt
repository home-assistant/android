package io.homeassistant.companion.android.database.wear

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * The to-do lists kept on the device, so they can be shown and changed without a connection to the server.
 * The items and the queued changes are one DAO because a change of the items and its queued change are one transaction.
 */
@Suppress("TooManyFunctions")
@Dao
interface TodoCacheDao {

    @Query("SELECT * FROM todo_lists WHERE server_id = :serverId ORDER BY name COLLATE NOCASE ASC")
    fun observeLists(serverId: Int): Flow<List<CachedTodoList>>

    @Query("SELECT name FROM todo_lists WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun getListName(serverId: Int, entityId: String): String?

    @Query("DELETE FROM todo_lists WHERE server_id = :serverId")
    suspend fun clearLists(serverId: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addLists(lists: List<CachedTodoList>)

    @Query("SELECT * FROM todo_lists WHERE server_id = :serverId")
    suspend fun getLists(serverId: Int): List<CachedTodoList>

    /** How many servers there are with this id, 0 once it was removed. */
    @Query("SELECT COUNT(*) FROM servers WHERE id = :serverId")
    suspend fun countServers(serverId: Int): Int

    @Query("SELECT * FROM todo_lists WHERE needs_refresh = 1")
    suspend fun getListsNeedingRefresh(): List<CachedTodoList>

    @Query("UPDATE todo_lists SET needs_refresh = 1 WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun markNeedsRefresh(serverId: Int, entityId: String)

    @Query("UPDATE todo_lists SET needs_refresh = 0 WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun clearNeedsRefresh(serverId: Int, entityId: String)

    @Query(
        "UPDATE todo_lists SET rejected_changes = rejected_changes + :count " +
            "WHERE server_id = :serverId AND entity_id = :entityId",
    )
    suspend fun addRejectedChanges(serverId: Int, entityId: String, count: Int)

    @Query("SELECT rejected_changes FROM todo_lists WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun getRejectedChanges(serverId: Int, entityId: String): Int?

    @Query("UPDATE todo_lists SET rejected_changes = 0 WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun clearRejectedChanges(serverId: Int, entityId: String)

    @Query("SELECT items_synced FROM todo_lists WHERE server_id = :serverId AND entity_id = :entityId")
    fun observeItemsSynced(serverId: Int, entityId: String): Flow<Boolean?>

    @Query("SELECT items_synced FROM todo_lists WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun getItemsSynced(serverId: Int, entityId: String): Boolean?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addListIfMissing(list: CachedTodoList)

    @Query("UPDATE todo_lists SET items_synced = 1 WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun markItemsSynced(serverId: Int, entityId: String)

    /**
     * Replaces the lists with the ones of the server, a list that stays keeps what is known about its items. The items
     * of a list the server does not have any more are forgotten. The queued changes of such a list stay, so a change
     * the user made is never lost to an answer that was incomplete: the server refuses it if the list is really gone.
     * Nothing changes when the server gave no lists at all, which is more likely a partial answer, or when the server
     * was removed meanwhile, as this would bring back what was removed with it.
     */
    @Transaction
    suspend fun replaceLists(serverId: Int, lists: List<CachedTodoList>) {
        if (lists.isEmpty() || countServers(serverId) == 0) return
        val known = getLists(serverId).associateBy { it.entityId }
        (known.keys - lists.map { it.entityId }.toSet()).forEach { entityId -> clearItems(serverId, entityId) }
        clearLists(serverId)
        addLists(
            lists.map { list ->
                val before = known[list.entityId]
                list.copy(
                    itemsSynced = list.itemsSynced || before?.itemsSynced == true,
                    needsRefresh = list.needsRefresh || before?.needsRefresh == true,
                    rejectedChanges = list.rejectedChanges + (before?.rejectedChanges ?: 0),
                )
            },
        )
    }

    /** Notes that a queued change of the list left the queue, the list must be loaded again from the server. */
    @Transaction
    suspend fun recordDelivery(serverId: Int, entityId: String, rejected: Boolean) {
        // Nothing is noted for a server that was removed, or its cache would come back
        if (countServers(serverId) == 0) return
        // A refused change of a list the saved lists do not have is one of a list the server dropped, noting it would
        // bring the list back under its id. A change that was sent is always noted, the list can be a new one.
        val knownLists = getLists(serverId)
        if (rejected && knownLists.isNotEmpty() && knownLists.none { it.entityId == entityId }) return
        addListIfMissing(CachedTodoList(serverId, entityId, entityId))
        markNeedsRefresh(serverId, entityId)
        if (rejected) addRejectedChanges(serverId, entityId, 1)
    }

    /**
     * Takes a queued change out of the queue and notes that its list must be loaded again, in one step: if this is cut
     * short, the change is still queued, and so it is never gone without the list being noted.
     */
    @Transaction
    suspend fun finishOperation(operationId: Long, serverId: Int, entityId: String, rejected: Boolean) {
        removeOperation(operationId)
        recordDelivery(serverId, entityId, rejected)
    }

    /** The number of refused changes of the list that were not shown yet, they count as shown afterwards. */
    @Transaction
    suspend fun takeRejectedChanges(serverId: Int, entityId: String): Int {
        val count = getRejectedChanges(serverId, entityId) ?: 0
        if (count > 0) clearRejectedChanges(serverId, entityId)
        return count
    }

    @Query("SELECT * FROM todo_items WHERE server_id = :serverId AND entity_id = :entityId ORDER BY sort_order, id")
    fun observeItems(serverId: Int, entityId: String): Flow<List<CachedTodoItem>>

    @Query("SELECT * FROM todo_items WHERE server_id = :serverId AND entity_id = :entityId ORDER BY sort_order, id")
    suspend fun getItems(serverId: Int, entityId: String): List<CachedTodoItem>

    @Query("DELETE FROM todo_items WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun clearItems(serverId: Int, entityId: String)

    @Insert
    suspend fun addItems(items: List<CachedTodoItem>)

    @Insert
    suspend fun addItem(item: CachedTodoItem)

    @Query(
        "UPDATE todo_items SET status = :status WHERE server_id = :serverId AND entity_id = :entityId " +
            "AND COALESCE(uid, summary) = :itemKey",
    )
    suspend fun setStatus(serverId: Int, entityId: String, itemKey: String, status: String)

    @Query(
        "DELETE FROM todo_items WHERE server_id = :serverId AND entity_id = :entityId " +
            "AND COALESCE(uid, summary) = :itemKey",
    )
    suspend fun removeItem(serverId: Int, entityId: String, itemKey: String)

    @Query("DELETE FROM todo_items WHERE server_id = :serverId AND entity_id = :entityId AND status = :status")
    suspend fun removeItemsWithStatus(serverId: Int, entityId: String, status: String)

    @Query("DELETE FROM todo_items WHERE server_id = :serverId")
    suspend fun clearItemsOfServer(serverId: Int)

    @Query("DELETE FROM todo_operations WHERE server_id = :serverId")
    suspend fun clearOperationsOfServer(serverId: Int)

    @Query("DELETE FROM todo_operations WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun clearOperations(serverId: Int, entityId: String)

    /** Forgets everything kept for a server that was removed: its lists, their items and the queued changes. */
    @Transaction
    suspend fun deleteServer(serverId: Int) {
        clearOperationsOfServer(serverId)
        clearItemsOfServer(serverId)
        clearLists(serverId)
    }

    @Query("SELECT * FROM todo_operations ORDER BY id")
    suspend fun getOperations(): List<PendingTodoOperation>

    @Query("SELECT COUNT(*) FROM todo_operations WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun countOperations(serverId: Int, entityId: String): Int

    @Query("SELECT COUNT(*) FROM todo_operations WHERE server_id = :serverId AND entity_id = :entityId")
    fun observeOperationCount(serverId: Int, entityId: String): Flow<Int>

    @Insert
    suspend fun addOperation(operation: PendingTodoOperation)

    @Query("DELETE FROM todo_operations WHERE id = :id")
    suspend fun removeOperation(id: Long)

    @Query("UPDATE todo_operations SET attempts = attempts + 1 WHERE id = :id")
    suspend fun addAttempt(id: Long)

    /**
     * Replaces the items with what the server returned, unless a change made here is still waiting to be sent.
     * The list is then known to have been loaded, also when it has no items.
     */
    @Transaction
    suspend fun replaceItemsUnlessPending(
        serverId: Int,
        entityId: String,
        items: List<CachedTodoItem>,
        listName: String,
    ): Boolean {
        // The server can have been removed while the answer was on its way, it must not bring its cache back
        if (countServers(serverId) == 0 || countOperations(serverId, entityId) > 0) return false
        clearItems(serverId, entityId)
        addItems(items)
        addListIfMissing(CachedTodoList(serverId, entityId, listName))
        markItemsSynced(serverId, entityId)
        clearNeedsRefresh(serverId, entityId)
        return true
    }

    /**
     * Shows the new status of the item and queues sending it. Every change is kept, because the order of the queue
     * matters: a status that came before a removal of the completed items must still be sent before it.
     */
    @Transaction
    suspend fun changeStatus(serverId: Int, entityId: String, itemKey: String, status: String) {
        setStatus(serverId, entityId, itemKey, status)
        addOperation(
            PendingTodoOperation(
                serverId = serverId,
                entityId = entityId,
                type = PendingTodoOperation.TYPE_SET_STATUS,
                itemKey = itemKey,
                value = status,
            ),
        )
    }

    /** Hides the item and queues removing it. */
    @Transaction
    suspend fun deleteItem(serverId: Int, entityId: String, itemKey: String) {
        removeItem(serverId, entityId, itemKey)
        addOperation(
            PendingTodoOperation(
                serverId = serverId,
                entityId = entityId,
                type = PendingTodoOperation.TYPE_REMOVE,
                itemKey = itemKey,
            ),
        )
    }

    /**
     * Hides the items with [completedStatus] and queues removing each of them. The server's own way to clear a list
     * of its completed items is not used, as it would also remove an item that was completed on another device.
     */
    @Transaction
    suspend fun deleteCompleted(serverId: Int, entityId: String, completedStatus: String) {
        val completed = getItems(serverId, entityId).filter { it.status == completedStatus }
        removeItemsWithStatus(serverId, entityId, completedStatus)
        completed.forEach { item ->
            addOperation(
                PendingTodoOperation(
                    serverId = serverId,
                    entityId = entityId,
                    type = PendingTodoOperation.TYPE_REMOVE,
                    itemKey = item.uid ?: item.summary,
                ),
            )
        }
    }
}

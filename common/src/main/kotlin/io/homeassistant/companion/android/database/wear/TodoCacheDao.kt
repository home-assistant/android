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

    @Transaction
    suspend fun replaceLists(serverId: Int, lists: List<CachedTodoList>) {
        clearLists(serverId)
        addLists(lists)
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
        "SELECT COALESCE(MAX(sort_order), -1) + 1 FROM todo_items " +
            "WHERE server_id = :serverId AND entity_id = :entityId",
    )
    suspend fun nextSortOrder(serverId: Int, entityId: String): Int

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

    @Query(
        "DELETE FROM todo_operations WHERE server_id = :serverId AND entity_id = :entityId " +
            "AND type = :type AND item_key = :itemKey",
    )
    suspend fun removeOperations(serverId: Int, entityId: String, type: String, itemKey: String)

    @Query(
        "DELETE FROM todo_operations WHERE server_id = :serverId AND entity_id = :entityId AND item_key = :itemKey",
    )
    suspend fun removeOperationsOfItem(serverId: Int, entityId: String, itemKey: String)

    @Query(
        "SELECT COUNT(*) FROM todo_operations WHERE server_id = :serverId AND entity_id = :entityId " +
            "AND type = :type AND item_key = :itemKey",
    )
    suspend fun countOperations(serverId: Int, entityId: String, type: String, itemKey: String): Int

    /** Replaces the items with what the server returned, unless a change made here is still waiting to be sent. */
    @Transaction
    suspend fun replaceItemsUnlessPending(serverId: Int, entityId: String, items: List<CachedTodoItem>): Boolean {
        if (countOperations(serverId, entityId) > 0) return false
        clearItems(serverId, entityId)
        addItems(items)
        return true
    }

    /** Shows the new status of the item and queues sending it, only the last status of an item needs sending. */
    @Transaction
    suspend fun changeStatus(serverId: Int, entityId: String, itemKey: String, status: String) {
        setStatus(serverId, entityId, itemKey, status)
        removeOperations(serverId, entityId, PendingTodoOperation.TYPE_SET_STATUS, itemKey)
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

    /** Shows the new item at the end of the list and queues sending it. */
    @Transaction
    suspend fun addNewItem(serverId: Int, entityId: String, summary: String, status: String) {
        addItem(
            CachedTodoItem(
                serverId = serverId,
                entityId = entityId,
                summary = summary,
                status = status,
                sortOrder = nextSortOrder(serverId, entityId),
            ),
        )
        addOperation(
            PendingTodoOperation(
                serverId = serverId,
                entityId = entityId,
                type = PendingTodoOperation.TYPE_ADD,
                itemKey = summary,
            ),
        )
    }

    /**
     * Hides the item and queues removing it. An item added here that the server never got is just forgotten,
     * together with everything that was queued for it.
     */
    @Transaction
    suspend fun deleteItem(serverId: Int, entityId: String, itemKey: String) {
        val notSentYet = countOperations(serverId, entityId, PendingTodoOperation.TYPE_ADD, itemKey) > 0
        removeItem(serverId, entityId, itemKey)
        if (notSentYet) {
            removeOperationsOfItem(serverId, entityId, itemKey)
        } else {
            addOperation(
                PendingTodoOperation(
                    serverId = serverId,
                    entityId = entityId,
                    type = PendingTodoOperation.TYPE_REMOVE,
                    itemKey = itemKey,
                ),
            )
        }
    }

    /** Hides the items with [completedStatus] and queues removing them. */
    @Transaction
    suspend fun deleteCompleted(serverId: Int, entityId: String, completedStatus: String) {
        removeItemsWithStatus(serverId, entityId, completedStatus)
        addOperation(
            PendingTodoOperation(
                serverId = serverId,
                entityId = entityId,
                type = PendingTodoOperation.TYPE_CLEAR_COMPLETED,
            ),
        )
    }
}

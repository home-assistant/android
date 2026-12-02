package io.homeassistant.companion.android.database.wear

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import java.util.UUID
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

    @Query("SELECT entity_id FROM todo_lists WHERE server_id = :serverId AND items_synced = 1")
    suspend fun getSyncedEntityIds(serverId: Int): List<String>

    @Query("SELECT items_synced FROM todo_lists WHERE server_id = :serverId AND entity_id = :entityId")
    fun observeItemsSynced(serverId: Int, entityId: String): Flow<Boolean?>

    @Query("SELECT items_synced FROM todo_lists WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun getItemsSynced(serverId: Int, entityId: String): Boolean?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addListIfMissing(list: CachedTodoList)

    @Query("UPDATE todo_lists SET items_synced = 1 WHERE server_id = :serverId AND entity_id = :entityId")
    suspend fun markItemsSynced(serverId: Int, entityId: String)

    /** Replaces the lists with the ones of the server, a list that stays keeps its mark of having loaded its items. */
    @Transaction
    suspend fun replaceLists(serverId: Int, lists: List<CachedTodoList>) {
        val synced = getSyncedEntityIds(serverId).toSet()
        clearLists(serverId)
        addLists(lists.map { it.copy(itemsSynced = it.itemsSynced || it.entityId in synced) })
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
        "SELECT summary FROM todo_items WHERE server_id = :serverId AND entity_id = :entityId " +
            "AND COALESCE(uid, summary) = :itemKey LIMIT 1",
    )
    suspend fun getItemSummary(serverId: Int, entityId: String, itemKey: String): String?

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
        if (countOperations(serverId, entityId) > 0) return false
        clearItems(serverId, entityId)
        addItems(items)
        addListIfMissing(CachedTodoList(serverId, entityId, listName))
        markItemsSynced(serverId, entityId)
        return true
    }

    /**
     * Shows the new status of the item and queues sending it. Every change is kept, because the order of the queue
     * matters: a status that came before a removal of the completed items must still be sent before it.
     */
    @Transaction
    suspend fun changeStatus(serverId: Int, entityId: String, itemKey: String, status: String) {
        val summary = getItemSummary(serverId, entityId, itemKey)
        setStatus(serverId, entityId, itemKey, status)
        addOperation(
            PendingTodoOperation(
                serverId = serverId,
                entityId = entityId,
                type = PendingTodoOperation.TYPE_SET_STATUS,
                itemKey = itemKey,
                value = status,
                itemSummary = summary,
            ),
        )
    }

    /**
     * Shows the new item at the end of the list and queues sending it. The item gets a unique local uid, so items
     * with the same text stay apart until the server returns them with their own.
     */
    @Transaction
    suspend fun addNewItem(serverId: Int, entityId: String, summary: String, status: String) {
        val localUid = LOCAL_UID_PREFIX + UUID.randomUUID()
        addItem(
            CachedTodoItem(
                serverId = serverId,
                entityId = entityId,
                uid = localUid,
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
                itemKey = localUid,
                itemSummary = summary,
            ),
        )
    }

    /**
     * Hides the item and queues removing it. This is also queued for an item that was added here and not sent yet,
     * the addition may already be on its way to the server and would bring the item back.
     */
    @Transaction
    suspend fun deleteItem(serverId: Int, entityId: String, itemKey: String) {
        val summary = getItemSummary(serverId, entityId, itemKey)
        removeItem(serverId, entityId, itemKey)
        addOperation(
            PendingTodoOperation(
                serverId = serverId,
                entityId = entityId,
                type = PendingTodoOperation.TYPE_REMOVE,
                itemKey = itemKey,
                itemSummary = summary,
            ),
        )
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

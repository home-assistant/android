package io.homeassistant.companion.android.common.data.todo

import io.homeassistant.companion.android.database.wear.CachedTodoItem
import io.homeassistant.companion.android.database.wear.CachedTodoList
import io.homeassistant.companion.android.database.wear.PendingTodoOperation
import io.homeassistant.companion.android.database.wear.TodoCacheDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** A [TodoCacheDao] in memory, the transactions of the interface are plain calls here. */
class FakeTodoCacheDao : TodoCacheDao {

    private val lists = MutableStateFlow<List<CachedTodoList>>(emptyList())
    private val items = MutableStateFlow<List<CachedTodoItem>>(emptyList())
    private val operations = MutableStateFlow<List<PendingTodoOperation>>(emptyList())
    private var nextId = 1L

    private fun CachedTodoItem.matches(serverId: Int, entityId: String) = this.serverId == serverId && this.entityId == entityId

    private fun CachedTodoItem.hasKey(itemKey: String) = (uid ?: summary) == itemKey

    override fun observeLists(serverId: Int): Flow<List<CachedTodoList>> = lists.map { all -> all.filter { it.serverId == serverId }.sortedBy { it.name.lowercase() } }

    override suspend fun getListName(serverId: Int, entityId: String): String? = lists.value.firstOrNull { it.serverId == serverId && it.entityId == entityId }?.name

    override suspend fun clearLists(serverId: Int) {
        lists.value = lists.value.filterNot { it.serverId == serverId }
    }

    override suspend fun addLists(lists: List<CachedTodoList>) {
        this.lists.value = this.lists.value + lists
    }

    private fun List<CachedTodoItem>.inListOrder() = sortedWith(compareBy({ it.sortOrder }, { it.id }))

    override fun observeItems(serverId: Int, entityId: String): Flow<List<CachedTodoItem>> = items.map { all -> all.filter { it.matches(serverId, entityId) }.inListOrder() }

    override suspend fun getItems(serverId: Int, entityId: String): List<CachedTodoItem> = items.value.filter { it.matches(serverId, entityId) }.inListOrder()

    override suspend fun clearItems(serverId: Int, entityId: String) {
        items.value = items.value.filterNot { it.matches(serverId, entityId) }
    }

    override suspend fun addItems(items: List<CachedTodoItem>) {
        items.forEach { addItem(it) }
    }

    override suspend fun addItem(item: CachedTodoItem) {
        items.value = items.value + item.copy(id = nextId++)
    }

    override suspend fun setStatus(serverId: Int, entityId: String, itemKey: String, status: String) {
        items.value = items.value.map {
            if (it.matches(serverId, entityId) && it.hasKey(itemKey)) it.copy(status = status) else it
        }
    }

    override suspend fun removeItem(serverId: Int, entityId: String, itemKey: String) {
        items.value = items.value.filterNot { it.matches(serverId, entityId) && it.hasKey(itemKey) }
    }

    override suspend fun removeItemsWithStatus(serverId: Int, entityId: String, status: String) {
        items.value = items.value.filterNot { it.matches(serverId, entityId) && it.status == status }
    }

    /** Whether the server of the cache is still there, a test sets it to false to remove the server. */
    var serverExists = true

    override suspend fun countServers(serverId: Int): Int = if (serverExists) 1 else 0

    override suspend fun clearItemsOfServer(serverId: Int) {
        items.value = items.value.filterNot { it.serverId == serverId }
    }

    override suspend fun clearOperations(serverId: Int, entityId: String) {
        operations.value = operations.value.filterNot { it.serverId == serverId && it.entityId == entityId }
    }

    override suspend fun clearOperationsOfServer(serverId: Int) {
        operations.value = operations.value.filterNot { it.serverId == serverId }
    }

    override suspend fun getOperations(): List<PendingTodoOperation> = operations.value.sortedBy { it.id }

    override suspend fun countOperations(serverId: Int, entityId: String): Int = operations.value.count { it.serverId == serverId && it.entityId == entityId }

    override fun observeOperationCount(serverId: Int, entityId: String): Flow<Int> = operations.map { all -> all.count { it.serverId == serverId && it.entityId == entityId } }

    override suspend fun addOperation(operation: PendingTodoOperation) {
        operations.value = operations.value + operation.copy(id = nextId++)
    }

    override suspend fun removeOperation(id: Long) {
        operations.value = operations.value.filterNot { it.id == id }
    }

    override suspend fun addAttempt(id: Long) {
        operations.value = operations.value.map { if (it.id == id) it.copy(attempts = it.attempts + 1) else it }
    }

    override suspend fun getLists(serverId: Int): List<CachedTodoList> = lists.value.filter { it.serverId == serverId }

    override suspend fun getListsNeedingRefresh(): List<CachedTodoList> = lists.value.filter { it.needsRefresh }

    private fun updateList(serverId: Int, entityId: String, change: (CachedTodoList) -> CachedTodoList) {
        lists.value = lists.value.map { if (it.serverId == serverId && it.entityId == entityId) change(it) else it }
    }

    override suspend fun markNeedsRefresh(serverId: Int, entityId: String) = updateList(serverId, entityId) { it.copy(needsRefresh = true) }

    override suspend fun clearNeedsRefresh(serverId: Int, entityId: String) = updateList(serverId, entityId) { it.copy(needsRefresh = false) }

    override suspend fun addRejectedChanges(serverId: Int, entityId: String, count: Int) = updateList(serverId, entityId) { it.copy(rejectedChanges = it.rejectedChanges + count) }

    override suspend fun getRejectedChanges(serverId: Int, entityId: String): Int? = lists.value.firstOrNull { it.serverId == serverId && it.entityId == entityId }?.rejectedChanges

    override suspend fun clearRejectedChanges(serverId: Int, entityId: String) = updateList(serverId, entityId) { it.copy(rejectedChanges = 0) }

    override fun observeItemsSynced(serverId: Int, entityId: String): Flow<Boolean?> = lists.map { all -> all.firstOrNull { it.serverId == serverId && it.entityId == entityId }?.itemsSynced }

    override suspend fun getItemsSynced(serverId: Int, entityId: String): Boolean? = lists.value.firstOrNull { it.serverId == serverId && it.entityId == entityId }?.itemsSynced

    override suspend fun addListIfMissing(list: CachedTodoList) {
        if (lists.value.none { it.serverId == list.serverId && it.entityId == list.entityId }) {
            lists.value = lists.value + list
        }
    }

    override suspend fun markItemsSynced(serverId: Int, entityId: String) {
        lists.value = lists.value.map {
            if (it.serverId == serverId && it.entityId == entityId) it.copy(itemsSynced = true) else it
        }
    }
}

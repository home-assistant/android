package io.homeassistant.companion.android.common.data.todo

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.TODO_DOMAIN
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.wear.CachedTodoItem
import io.homeassistant.companion.android.database.wear.PendingTodoOperation
import io.homeassistant.companion.android.database.wear.TodoCacheDao
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

private const val ADD_ITEM_ACTION = "add_item"
private const val REMOVE_ITEM_ACTION = "remove_item"
private const val REMOVE_COMPLETED_ACTION = "remove_completed_items"
private const val KEY_ENTITY_ID = "entity_id"
private const val KEY_ITEM = "item"
private const val SYNC_WORK_NAME = "todo_sync"

/** Plans another try to send the changes of the to-do lists once the device is online. */
class TodoSyncScheduler @Inject constructor(@ApplicationContext private val context: Context) {

    fun schedule() {
        val request = OneTimeWorkRequestBuilder<TodoSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(SYNC_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }
}

/** Sends the changes of the to-do lists that were made while the server could not be reached. */
class TodoSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context.applicationContext, params) {

    companion object {
        // An entry point, the Hilt worker factory does not compile in this project, see ResyncRegistrationWorker
        @EntryPoint
        @InstallIn(SingletonComponent::class)
        internal interface TodoSyncWorkerEntryPoint {
            fun todoSynchronizer(): TodoSynchronizer
        }
    }

    override suspend fun doWork(): Result {
        val synchronizer = EntryPoints.get(applicationContext, TodoSyncWorkerEntryPoint::class.java).todoSynchronizer()
        return if (synchronizer.sync().hasPending) Result.retry() else Result.success()
    }
}

/** What [TodoSynchronizer.sync] did, [rejected] counts the changes the server answered it does not accept. */
data class TodoSyncResult(val hasPending: Boolean, val rejected: Int = 0)

/** What [TodoSynchronizer.refresh] did, [isOffline] when the list could not be brought up to date. */
data class TodoRefreshResult(val isOffline: Boolean, val rejected: Int = 0)

/**
 * Sends the queued changes of the to-do lists to the server in the order they were made, and brings the kept lists up
 * to date with what the server has.
 */
@Singleton
class TodoSynchronizer @Inject constructor(
    private val serverManager: ServerManager,
    private val dao: TodoCacheDao,
    private val syncScheduler: TodoSyncScheduler,
) {
    private val syncMutex = Mutex()

    // The newest refresh of each list, the answer of an older one may be older than what the device already has
    private val refreshCounter = AtomicLong()
    private val latestRefreshes = ConcurrentHashMap<String, Long>()

    /**
     * Sends the queued changes. It stops at the first one the server cannot be reached for, to try again later, and
     * drops one the server answered it does not accept, which would block all the ones after it.
     */
    suspend fun sync(): TodoSyncResult = syncMutex.withLock {
        var rejected = 0
        for (operation in dao.getOperations()) {
            when {
                serverManager.getServer(operation.serverId) == null -> dao.removeOperation(operation.id)
                send(operation) -> dao.removeOperation(operation.id)
                isReachable(operation) -> {
                    Timber.w("The server does not accept to-do change ${operation.type}, dropping it")
                    dao.removeOperation(operation.id)
                    rejected++
                }
                else -> {
                    syncScheduler.schedule()
                    return@withLock TodoSyncResult(hasPending = true, rejected = rejected)
                }
            }
        }
        TodoSyncResult(hasPending = false, rejected = rejected)
    }

    /**
     * Sends the queued changes and then replaces the kept items of the list with the ones of the server. Nothing is
     * replaced while a change is still queued, so that it does not disappear from the screen.
     */
    suspend fun refresh(entityId: String): TodoRefreshResult {
        val serverId = serverManager.activeServerId() ?: return TodoRefreshResult(isOffline = true)
        val refreshId = refreshCounter.incrementAndGet()
        latestRefreshes[entityId] = refreshId
        val sync = sync()
        val items = if (sync.hasPending) null else fetch(serverId, entityId)
        if (items != null && latestRefreshes[entityId] == refreshId) {
            dao.replaceItemsUnlessPending(
                serverId,
                entityId,
                items.mapIndexed { index, item ->
                    CachedTodoItem(
                        serverId = serverId,
                        entityId = entityId,
                        uid = item.uid,
                        summary = item.summary.orEmpty(),
                        status = item.status ?: TodoItem.NEEDS_ACTION_STATUS,
                        sortOrder = index,
                    )
                },
            )
        }
        return TodoRefreshResult(isOffline = items == null, rejected = sync.rejected)
    }

    private suspend fun fetch(serverId: Int, entityId: String): List<TodoItem>? = try {
        serverManager.webSocketRepository(serverId).getTodos(entityId)?.response?.get(entityId)?.items
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "Unable to load to-do list $entityId")
        null
    }

    private suspend fun send(operation: PendingTodoOperation): Boolean = try {
        sendOperation(operation)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "Unable to send to-do change ${operation.type}")
        false
    }

    private suspend fun sendOperation(operation: PendingTodoOperation): Boolean {
        val entityData = mapOf(KEY_ENTITY_ID to operation.entityId)
        val itemKey = operation.itemKey
        val integration = serverManager.integrationRepository(operation.serverId)
        return when {
            operation.type == PendingTodoOperation.TYPE_CLEAR_COMPLETED -> {
                integration.callAction(TODO_DOMAIN, REMOVE_COMPLETED_ACTION, entityData)
                true
            }
            // Nothing to send for an item without key
            itemKey == null -> true
            operation.type == PendingTodoOperation.TYPE_ADD -> {
                integration.callAction(TODO_DOMAIN, ADD_ITEM_ACTION, entityData + (KEY_ITEM to itemKey))
                true
            }
            operation.type == PendingTodoOperation.TYPE_REMOVE -> {
                integration.callAction(TODO_DOMAIN, REMOVE_ITEM_ACTION, entityData + (KEY_ITEM to itemKey))
                true
            }
            operation.type == PendingTodoOperation.TYPE_SET_STATUS ->
                serverManager.webSocketRepository(operation.serverId)
                    .updateTodo(operation.entityId, itemKey, null, operation.value)
            else -> true
        }
    }

    /** Whether the server answers, to tell a change it refuses from a server that cannot be reached. */
    private suspend fun isReachable(operation: PendingTodoOperation): Boolean = try {
        serverManager.webSocketRepository(operation.serverId).getTodos(operation.entityId) != null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.d(e, "The server cannot be reached for to-do list ${operation.entityId}")
        false
    }
}

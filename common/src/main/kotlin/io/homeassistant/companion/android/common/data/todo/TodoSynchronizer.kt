package io.homeassistant.companion.android.common.data.todo

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

private const val ADD_ITEM_ACTION = "add_item"
private const val REMOVE_ITEM_ACTION = "remove_item"
private const val REMOVE_COMPLETED_ACTION = "remove_completed_items"
private const val KEY_ENTITY_ID = "entity_id"
private const val KEY_ITEM = "item"
private const val SYNC_WORK_NAME = "todo_sync"

// How often a change may fail while the server can be reached, before it is considered refused
private const val MAX_ATTEMPTS = 3

// How often the background work tries again to load a list, when no change is waiting to be sent
internal const val MAX_REFRESH_ATTEMPTS = 5

/** Plans another try to send the changes of the to-do lists once the device is online. */
class TodoSyncScheduler @Inject constructor(@ApplicationContext private val context: Context) {

    /** Plans the sending of the queued changes for when there is a network, unless it is already planned. */
    fun schedule() {
        enqueue(ExistingWorkPolicy.KEEP)
    }

    /**
     * Plans the sending of a change that was just saved. Work that has not started yet will see the change. Work that
     * is running may be past its last look at the queue, so one more run follows it, which is never more than one as
     * the next change finds that run waiting.
     */
    suspend fun scheduleForChange() {
        val states = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(SYNC_WORK_NAME).first()
            .map { it.state }
        when {
            states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED } -> Unit
            states.any { it == WorkInfo.State.RUNNING } -> enqueue(ExistingWorkPolicy.APPEND_OR_REPLACE)
            else -> enqueue(ExistingWorkPolicy.KEEP)
        }
    }

    private fun enqueue(policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<TodoSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(SYNC_WORK_NAME, policy, request)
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

    /**
     * Tries again while changes are queued. A list that only has to be loaded again is tried a few times, as one that
     * was deleted on the server can never be loaded, the next change or visit of the list tries it again.
     */
    override suspend fun doWork(): Result {
        val synchronizer = EntryPoints.get(applicationContext, TodoSyncWorkerEntryPoint::class.java).todoSynchronizer()
        val isWorkWaiting = synchronizer.syncAndRefresh()
        val tryAgain = shouldTryAgain(isWorkWaiting, synchronizer.hasQueuedChanges(), runAttemptCount)
        return if (tryAgain) Result.retry() else Result.success()
    }
}

/**
 * Whether the background work is tried again: always while a change is queued, also one that came in after the work
 * looked at what is waiting, and for a list that only has to be loaded again until it was run [MAX_REFRESH_ATTEMPTS]
 * times, as such a list may never be loadable.
 */
internal fun shouldTryAgain(isWorkWaiting: Boolean, hasQueuedChanges: Boolean, runAttemptCount: Int): Boolean =
    hasQueuedChanges || (isWorkWaiting && runAttemptCount < MAX_REFRESH_ATTEMPTS)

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

    // The newest refresh of each list, the answer of an older one may be older than what the device already has.
    // The check and the replacing of the items are one step under the lock, so a newer answer is never overwritten.
    private val refreshCounter = AtomicLong()
    private val latestRefreshes = ConcurrentHashMap<Pair<Int, String>, Long>()
    private val replaceMutex = Mutex()

    private enum class Delivery { SENT, DROPPED, REJECTED, BLOCKED }

    /**
     * Sends the queued changes. It stops at the first one that cannot be sent, to try again later, and drops one the
     * server keeps refusing while it can be reached, which would block all the ones after it. The list of every change
     * that left the queue is noted to be loaded again, and the refused ones are noted for the screen of the list.
     */
    suspend fun sync(): TodoSyncResult = syncMutex.withLock {
        val operations = dao.getOperations()
        // Planned before the attempt, so the changes are still sent when this one is cut short
        if (operations.isNotEmpty()) syncScheduler.schedule()
        var rejected = 0
        var blocked = false
        for (operation in operations) {
            val delivered = deliver(operation)
            // Once the server has the change it must also leave the queue, or a cut short sync sends it twice
            withContext(NonCancellable) {
                // A server removed meanwhile gets nothing noted, or the cache of the removed server would come back
                val serverGone = delivered != Delivery.BLOCKED && serverManager.getServer(operation.serverId) == null
                when (if (serverGone) Delivery.DROPPED else delivered) {
                    Delivery.SENT ->
                        dao.finishOperation(operation.id, operation.serverId, operation.entityId, rejected = false)
                    Delivery.DROPPED -> dao.removeOperation(operation.id)
                    Delivery.REJECTED -> {
                        dao.finishOperation(operation.id, operation.serverId, operation.entityId, rejected = true)
                        rejected++
                    }
                    Delivery.BLOCKED -> blocked = true
                }
            }
            if (blocked) break
        }
        TodoSyncResult(hasPending = blocked, rejected = rejected)
    }

    /**
     * Sends the queued changes in the background, and loads again the lists whose changes were sent, so a change the
     * server refused does not stay on the screen. A list that could not be loaded stays noted for the next run, and
     * so do changes that are still queued after this, which is what the result tells: whether work is waiting. A
     * failed load never counts as final, as it can be a timeout, only a server that is gone is not waited for.
     */
    suspend fun syncAndRefresh(): Boolean {
        sync()
        for (list in dao.getListsNeedingRefresh()) {
            if (serverManager.getServer(list.serverId) == null) {
                dao.clearNeedsRefresh(list.serverId, list.entityId)
            } else {
                refresh(list.serverId, list.entityId, consumeRejections = false)
            }
        }
        return hasQueuedChanges() || dao.getListsNeedingRefresh().isNotEmpty()
    }

    /** Whether a change made on this device still waits to be sent to a server. */
    suspend fun hasQueuedChanges(): Boolean = dao.getOperations().isNotEmpty()

    /**
     * Sends the queued changes and then replaces the kept items of the list with the ones of the server. Nothing is
     * replaced while a change of the list is still queued, so that it does not disappear from the screen. With
     * [consumeRejections] the changes of the list that the server refused, also in the background, are in the result.
     */
    suspend fun refresh(entityId: String, consumeRejections: Boolean = true): TodoRefreshResult {
        val serverId = serverManager.activeServerId() ?: return TodoRefreshResult(isOffline = true)
        return refresh(serverId, entityId, consumeRejections)
    }

    private suspend fun refresh(serverId: Int, entityId: String, consumeRejections: Boolean): TodoRefreshResult {
        val key = serverId to entityId
        val refreshId = refreshCounter.incrementAndGet()
        // The larger one stays: two refreshes can get their ids in one order and note them in the other
        latestRefreshes.merge(key, refreshId) { noted, new -> maxOf(noted, new) }
        sync()
        // A change of another list that cannot be sent does not keep this one from being loaded
        val items = if (dao.countOperations(serverId, entityId) > 0) null else fetch(serverId, entityId)
        if (items != null) {
            val cachedItems = items.mapIndexed { index, item ->
                CachedTodoItem(
                    serverId = serverId,
                    entityId = entityId,
                    uid = item.uid,
                    summary = item.summary.orEmpty(),
                    status = item.status ?: TodoItem.NEEDS_ACTION_STATUS,
                    sortOrder = index,
                )
            }
            replaceMutex.withLock {
                // An answer that comes after the server was removed must not bring its cache back
                if (latestRefreshes[key] == refreshId && serverManager.getServer(serverId) != null) {
                    dao.replaceItemsUnlessPending(serverId, entityId, cachedItems, entityId)
                }
            }
        }
        val rejected = if (consumeRejections) dao.takeRejectedChanges(serverId, entityId) else 0
        return TodoRefreshResult(isOffline = items == null, rejected = rejected)
    }

    /**
     * Adds an item to the list on the server, which gives it its identity. Unlike the other changes this is not
     * queued, so it needs a connection. Returns whether the server added it, nothing is added for a blank text.
     */
    suspend fun addItem(entityId: String, summary: String): Boolean {
        val trimmed = summary.trim()
        val serverId = serverManager.activeServerId()
        if (trimmed.isEmpty() || serverId == null) return false
        return try {
            serverManager.integrationRepository(serverId)
                .callAction(TODO_DOMAIN, ADD_ITEM_ACTION, mapOf(KEY_ENTITY_ID to entityId, KEY_ITEM to trimmed))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Unable to add an item to to-do list $entityId")
            false
        }
    }

    /** Tries to send the change, taking it out of the queue is left to the caller so it is done with the list noted. */
    private suspend fun deliver(operation: PendingTodoOperation): Delivery = when {
        serverManager.getServer(operation.serverId) == null -> Delivery.DROPPED
        send(operation) -> Delivery.SENT
        // Not reaching the server says nothing about the change, only a server that answers can refuse it
        !isReachable(operation.serverId) -> Delivery.BLOCKED
        operation.attempts + 1 >= MAX_ATTEMPTS -> {
            Timber.w("The server does not accept to-do change ${operation.type}, dropping it")
            Delivery.REJECTED
        }
        else -> {
            dao.addAttempt(operation.id)
            Delivery.BLOCKED
        }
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
        return when {
            operation.type == PendingTodoOperation.TYPE_CLEAR_COMPLETED -> {
                serverManager.integrationRepository(operation.serverId)
                    .callAction(TODO_DOMAIN, REMOVE_COMPLETED_ACTION, entityData)
                true
            }
            // Nothing to send for an item without key
            itemKey == null -> true
            operation.type == PendingTodoOperation.TYPE_REMOVE -> {
                serverManager.integrationRepository(operation.serverId)
                    .callAction(TODO_DOMAIN, REMOVE_ITEM_ACTION, entityData + (KEY_ITEM to itemKey))
                true
            }
            operation.type == PendingTodoOperation.TYPE_SET_STATUS ->
                serverManager.webSocketRepository(operation.serverId)
                    .updateTodo(operation.entityId, itemKey, null, operation.value)
            else -> true
        }
    }

    /**
     * Whether the server answers, to tell a change it refuses from a server that cannot be reached. This does not
     * depend on the list, so one the user may not access any more does not look like a server that is gone.
     */
    private suspend fun isReachable(serverId: Int): Boolean = try {
        serverManager.webSocketRepository(serverId).sendPing()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.d(e, "The server cannot be reached")
        false
    }
}

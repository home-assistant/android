package io.homeassistant.companion.android.common.data.todo

import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoResponse
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.wear.CachedTodoItem
import io.homeassistant.companion.android.database.wear.CachedTodoList
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TodoSynchronizerTest {

    private val dao = FakeTodoCacheDao()
    private val server: Server = mockk { coEvery { id } returns SERVER_ID }
    private val webSocket: WebSocketRepository = mockk(relaxed = true)
    private val integration: IntegrationRepository = mockk(relaxed = true)
    private val serverManager: ServerManager = mockk {
        coEvery { getServer() } returns server
        coEvery { getServer(SERVER_ID) } returns server
        every { serversFlow } returns flowOf(listOf(server))
        coEvery { webSocketRepository(any()) } returns webSocket
        coEvery { integrationRepository(any()) } returns integration
    }
    private val scheduler: TodoSyncScheduler = mockk(relaxed = true)
    private val repository = TodoRepository(serverManager, dao, scheduler)
    private val synchronizer = TodoSynchronizer(serverManager, dao, scheduler)

    private fun serverItems(vararg items: TodoItem) = GetTodosResponse(mapOf(LIST to TodoResponse(items.toList())))

    private suspend fun givenCachedItem(uid: String, summary: String) {
        dao.addItem(
            CachedTodoItem(
                serverId = SERVER_ID,
                entityId = LIST,
                uid = uid,
                summary = summary,
                status = TodoItem.NEEDS_ACTION_STATUS,
                sortOrder = 0,
            ),
        )
    }

    @Test
    fun `Given changes made offline when the server can be reached then they are sent in order and the queue is empty`() = runTest {
        givenCachedItem("1", "Milk")
        givenCachedItem("2", "Bread")
        repository.removeItem(LIST, "2")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns true

        val result = synchronizer.sync()

        assertFalse(result.hasPending)
        assertTrue(dao.getOperations().isEmpty())
        coVerifyOrder {
            integration.callAction("todo", "remove_item", mapOf("entity_id" to LIST, "item" to "2"))
            webSocket.updateTodo(LIST, "1", null, TodoItem.COMPLETED_STATUS)
        }
    }

    @Test
    fun `Given the server cannot be reached when syncing then the changes stay queued and a retry is planned`() = runTest {
        givenCachedItem("1", "Milk")
        givenCachedItem("2", "Bread")
        repository.setCompleted(LIST, "1", completed = true)
        repository.removeItem(LIST, "2")
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } throws IllegalStateException("offline")
        coEvery { webSocket.getTodos(LIST) } returns null

        val result = synchronizer.sync()

        assertTrue(result.hasPending)
        assertEquals(2, dao.getOperations().size)
        verify { scheduler.schedule() }
        coVerify(exactly = 0) { integration.callAction(any(), any(), any()) }
    }

    @Test
    fun `Given a change the server keeps refusing when syncing then it is dropped after a few tries and the ones after it are sent`() = runTest {
        coEvery { webSocket.sendPing() } returns true
        givenCachedItem("1", "Milk")
        givenCachedItem("2", "Bread")
        repository.setCompleted(LIST, "1", completed = true)
        repository.removeItem(LIST, "2")
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns false
        coEvery { webSocket.getTodos(LIST) } returns serverItems()

        val first = synchronizer.sync()
        val second = synchronizer.sync()
        val third = synchronizer.sync()

        assertTrue(first.hasPending)
        assertEquals(1, first.rejected + second.rejected + third.rejected)
        assertTrue(second.hasPending)
        assertFalse(third.hasPending)
        assertTrue(dao.getOperations().isEmpty())
        coVerify { integration.callAction("todo", "remove_item", mapOf("entity_id" to LIST, "item" to "2")) }
    }

    @Test
    fun `Given a change that failed once while the connection dropped when syncing again then it is sent and not dropped`() = runTest {
        coEvery { webSocket.sendPing() } returns true
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returnsMany listOf(false, true)
        coEvery { webSocket.getTodos(LIST) } returns serverItems()

        synchronizer.sync()
        val result = synchronizer.sync()

        assertFalse(result.hasPending)
        assertEquals(0, result.rejected)
        assertTrue(dao.getOperations().isEmpty())
    }

    @Test
    fun `Given queued changes when syncing then a retry is planned before they are sent`() = runTest {
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        var scheduled = false
        every { scheduler.schedule() } answers { scheduled = true }
        var scheduledWhenSending = false
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } coAnswers {
            scheduledWhenSending = scheduled
            true
        }

        synchronizer.sync()

        assertTrue(scheduledWhenSending)
    }

    @Test
    fun `Given a sync cut short right after the server got a change when it ends then the change left the queue`() = runTest {
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        lateinit var syncJob: Job
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } coAnswers {
            syncJob.cancel()
            true
        }

        syncJob = launch { synchronizer.sync() }
        syncJob.join()

        assertTrue(dao.getOperations().isEmpty())
        assertTrue(dao.getListsNeedingRefresh().any { it.entityId == LIST })
    }

    @Test
    fun `Given nothing is waiting when deciding about the background work then it is not tried again`() {
        assertFalse(shouldTryAgain(isWorkWaiting = false, hasQueuedChanges = false, runAttemptCount = 0))
    }

    @Test
    fun `Given a queued change when deciding about the background work then it is tried again however often it ran`() {
        assertTrue(shouldTryAgain(isWorkWaiting = true, hasQueuedChanges = true, runAttemptCount = 100))
    }

    @Test
    fun `Given a change that came in after the work looked at what is waiting when deciding then it is tried again`() {
        assertTrue(shouldTryAgain(isWorkWaiting = false, hasQueuedChanges = true, runAttemptCount = 0))
    }

    @Test
    fun `Given the cache of the server is removed after the check when replacing the items then the answer is not kept`() = runTest {
        coEvery { webSocket.getTodos(LIST) } coAnswers {
            dao.serverExists = false
            serverItems(TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS))
        }

        synchronizer.refresh(LIST)

        assertTrue(dao.getItems(SERVER_ID, LIST).isEmpty())
        assertTrue(dao.getLists(SERVER_ID).isEmpty())
    }

    @Test
    fun `Given the server is removed while a list is loaded when refreshing then the answer is not kept`() = runTest {
        coEvery { webSocket.getTodos(LIST) } coAnswers {
            coEvery { serverManager.getServer(SERVER_ID) } returns null
            serverItems(TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS))
        }

        synchronizer.refresh(LIST)

        assertTrue(dao.getItems(SERVER_ID, LIST).isEmpty())
        assertTrue(dao.getLists(SERVER_ID).isEmpty())
    }

    @Test
    fun `Given only a list to load when deciding about the background work then it is tried again up to the limit`() {
        assertTrue(shouldTryAgain(isWorkWaiting = true, hasQueuedChanges = false, runAttemptCount = MAX_REFRESH_ATTEMPTS - 1))
        assertFalse(shouldTryAgain(isWorkWaiting = true, hasQueuedChanges = false, runAttemptCount = MAX_REFRESH_ATTEMPTS))
    }

    @Test
    fun `Given a list the server dropped when its change is refused then the list does not come back`() = runTest {
        coEvery { webSocket.sendPing() } returns true
        dao.addListIfMissing(CachedTodoList(SERVER_ID, "todo.other", "Other"))
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns false

        repeat(3) { synchronizer.sync() }

        assertTrue(dao.getOperations().isEmpty())
        assertFalse(dao.getLists(SERVER_ID).any { it.entityId == LIST })
    }

    @Test
    fun `Given a list the saved lists do not have yet when its change is sent then it is noted to be loaded again`() = runTest {
        dao.addListIfMissing(CachedTodoList(SERVER_ID, "todo.other", "Other"))
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns true

        synchronizer.sync()

        assertTrue(dao.getListsNeedingRefresh().any { it.entityId == LIST })
    }

    @Test
    fun `Given the server is removed while a change is sent when syncing then nothing is noted for it`() = runTest {
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } coAnswers {
            coEvery { serverManager.getServer(SERVER_ID) } returns null
            true
        }

        synchronizer.sync()

        assertTrue(dao.getOperations().isEmpty())
        assertTrue(dao.getLists(SERVER_ID).isEmpty())
    }

    @Test
    fun `Given a list that cannot be loaded when syncing in the background then it is waited for but no change is`() = runTest {
        coEvery { webSocket.getTodos(LIST) } returns null
        dao.addListIfMissing(CachedTodoList(SERVER_ID, LIST, LIST))
        dao.markNeedsRefresh(SERVER_ID, LIST)

        val isWorkWaiting = synchronizer.syncAndRefresh()

        assertTrue(isWorkWaiting)
        assertFalse(synchronizer.hasQueuedChanges())
    }

    @Test
    fun `Given changes sent in the background when the server is reached then the list shows the server items`() = runTest {
        coEvery { webSocket.sendPing() } returns true
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns false
        coEvery { webSocket.getTodos(LIST) } returns serverItems(TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS))

        synchronizer.syncAndRefresh()
        synchronizer.syncAndRefresh()
        val pending = synchronizer.syncAndRefresh()

        assertFalse(pending)
        assertEquals(
            listOf(TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS)),
            repository.getItems(LIST),
        )
    }

    @Test
    fun `Given a connection when adding an item then the server adds it with the trimmed text`() = runTest {
        val added = synchronizer.addItem(LIST, "  Butter ")

        assertTrue(added)
        coVerify { integration.callAction("todo", "add_item", mapOf("entity_id" to LIST, "item" to "Butter")) }
    }

    @Test
    fun `Given the server cannot be reached when adding an item then it is not added and not queued`() = runTest {
        coEvery { integration.callAction(any(), any(), any()) } throws IllegalStateException("offline")

        val added = synchronizer.addItem(LIST, "Butter")

        assertFalse(added)
        assertTrue(dao.getOperations().isEmpty())
    }

    @Test
    fun `Given blank text when adding an item then nothing is sent`() = runTest {
        val added = synchronizer.addItem(LIST, "   ")

        assertFalse(added)
        coVerify(exactly = 0) { integration.callAction(any(), any(), any()) }
    }

    @Test
    fun `Given a list the server does not answer for when its change keeps failing then it is dropped and does not block the next ones`() = runTest {
        givenCachedItem("1", "Milk")
        givenCachedItem("2", "Bread")
        repository.setCompleted(LIST, "1", completed = true)
        repository.removeItem(LIST, "2")
        coEvery { webSocket.sendPing() } returns true
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } throws IllegalStateException("not allowed")
        coEvery { webSocket.getTodos(LIST) } returns null

        repeat(3) { synchronizer.sync() }

        assertTrue(dao.getOperations().isEmpty())
        coVerify { integration.callAction("todo", "remove_item", mapOf("entity_id" to LIST, "item" to "2")) }
    }

    @Test
    fun `Given a change refused in the background when the list is opened then the refusal is in the result once`() = runTest {
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.sendPing() } returns true
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns false
        coEvery { webSocket.getTodos(LIST) } returns serverItems(TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS))
        repeat(3) { synchronizer.syncAndRefresh() }

        val first = synchronizer.refresh(LIST)
        val second = synchronizer.refresh(LIST)

        assertEquals(1, first.rejected)
        assertEquals(0, second.rejected)
    }

    @Test
    fun `Given a change of another list that cannot be sent when refreshing a list then this list is still loaded`() = runTest {
        dao.addItem(
            CachedTodoItem(
                serverId = SERVER_ID,
                entityId = OTHER_LIST,
                uid = "9",
                summary = "Soap",
                status = TodoItem.NEEDS_ACTION_STATUS,
                sortOrder = 0,
            ),
        )
        givenCachedItem("2", "Bread")
        repository.removeItem(LIST, "2")
        repository.setCompleted(OTHER_LIST, "9", completed = true)
        coEvery { webSocket.sendPing() } returns false
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } throws IllegalStateException("offline")
        coEvery { webSocket.getTodos(LIST) } returns serverItems(TodoItem("5", "Butter", TodoItem.NEEDS_ACTION_STATUS))

        val pending = synchronizer.syncAndRefresh()

        assertTrue(pending)
        assertEquals(listOf("5"), repository.getItems(LIST).map { it.uid })
    }

    @Test
    fun `Given a list loaded from the server without items when refreshing then it is known to be loaded`() = runTest {
        coEvery { webSocket.getTodos(LIST) } returns serverItems()

        synchronizer.refresh(LIST)

        assertTrue(repository.hasLoaded(LIST))
    }

    @Test
    fun `Given a change of a server that is gone when syncing then it is dropped`() = runTest {
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { serverManager.getServer(SERVER_ID) } returns null

        val result = synchronizer.sync()

        assertFalse(result.hasPending)
        assertTrue(dao.getOperations().isEmpty())
        coVerify(exactly = 0) { webSocket.updateTodo(any(), any(), any(), any()) }
    }

    @Test
    fun `Given the server has other items when refreshing then the kept items become the ones of the server`() = runTest {
        givenCachedItem("1", "Milk")
        coEvery { webSocket.getTodos(LIST) } returns serverItems(
            TodoItem("2", "Bread", TodoItem.NEEDS_ACTION_STATUS),
            TodoItem("3", "Eggs", TodoItem.COMPLETED_STATUS),
        )

        val result = synchronizer.refresh(LIST)

        assertFalse(result.isOffline)
        assertEquals(listOf("Bread", "Eggs"), repository.observeItems(LIST).first().map { it.summary })
    }

    @Test
    fun `Given the server cannot be reached when refreshing then the kept items stay`() = runTest {
        givenCachedItem("1", "Milk")
        coEvery { webSocket.getTodos(LIST) } returns null

        val result = synchronizer.refresh(LIST)

        assertTrue(result.isOffline)
        assertEquals(listOf("Milk"), repository.getItems(LIST).map { it.summary })
    }

    @Test
    fun `Given a change waiting offline when refreshing then it stays on screen`() = runTest {
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.getTodos(LIST) } returns null

        val result = synchronizer.refresh(LIST)

        assertTrue(result.isOffline)
        assertEquals(listOf(TodoItem.COMPLETED_STATUS), repository.getItems(LIST).map { it.status })
    }

    @Test
    fun `Given a change made offline when the server comes back then refreshing sends it and shows the server items`() = runTest {
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns true
        coEvery { webSocket.getTodos(LIST) } returns serverItems(
            TodoItem("1", "Milk", TodoItem.COMPLETED_STATUS),
            TodoItem("9", "Eggs", TodoItem.NEEDS_ACTION_STATUS),
        )

        val result = synchronizer.refresh(LIST)

        assertFalse(result.isOffline)
        assertEquals(listOf("1", "9"), repository.getItems(LIST).map { it.uid })
        assertEquals(0, repository.observePendingCount(LIST).first())
    }

    @Test
    fun `Given two refreshes of a list when the older answers last then its items are not kept`() = runTest {
        val slowAnswer = CompletableDeferred<GetTodosResponse?>()
        var calls = 0
        coEvery { webSocket.getTodos(LIST) } coAnswers {
            if (calls++ == 0) slowAnswer.await() else serverItems(TodoItem("2", "Bread", TodoItem.NEEDS_ACTION_STATUS))
        }

        val older = async { synchronizer.refresh(LIST) }
        runCurrent()
        synchronizer.refresh(LIST)
        slowAnswer.complete(serverItems(TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS)))
        older.await()

        assertEquals(listOf("Bread"), repository.getItems(LIST).map { it.summary })
    }

    private companion object {
        const val SERVER_ID = 1
        const val LIST = "todo.shopping"
        const val OTHER_LIST = "todo.other"
    }
}

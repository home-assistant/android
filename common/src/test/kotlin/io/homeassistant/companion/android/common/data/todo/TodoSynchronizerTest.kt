package io.homeassistant.companion.android.common.data.todo

import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoResponse
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.wear.CachedTodoItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
    private val repository = TodoRepository(serverManager, dao)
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
        repository.addItem(LIST, "Butter")
        repository.setCompleted(LIST, "1", completed = true)
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns true

        val result = synchronizer.sync()

        assertFalse(result.hasPending)
        assertTrue(dao.getOperations().isEmpty())
        coVerifyOrder {
            integration.callAction("todo", "add_item", mapOf("entity_id" to LIST, "item" to "Butter"))
            webSocket.updateTodo(LIST, "1", null, TodoItem.COMPLETED_STATUS)
        }
    }

    @Test
    fun `Given the server cannot be reached when syncing then the changes stay queued and a retry is planned`() = runTest {
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        repository.addItem(LIST, "Butter")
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
        givenCachedItem("1", "Milk")
        repository.setCompleted(LIST, "1", completed = true)
        repository.addItem(LIST, "Butter")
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
        coVerify { integration.callAction("todo", "add_item", mapOf("entity_id" to LIST, "item" to "Butter")) }
    }

    @Test
    fun `Given a change that failed once while the connection dropped when syncing again then it is sent and not dropped`() = runTest {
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
    fun `Given changes sent in the background when the server is reached then the list shows the server items`() = runTest {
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
    fun `Given an item added and ticked offline when syncing then the server knows it by its text`() = runTest {
        repository.addItem(LIST, "Butter")
        repository.setCompleted(LIST, checkNotNull(repository.getItems(LIST).single().uid), completed = true)
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns true

        synchronizer.sync()

        coVerifyOrder {
            integration.callAction("todo", "add_item", mapOf("entity_id" to LIST, "item" to "Butter"))
            webSocket.updateTodo(LIST, "Butter", null, TodoItem.COMPLETED_STATUS)
        }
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
        repository.addItem(LIST, "Butter")
        coEvery { webSocket.getTodos(LIST) } returns null

        val result = synchronizer.refresh(LIST)

        assertTrue(result.isOffline)
        assertEquals(listOf("Milk", "Butter"), repository.getItems(LIST).map { it.summary })
    }

    @Test
    fun `Given a change made offline when the server comes back then refreshing sends it and shows the server items`() = runTest {
        givenCachedItem("1", "Milk")
        repository.addItem(LIST, "Butter")
        coEvery { webSocket.getTodos(LIST) } returns serverItems(
            TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS),
            TodoItem("9", "Butter", TodoItem.NEEDS_ACTION_STATUS),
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
    }
}

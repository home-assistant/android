package io.homeassistant.companion.android.common.data.todo

import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.wear.CachedTodoItem
import io.homeassistant.companion.android.database.wear.PendingTodoOperation
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TodoRepositoryTest {

    private val dao = FakeTodoCacheDao()
    private val server: Server = mockk { coEvery { id } returns SERVER_ID }
    private val serverManager: ServerManager = mockk {
        coEvery { getServer() } returns server
        every { serversFlow } returns flowOf(listOf(server))
    }
    private val scheduler: TodoSyncScheduler = mockk(relaxed = true)
    private val repository = TodoRepository(serverManager, dao, scheduler)

    private suspend fun givenCachedItems(vararg items: CachedTodoItem) {
        dao.addItems(items.toList())
    }

    private fun cachedItem(
        uid: String?,
        summary: String,
        status: String = TodoItem.NEEDS_ACTION_STATUS,
        order: Int = 0,
    ) = CachedTodoItem(
        serverId = SERVER_ID,
        entityId = LIST,
        uid = uid,
        summary = summary,
        status = status,
        sortOrder = order,
    )

    @Test
    fun `Given kept lists when saving the lists of the server then only these are kept`() = runTest {
        repository.saveLists(mapOf("todo.a" to "Alpha", "todo.b" to "Bravo"))

        repository.saveLists(mapOf("todo.b" to "Bravo", "todo.c" to "Charlie"))

        assertEquals(listOf("Bravo", "Charlie"), repository.observeLists().first().map { it.name })
        assertEquals("Charlie", repository.listName("todo.c"))
    }

    @Test
    fun `Given a list the server drops when saving the lists then its items are forgotten but its queued changes stay`() = runTest {
        repository.saveLists(mapOf(LIST to "Groceries", "todo.other" to "Other"))
        givenCachedItems(cachedItem("1", "Milk"))
        repository.setCompleted(LIST, "1", completed = true)

        repository.saveLists(mapOf("todo.other" to "Other"))

        assertTrue(repository.getItems(LIST).isEmpty())
        assertEquals(1, repository.observePendingCount(LIST).first())
    }

    @Test
    fun `Given kept lists and items when the server gives no lists at all then both are cleared`() = runTest {
        repository.saveLists(mapOf(LIST to "Groceries"))
        givenCachedItems(cachedItem("1", "Milk"))

        repository.saveLists(emptyMap())

        assertTrue(repository.getItems(LIST).isEmpty())
        assertEquals(null, repository.listName(LIST))
        assertTrue(repository.observeLists().first().isEmpty())
    }

    @Test
    fun `Given a change made offline when the server gives no lists at all then the change stays queued`() = runTest {
        repository.saveLists(mapOf(LIST to "Groceries"))
        givenCachedItems(cachedItem("1", "Milk"))
        repository.setCompleted(LIST, "1", completed = true)

        repository.saveLists(emptyMap())

        assertEquals(1, repository.observePendingCount(LIST).first())
    }

    @Test
    fun `Given the server was removed when saving its lists then nothing is kept`() = runTest {
        dao.serverExists = false

        repository.saveLists(mapOf(LIST to "Groceries"))

        assertEquals(null, repository.listName(LIST))
    }

    @Test
    fun `Given several ticked items when clearing then a removal of each by its key is queued and no list-wide clear`() = runTest {
        givenCachedItems(
            cachedItem("1", "Milk", status = TodoItem.COMPLETED_STATUS),
            cachedItem("2", "Bread", status = TodoItem.COMPLETED_STATUS, order = 1),
        )

        repository.clearCompleted(LIST)

        assertEquals(listOf("1", "2"), dao.getOperations().map { it.itemKey })
        assertTrue(dao.getOperations().all { it.type == PendingTodoOperation.TYPE_REMOVE })
    }

    @Test
    fun `Given no server when observing a list then there are no items`() = runTest {
        coEvery { serverManager.getServer() } returns null

        assertTrue(repository.observeItems(LIST).first().isEmpty())
    }

    @Test
    fun `Given an open item when ticking it then it shows ticked and one change is queued`() = runTest {
        givenCachedItems(cachedItem("1", "Milk"))

        repository.setCompleted(LIST, "1", completed = true)

        assertEquals(listOf(TodoItem("1", "Milk", TodoItem.COMPLETED_STATUS)), repository.observeItems(LIST).first())
        assertEquals(1, repository.observePendingCount(LIST).first())
    }

    @Test
    fun `Given planning the sending fails when ticking an item then the change is still saved`() = runTest {
        givenCachedItems(cachedItem("1", "Milk"))
        coEvery { scheduler.scheduleForChange() } throws IllegalStateException("WorkManager is not there")

        repository.setCompleted(LIST, "1", completed = true)

        assertEquals(1, repository.observePendingCount(LIST).first())
    }

    @Test
    fun `Given an open item when ticking it then the sending is planned for the change`() = runTest {
        givenCachedItems(cachedItem("1", "Milk"))

        repository.setCompleted(LIST, "1", completed = true)

        coVerify { scheduler.scheduleForChange() }
    }

    @Test
    fun `Given an item ticked, cleared and ticked again offline when looking at the queue then every change is kept in order`() = runTest {
        givenCachedItems(cachedItem("1", "Milk"))

        repository.setCompleted(LIST, "1", completed = true)
        repository.clearCompleted(LIST)
        repository.setCompleted(LIST, "1", completed = false)

        assertEquals(
            listOf(
                PendingTodoOperation.TYPE_SET_STATUS,
                PendingTodoOperation.TYPE_REMOVE,
                PendingTodoOperation.TYPE_SET_STATUS,
            ),
            dao.getOperations().map { it.type },
        )
    }

    @Test
    fun `Given a list never loaded when saving the lists then it is not known to have its items`() = runTest {
        repository.saveLists(mapOf(LIST to "Shopping"))

        assertFalse(repository.hasLoaded(LIST))
    }

    @Test
    fun `Given a list whose items were loaded when saving the lists again then it is still known to have them`() = runTest {
        repository.saveLists(mapOf(LIST to "Shopping"))
        dao.markItemsSynced(SERVER_ID, LIST)

        repository.saveLists(mapOf(LIST to "Shopping list"))

        assertTrue(repository.hasLoaded(LIST))
        assertTrue(repository.observeHasLoaded(LIST).first())
    }

    @Test
    fun `Given an item the server has when removing it then it hides and its removal is queued`() = runTest {
        givenCachedItems(cachedItem("1", "Milk"), cachedItem("2", "Bread", order = 1))

        repository.removeItem(LIST, "1")

        assertEquals(listOf("Bread"), repository.getItems(LIST).map { it.summary })
        val operation = dao.getOperations().single()
        assertEquals(PendingTodoOperation.TYPE_REMOVE, operation.type)
        assertEquals("1", operation.itemKey)
    }

    @Test
    fun `Given ticked items when clearing the completed ones then they hide and a removal of each is queued`() = runTest {
        givenCachedItems(
            cachedItem("1", "Milk"),
            cachedItem("3", "Eggs", status = TodoItem.COMPLETED_STATUS, order = 1),
        )

        repository.clearCompleted(LIST)

        assertEquals(listOf("Milk"), repository.getItems(LIST).map { it.summary })
        val removal = dao.getOperations().single()
        assertEquals(PendingTodoOperation.TYPE_REMOVE, removal.type)
        assertEquals("3", removal.itemKey)
    }

    private companion object {
        const val SERVER_ID = 1
        const val LIST = "todo.shopping"
    }
}

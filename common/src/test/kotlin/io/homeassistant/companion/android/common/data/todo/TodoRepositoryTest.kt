package io.homeassistant.companion.android.common.data.todo

import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.wear.CachedTodoItem
import io.homeassistant.companion.android.database.wear.PendingTodoOperation
import io.mockk.coEvery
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
    private val repository = TodoRepository(serverManager, dao)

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
    fun `Given an item ticked, cleared and ticked again offline when looking at the queue then every change is kept in order`() = runTest {
        givenCachedItems(cachedItem("1", "Milk"))

        repository.setCompleted(LIST, "1", completed = true)
        repository.clearCompleted(LIST)
        repository.setCompleted(LIST, "1", completed = false)

        assertEquals(
            listOf(
                PendingTodoOperation.TYPE_SET_STATUS,
                PendingTodoOperation.TYPE_CLEAR_COMPLETED,
                PendingTodoOperation.TYPE_SET_STATUS,
            ),
            dao.getOperations().map { it.type },
        )
    }

    @Test
    fun `Given an item added offline when adding the same text again then both show with their own key`() = runTest {
        repository.addItem(LIST, "Butter")

        repository.addItem(LIST, "Butter")

        val items = repository.getItems(LIST)
        assertEquals(listOf("Butter", "Butter"), items.map { it.summary })
        assertEquals(2, items.map { it.uid }.toSet().size)
        assertEquals(2, dao.getOperations().size)
    }

    @Test
    fun `Given two items with the same text added offline when ticking one then only that one changes`() = runTest {
        repository.addItem(LIST, "Butter")
        repository.addItem(LIST, "Butter")
        val second = repository.getItems(LIST).last()

        repository.setCompleted(LIST, checkNotNull(second.uid), completed = true)

        assertEquals(
            listOf(TodoItem.NEEDS_ACTION_STATUS, TodoItem.COMPLETED_STATUS),
            repository.getItems(LIST).map { it.status },
        )
        assertEquals("Butter", dao.getOperations().last().itemSummary)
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
    fun `Given a list when adding an item then it shows at the end and its addition is queued`() = runTest {
        givenCachedItems(cachedItem("1", "Milk", order = 0), cachedItem("2", "Bread", order = 1))

        repository.addItem(LIST, "  Butter ")

        assertEquals(listOf("Milk", "Bread", "Butter"), repository.observeItems(LIST).first().map { it.summary })
        val operation = dao.getOperations().single()
        assertEquals(PendingTodoOperation.TYPE_ADD, operation.type)
        assertEquals("Butter", operation.itemSummary)
        assertEquals(repository.getItems(LIST).last().uid, operation.itemKey)
    }

    @Test
    fun `Given blank text when adding an item then nothing is added or queued`() = runTest {
        repository.addItem(LIST, "   ")

        assertTrue(repository.getItems(LIST).isEmpty())
        assertTrue(dao.getOperations().isEmpty())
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
    fun `Given an item added offline when removing it before it was sent then its removal is queued after its addition`() = runTest {
        repository.addItem(LIST, "Butter")

        repository.removeItem(LIST, checkNotNull(repository.getItems(LIST).single().uid))

        assertTrue(repository.getItems(LIST).isEmpty())
        assertEquals(
            listOf(PendingTodoOperation.TYPE_ADD, PendingTodoOperation.TYPE_REMOVE),
            dao.getOperations().map { it.type },
        )
    }

    @Test
    fun `Given ticked items when clearing the completed ones then they hide and one removal is queued`() = runTest {
        givenCachedItems(
            cachedItem("1", "Milk"),
            cachedItem("3", "Eggs", status = TodoItem.COMPLETED_STATUS, order = 1),
        )

        repository.clearCompleted(LIST)

        assertEquals(listOf("Milk"), repository.getItems(LIST).map { it.summary })
        assertEquals(PendingTodoOperation.TYPE_CLEAR_COMPLETED, dao.getOperations().single().type)
    }

    private companion object {
        const val SERVER_ID = 1
        const val LIST = "todo.shopping"
    }
}

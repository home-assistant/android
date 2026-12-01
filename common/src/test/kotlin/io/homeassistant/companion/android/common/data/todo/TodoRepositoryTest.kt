package io.homeassistant.companion.android.common.data.todo

import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.wear.CachedTodoItem
import io.homeassistant.companion.android.database.wear.PendingTodoOperation
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TodoRepositoryTest {

    private val dao = FakeTodoCacheDao()
    private val server: Server = mockk { coEvery { id } returns SERVER_ID }
    private val serverManager: ServerManager = mockk { coEvery { getServer() } returns server }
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
    fun `Given an item ticked and unticked offline when looking at the queue then only the last status is queued`() = runTest {
        givenCachedItems(cachedItem("1", "Milk"))

        repository.setCompleted(LIST, "1", completed = true)
        repository.setCompleted(LIST, "1", completed = false)

        val operations = dao.getOperations()
        assertEquals(1, operations.size)
        assertEquals(TodoItem.NEEDS_ACTION_STATUS, operations.single().value)
    }

    @Test
    fun `Given a list when adding an item then it shows at the end and its addition is queued`() = runTest {
        givenCachedItems(cachedItem("1", "Milk", order = 0), cachedItem("2", "Bread", order = 1))

        repository.addItem(LIST, "  Butter ")

        assertEquals(listOf("Milk", "Bread", "Butter"), repository.observeItems(LIST).first().map { it.summary })
        val operation = dao.getOperations().single()
        assertEquals(PendingTodoOperation.TYPE_ADD, operation.type)
        assertEquals("Butter", operation.itemKey)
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
    fun `Given an item added offline when removing it before it was sent then nothing is queued any more`() = runTest {
        repository.addItem(LIST, "Butter")
        repository.setCompleted(LIST, "Butter", completed = true)

        repository.removeItem(LIST, "Butter")

        assertTrue(repository.getItems(LIST).isEmpty())
        assertTrue(dao.getOperations().isEmpty())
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

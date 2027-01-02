package io.homeassistant.companion.android.common.data.todo

import app.cash.turbine.test
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Bookmark
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

private const val SERVER_ID = 3
private const val LIST_ID = "todo.shopping"

@OptIn(ExperimentalCoroutinesApi::class)
class TodoManagerTest {

    private val webSocketRepository = mockk<WebSocketRepository>()
    private val integrationRepository = mockk<IntegrationRepository>()
    private val serverManager = mockk<ServerManager>().apply {
        coEvery { webSocketRepository(any()) } returns webSocketRepository
        coEvery { integrationRepository(any()) } returns integrationRepository
    }
    private val entitiesForDisplayManager = mockk<EntitiesForDisplayManager>()
    private val manager = TodoManager(serverManager, entitiesForDisplayManager)

    private val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
    private val bread = TodoItem(uid = "2", summary = "Bread", status = TodoItem.COMPLETED_STATUS)

    @Nested
    inner class ObserveLists {

        @Test
        fun `Given the server has to-do lists when observing then emits Loading then the lists with their names`() = runTest {
            givenLists(
                EntityDisplayState.Loading,
                EntityDisplayState.Loaded(listOf(fakeList("todo.shopping", "Shopping"), fakeList("todo.chores", "Chores"))),
            )

            manager.observeLists(SERVER_ID).test {
                assertEquals(TodoListsState.Loading, awaitItem())
                assertEquals(
                    TodoListsState.Loaded(listOf(TodoList("todo.shopping", "Shopping"), TodoList("todo.chores", "Chores"))),
                    awaitItem(),
                )
                awaitComplete()
            }
        }

        @Test
        fun `Given the lists cannot be retrieved when observing then emits Error`() = runTest {
            givenLists(EntityDisplayState.Loading, EntityDisplayState.Error)

            manager.observeLists(SERVER_ID).test {
                assertEquals(TodoListsState.Loading, awaitItem())
                assertEquals(TodoListsState.Error, awaitItem())
                awaitComplete()
            }
        }

        @Test
        fun `Given the same lists are emitted again when observing then they are emitted once`() = runTest {
            val loaded = EntityDisplayState.Loaded(listOf(fakeList("todo.shopping", "Shopping")))
            givenLists(loaded, loaded)

            manager.observeLists(SERVER_ID).test {
                assertEquals(TodoListsState.Loaded(listOf(TodoList("todo.shopping", "Shopping"))), awaitItem())
                awaitComplete()
            }
        }
    }

    @Nested
    inner class ObserveItems {

        @Test
        fun `Given a list when observing then emits Loading then its items once`() = runTest {
            coEvery { webSocketRepository.getTodos(LIST_ID) } returns todos(milk, bread)
            // The server sends the current items when the subscription starts
            givenUpdates(listOf(milk, bread))

            manager.observeItems(SERVER_ID, LIST_ID).test {
                assertEquals(TodoItemsState.Loading, awaitItem())
                assertEquals(TodoItemsState.Loaded(listOf(milk, bread)), awaitItem())
                awaitComplete()
            }
        }

        @Test
        fun `Given items are changed on the server when observing then emits the items after each change`() = runTest {
            val oatMilk = milk.copy(summary = "Oat milk")
            coEvery { webSocketRepository.getTodos(LIST_ID) } returns todos(milk, bread)
            // Neither renaming an item nor removing a completed one changes the number of open items
            givenUpdates(listOf(oatMilk, bread), listOf(oatMilk))

            manager.observeItems(SERVER_ID, LIST_ID).test {
                assertEquals(TodoItemsState.Loading, awaitItem())
                assertEquals(TodoItemsState.Loaded(listOf(milk, bread)), awaitItem())
                assertEquals(TodoItemsState.Loaded(listOf(oatMilk, bread)), awaitItem())
                assertEquals(TodoItemsState.Loaded(listOf(oatMilk)), awaitItem())
                awaitComplete()
            }
        }

        @Test
        fun `Given the server answers without the list when observing then emits Error`() = runTest {
            coEvery { webSocketRepository.getTodos(LIST_ID) } returns null
            givenUpdates()

            manager.observeItems(SERVER_ID, LIST_ID).test {
                assertEquals(TodoItemsState.Loading, awaitItem())
                assertEquals(TodoItemsState.Error, awaitItem())
                awaitComplete()
            }
        }

        @Test
        fun `Given reading the items fails when an update follows then emits Error then the items`() = runTest {
            coEvery { webSocketRepository.getTodos(LIST_ID) } throws IllegalStateException("offline")
            givenUpdates(listOf(milk))

            manager.observeItems(SERVER_ID, LIST_ID).test {
                assertEquals(TodoItemsState.Loading, awaitItem())
                assertEquals(TodoItemsState.Error, awaitItem())
                assertEquals(TodoItemsState.Loaded(listOf(milk)), awaitItem())
                awaitComplete()
            }
        }

        @Test
        fun `Given the server is not known when observing then emits Error`() = runTest {
            coEvery { serverManager.webSocketRepository(SERVER_ID) } throws IllegalStateException("no server")

            manager.observeItems(SERVER_ID, LIST_ID).test {
                assertEquals(TodoItemsState.Loading, awaitItem())
                assertEquals(TodoItemsState.Error, awaitItem())
                awaitComplete()
            }
        }
    }

    @Nested
    inner class SetCompleted {

        @Test
        fun `Given an item with a uid when ticking then sends the completed status for its uid`() = runTest {
            coEvery { webSocketRepository.updateTodo(any(), any(), any(), any()) } returns true

            assertTrue(manager.setCompleted(SERVER_ID, LIST_ID, milk, completed = true))

            coVerify { webSocketRepository.updateTodo(LIST_ID, "1", null, TodoItem.COMPLETED_STATUS) }
        }

        @Test
        fun `Given an item when unticking then sends the needs action status`() = runTest {
            coEvery { webSocketRepository.updateTodo(any(), any(), any(), any()) } returns true

            assertTrue(manager.setCompleted(SERVER_ID, LIST_ID, bread, completed = false))

            coVerify { webSocketRepository.updateTodo(LIST_ID, "2", null, TodoItem.NEEDS_ACTION_STATUS) }
        }

        @Test
        fun `Given an item without uid when ticking then identifies it by its summary`() = runTest {
            coEvery { webSocketRepository.updateTodo(any(), any(), any(), any()) } returns true

            assertTrue(manager.setCompleted(SERVER_ID, LIST_ID, TodoItem(summary = "Eggs"), completed = true))

            coVerify { webSocketRepository.updateTodo(LIST_ID, "Eggs", null, TodoItem.COMPLETED_STATUS) }
        }

        @Test
        fun `Given an item without uid and summary when ticking then returns false without calling the server`() = runTest {
            assertFalse(manager.setCompleted(SERVER_ID, LIST_ID, TodoItem(), completed = true))

            coVerify(exactly = 0) { webSocketRepository.updateTodo(any(), any(), any(), any()) }
        }

        @Test
        fun `Given the server refuses when ticking then returns false`() = runTest {
            coEvery { webSocketRepository.updateTodo(any(), any(), any(), any()) } returns false

            assertFalse(manager.setCompleted(SERVER_ID, LIST_ID, milk, completed = true))
        }

        @Test
        fun `Given the server cannot be reached when ticking then returns false instead of throwing`() = runTest {
            coEvery { webSocketRepository.updateTodo(any(), any(), any(), any()) } throws IllegalStateException("offline")

            assertFalse(manager.setCompleted(SERVER_ID, LIST_ID, milk, completed = true))
        }

        @Test
        fun `Given a change that is still being sent when another is made then it is sent after the first`() = runTest {
            val firstGate = CompletableDeferred<Unit>()
            coEvery { webSocketRepository.updateTodo(LIST_ID, "1", null, TodoItem.COMPLETED_STATUS) } coAnswers {
                firstGate.await()
                true
            }
            coEvery { webSocketRepository.updateTodo(LIST_ID, "1", null, TodoItem.NEEDS_ACTION_STATUS) } returns true

            launch { manager.setCompleted(SERVER_ID, LIST_ID, milk, completed = true) }
            launch { manager.setCompleted(SERVER_ID, LIST_ID, milk, completed = false) }
            advanceUntilIdle()

            // The untick waits for the tick, which is still on its way to the server
            coVerify(exactly = 1) { webSocketRepository.updateTodo(any(), any(), any(), any()) }

            firstGate.complete(Unit)
            advanceUntilIdle()

            coVerifyOrder {
                webSocketRepository.updateTodo(LIST_ID, "1", null, TodoItem.COMPLETED_STATUS)
                webSocketRepository.updateTodo(LIST_ID, "1", null, TodoItem.NEEDS_ACTION_STATUS)
            }
        }
    }

    @Nested
    inner class OtherChanges {

        @Test
        fun `Given a summary with spaces when adding an item then sends it trimmed`() = runTest {
            coEvery { integrationRepository.callAction(any(), any(), any()) } returns Unit

            assertTrue(manager.addItem(SERVER_ID, LIST_ID, "  Eggs "))

            coVerify {
                integrationRepository.callAction("todo", "add_item", mapOf("entity_id" to LIST_ID, "item" to "Eggs"))
            }
        }

        @Test
        fun `Given a blank summary when adding an item then returns false without calling the server`() = runTest {
            assertFalse(manager.addItem(SERVER_ID, LIST_ID, "   "))

            coVerify(exactly = 0) { integrationRepository.callAction(any(), any(), any()) }
        }

        @Test
        fun `Given an item when removing it then sends the remove action with its uid`() = runTest {
            coEvery { integrationRepository.callAction(any(), any(), any()) } returns Unit

            assertTrue(manager.removeItem(SERVER_ID, LIST_ID, milk))

            coVerify {
                integrationRepository.callAction("todo", "remove_item", mapOf("entity_id" to LIST_ID, "item" to "1"))
            }
        }

        @Test
        fun `Given an item without uid and summary when removing it then returns false without calling the server`() = runTest {
            assertFalse(manager.removeItem(SERVER_ID, LIST_ID, TodoItem()))

            coVerify(exactly = 0) { integrationRepository.callAction(any(), any(), any()) }
        }

        @Test
        fun `Given a list when clearing the completed items then sends the remove completed action`() = runTest {
            coEvery { integrationRepository.callAction(any(), any(), any()) } returns Unit

            assertTrue(manager.clearCompleted(SERVER_ID, LIST_ID))

            coVerify {
                integrationRepository.callAction("todo", "remove_completed_items", mapOf("entity_id" to LIST_ID))
            }
        }

        @Test
        fun `Given the server refuses the action when clearing the completed items then returns false`() = runTest {
            coEvery { integrationRepository.callAction(any(), any(), any()) } throws IllegalStateException("refused")

            assertFalse(manager.clearCompleted(SERVER_ID, LIST_ID))
        }
    }

    private fun fakeList(entityId: String, name: String) = EntityDisplayWithContext(
        EntityDisplayWithoutContext(entityId = entityId, name = name, icon = Mdi.Bookmark),
    )

    private fun todos(vararg items: TodoItem) = GetTodosResponse(mapOf(LIST_ID to GetTodosResponse.TodoResponse(items.toList())))

    /** The to-do lists of the server, which then stops sending updates. */
    private fun givenLists(vararg states: EntityDisplayState<EntityDisplayWithContext>) {
        every { entitiesForDisplayManager.observeInContext(SERVER_ID, any<EntityFilter>()) } returns states.asFlow()
    }

    /** The items the subscription of the list sends, after which it ends. */
    private fun givenUpdates(vararg updates: List<TodoItem>) {
        every { webSocketRepository.getTodoUpdates(LIST_ID) } returns
            updates.map { GetTodosResponse.TodoResponse(it) }.asFlow()
    }
}

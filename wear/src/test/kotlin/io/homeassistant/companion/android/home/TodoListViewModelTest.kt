package io.homeassistant.companion.android.home

import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.prefs.WearPrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoResponse
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class TodoListViewModelTest {

    private val webSocket: WebSocketRepository = mockk(relaxed = true)
    private val integration: IntegrationRepository = mockk(relaxed = true)
    private val serverManager: ServerManager = mockk {
        coEvery { webSocketRepository() } returns webSocket
        coEvery { integrationRepository() } returns integration
    }
    private val entitiesForDisplayManager: EntitiesForDisplayManager = mockk()

    private val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
    private val bread = TodoItem(uid = "2", summary = "Bread", status = TodoItem.NEEDS_ACTION_STATUS)
    private val eggs = TodoItem(uid = "3", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)

    private val wearPrefsRepository: WearPrefsRepository = mockk {
        coEvery { getWearHapticFeedback() } returns true
    }

    private fun createViewModel() = TodoListViewModel(serverManager, entitiesForDisplayManager, wearPrefsRepository)

    private fun serverItems(list: String, vararg items: TodoItem) = GetTodosResponse(mapOf(list to TodoResponse(items.toList())))

    private fun fakeList(entityId: String, name: String) = EntityDisplayWithContext(EntityDisplayWithoutContext(entityId = entityId, name = name, icon = mockk()))

    private fun givenServerListsStates(vararg states: EntityDisplayState<EntityDisplayWithContext>) {
        every {
            entitiesForDisplayManager.observeInContext(ServerManager.SERVER_ID_ACTIVE, any<EntityFilter>())
        } returnsMany states.map { state ->
            flow {
                emit(state)
                awaitCancellation()
            }
        }
    }

    @Test
    fun `Given items on the server when opening a list then they show`() = runTest {
        coEvery { webSocket.getTodos("todo.shopping") } returns serverItems("todo.shopping", milk, eggs)
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("todo.shopping", state.entityId)
        assertEquals(listOf(milk, eggs), state.items)
        assertFalse(state.isLoading)
        assertFalse(state.hasLoadError)
    }

    @Test
    fun `Given the server does not answer when opening a list then a load error shows`() = runTest {
        coEvery { webSocket.getTodos("todo.shopping") } returns null
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasLoadError)
    }

    @Test
    fun `Given a list that was loaded when the server fails to answer again then its items stay with an error`() = runTest {
        coEvery { webSocket.getTodos("todo.shopping") } returnsMany listOf(serverItems("todo.shopping", milk), null)
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf(milk), state.items)
        assertTrue(state.hasLoadError)
    }

    @Test
    fun `Given two loads when the older answers last then its answer is ignored`() = runTest {
        val olderAnswer = CompletableDeferred<GetTodosResponse?>()
        var calls = 0
        coEvery { webSocket.getTodos("todo.shopping") } coAnswers {
            if (calls++ == 0) olderAnswer.await() else serverItems("todo.shopping", bread)
        }
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        runCurrent()
        viewModel.load("todo.shopping")
        runCurrent()
        olderAnswer.complete(serverItems("todo.shopping", milk))
        advanceUntilIdle()

        assertEquals(listOf(bread), viewModel.uiState.value.items)
    }

    @Test
    fun `Given another list when opening it then the state is the one of that list`() = runTest {
        coEvery { webSocket.getTodos(any()) } returns null
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()
        viewModel.load("todo.chores")

        assertEquals("todo.chores", viewModel.uiState.value.entityId)
        assertTrue(viewModel.uiState.value.items.isEmpty())
    }

    @Test
    fun `Given an item when ticking it then the server completes it and the list is loaded again`() = runTest {
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns true
        coEvery { webSocket.getTodos("todo.shopping") } returns serverItems("todo.shopping", milk)
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        advanceUntilIdle()

        coVerify { webSocket.updateTodo("todo.shopping", "1", null, TodoItem.COMPLETED_STATUS) }
        coVerify(exactly = 2) { webSocket.getTodos("todo.shopping") }
        assertFalse(viewModel.uiState.value.hasActionError)
    }

    @Test
    fun `Given an item without uid when ticking it then its summary identifies it`() = runTest {
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns true
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")

        viewModel.setCompleted("todo.shopping", TodoItem(uid = null, summary = "Butter", status = null), true)
        advanceUntilIdle()

        coVerify { webSocket.updateTodo("todo.shopping", "Butter", null, TodoItem.COMPLETED_STATUS) }
    }

    @Test
    fun `Given the server refuses to complete an item when ticking it then an action error shows`() = runTest {
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns false
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasActionError)
    }

    @Test
    fun `Given a slow server when ticking an item then it shows completed before the server answers`() = runTest {
        val answer = CompletableDeferred<Boolean>()
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } coAnswers { answer.await() }
        coEvery { webSocket.getTodos("todo.shopping") } returns serverItems("todo.shopping", milk, bread)
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        runCurrent()

        assertEquals(
            listOf(milk.copy(status = TodoItem.COMPLETED_STATUS), bread),
            viewModel.uiState.value.items,
        )
        answer.complete(true)
        advanceUntilIdle()
    }

    @Test
    fun `Given the server refuses to complete an item when ticking it then it shows open again`() = runTest {
        coEvery { webSocket.updateTodo(any(), any(), any(), any()) } returns false
        coEvery { webSocket.getTodos("todo.shopping") } returns serverItems("todo.shopping", milk)
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        advanceUntilIdle()

        assertEquals(listOf(milk), viewModel.uiState.value.items)
    }

    @Test
    fun `Given haptic feedback is on in the settings when observing then it is enabled`() = runTest {
        givenServerListsStates(EntityDisplayState.Loading)
        val viewModel = createViewModel()

        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()

        assertTrue(viewModel.isHapticEnabled.value)
    }

    @Test
    fun `Given haptic feedback changed while stopped when observing again then the new setting is used`() = runTest {
        coEvery { wearPrefsRepository.getWearHapticFeedback() } returnsMany listOf(true, false)
        givenServerListsStates(EntityDisplayState.Loading, EntityDisplayState.Loading)
        val viewModel = createViewModel()
        val firstObserver = backgroundScope.launch { viewModel.observeLists() }
        runCurrent()
        assertTrue(viewModel.isHapticEnabled.value)

        firstObserver.cancel()
        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()

        assertFalse(viewModel.isHapticEnabled.value)
    }

    @Test
    fun `Given lists were loaded when the updates stop then they stay with an error`() = runTest {
        every {
            entitiesForDisplayManager.observeInContext(ServerManager.SERVER_ID_ACTIVE, any<EntityFilter>())
        } returns flowOf(EntityDisplayState.Loaded(listOf(fakeList("todo.a", "Home"))))
        val viewModel = createViewModel()

        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()

        assertEquals(listOf("Home"), viewModel.lists.value.map { it.name })
        assertEquals(TodoListViewModel.ListsStatus.Error, viewModel.listsStatus.value)
    }

    @Test
    fun `Given a list when adding, removing and clearing then the server is asked to`() = runTest {
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")

        viewModel.addItem("todo.shopping", " Butter ")
        viewModel.removeItem("todo.shopping", bread)
        viewModel.clearCompleted("todo.shopping")
        advanceUntilIdle()

        coVerify { integration.callAction("todo", "add_item", mapOf("entity_id" to "todo.shopping", "item" to "Butter")) }
        coVerify { integration.callAction("todo", "remove_item", mapOf("entity_id" to "todo.shopping", "item" to "2")) }
        coVerify { integration.callAction("todo", "remove_completed_items", mapOf("entity_id" to "todo.shopping")) }
    }

    @Test
    fun `Given the server fails to add the item when adding then an action error shows`() = runTest {
        coEvery { integration.callAction(any(), any(), any()) } throws IllegalStateException("offline")
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.addItem("todo.shopping", "Butter")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasActionError)
    }

    @Test
    fun `Given blank text when adding then nothing is sent`() = runTest {
        val viewModel = createViewModel()

        viewModel.addItem("todo.shopping", "  ")
        advanceUntilIdle()

        coVerify(exactly = 0) { integration.callAction(any(), any(), any()) }
    }

    @Test
    fun `Given lists on the server when observing then they show`() = runTest {
        givenServerListsStates(
            EntityDisplayState.Loaded(listOf(fakeList("todo.b", "Zoo"), fakeList("todo.a", "Home"))),
        )
        val viewModel = createViewModel()

        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()

        assertEquals(listOf("Zoo", "Home"), viewModel.lists.value.map { it.name })
        assertEquals(TodoListViewModel.ListsStatus.Loaded, viewModel.listsStatus.value)
    }

    @Test
    fun `Given the server cannot be reached when observing the lists then an error is reported`() = runTest {
        givenServerListsStates(EntityDisplayState.Error)
        val viewModel = createViewModel()

        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()

        assertEquals(TodoListViewModel.ListsStatus.Error, viewModel.listsStatus.value)
    }

    @Test
    fun `Given lists that were loaded when the server cannot be reached later then they stay with an error and can be retried`() = runTest {
        givenServerListsStates(
            EntityDisplayState.Loaded(listOf(fakeList("todo.a", "Home"))),
            EntityDisplayState.Error,
            EntityDisplayState.Loaded(listOf(fakeList("todo.b", "Work"))),
        )
        val viewModel = createViewModel()

        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()
        viewModel.retryLists()
        runCurrent()

        assertEquals(listOf("Home"), viewModel.lists.value.map { it.name })
        assertEquals(TodoListViewModel.ListsStatus.Error, viewModel.listsStatus.value)

        viewModel.retryLists()
        runCurrent()

        assertEquals(listOf("Work"), viewModel.lists.value.map { it.name })
        assertEquals(TodoListViewModel.ListsStatus.Loaded, viewModel.listsStatus.value)
    }

    @Test
    fun `Given the server cannot be reached when retrying the lists then they are loaded`() = runTest {
        givenServerListsStates(EntityDisplayState.Error, EntityDisplayState.Loaded(listOf(fakeList("todo.a", "Home"))))
        val viewModel = createViewModel()

        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()
        viewModel.retryLists()
        runCurrent()

        assertEquals(listOf("Home"), viewModel.lists.value.map { it.name })
        assertEquals(TodoListViewModel.ListsStatus.Loaded, viewModel.listsStatus.value)
    }

    @Test
    fun `Given a list when opening it then it is loading until the server answers`() = runTest {
        val answer = CompletableDeferred<GetTodosResponse?>()
        coEvery { webSocket.getTodos("todo.shopping") } coAnswers { answer.await() }
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        runCurrent()

        assertTrue(viewModel.uiState.value.isLoading)
        assertFalse(viewModel.uiState.value.hasLoadError)

        answer.complete(serverItems("todo.shopping", milk))
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(listOf(milk), viewModel.uiState.value.items)
    }

    @Test
    fun `Given an empty list that failed to load when retrying then it shows loading again`() = runTest {
        val retryAnswer = CompletableDeferred<GetTodosResponse?>()
        var calls = 0
        coEvery { webSocket.getTodos("todo.shopping") } coAnswers {
            if (calls++ == 0) null else retryAnswer.await()
        }
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.hasLoadError)

        viewModel.load("todo.shopping")
        runCurrent()

        assertTrue(viewModel.uiState.value.isLoading)
        assertFalse(viewModel.uiState.value.hasLoadError)

        retryAnswer.complete(serverItems("todo.shopping", milk))
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(listOf(milk), viewModel.uiState.value.items)
    }

    @Test
    fun `Given two items ticked rapidly when the first reload finishes before the second update then the second item stays completed`() = runTest {
        val milkCompleted = milk.copy(status = TodoItem.COMPLETED_STATUS)
        val breadCompleted = bread.copy(status = TodoItem.COMPLETED_STATUS)
        val secondUpdate = CompletableDeferred<Boolean>()
        coEvery { webSocket.updateTodo("todo.shopping", "1", null, TodoItem.COMPLETED_STATUS) } returns true
        coEvery {
            webSocket.updateTodo("todo.shopping", "2", null, TodoItem.COMPLETED_STATUS)
        } coAnswers { secondUpdate.await() }
        coEvery { webSocket.getTodos("todo.shopping") } returnsMany listOf(
            serverItems("todo.shopping", milk, bread),
            serverItems("todo.shopping", milkCompleted, bread),
            serverItems("todo.shopping", milkCompleted, breadCompleted),
        )
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        viewModel.setCompleted("todo.shopping", bread, completed = true)
        runCurrent()

        assertEquals(listOf(milkCompleted, breadCompleted), viewModel.uiState.value.items)

        secondUpdate.complete(true)
        advanceUntilIdle()

        assertEquals(listOf(milkCompleted, breadCompleted), viewModel.uiState.value.items)
        assertFalse(viewModel.uiState.value.hasActionError)
    }

    @Test
    fun `Given an item ticked and unticked before the first update finishes then updates run in order and it stays open`() = runTest {
        val sentStatuses = mutableListOf<String?>()
        val firstUpdate = CompletableDeferred<Boolean>()
        coEvery { webSocket.updateTodo("todo.shopping", "1", null, any()) } coAnswers {
            val status = arg<String?>(3)
            sentStatuses.add(status)
            if (sentStatuses.size == 1) firstUpdate.await() else true
        }
        coEvery { webSocket.getTodos("todo.shopping") } returns serverItems("todo.shopping", milk)
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        viewModel.setCompleted("todo.shopping", milk, completed = false)
        runCurrent()

        assertEquals(listOf(TodoItem.COMPLETED_STATUS), sentStatuses)
        assertEquals(listOf(milk), viewModel.uiState.value.items)

        firstUpdate.complete(true)
        advanceUntilIdle()

        assertEquals(listOf(TodoItem.COMPLETED_STATUS, TodoItem.NEEDS_ACTION_STATUS), sentStatuses)
        assertEquals(listOf(milk), viewModel.uiState.value.items)
    }

    @Test
    fun `Given two items ticked rapidly when the first update is refused then only the first item reverts while the second stays completed`() = runTest {
        val breadCompleted = bread.copy(status = TodoItem.COMPLETED_STATUS)
        val secondUpdate = CompletableDeferred<Boolean>()
        coEvery { webSocket.updateTodo("todo.shopping", "1", null, TodoItem.COMPLETED_STATUS) } returns false
        coEvery {
            webSocket.updateTodo("todo.shopping", "2", null, TodoItem.COMPLETED_STATUS)
        } coAnswers { secondUpdate.await() }
        coEvery { webSocket.getTodos("todo.shopping") } returnsMany listOf(
            serverItems("todo.shopping", milk, bread),
            serverItems("todo.shopping", milk, bread),
            serverItems("todo.shopping", milk, breadCompleted),
        )
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        viewModel.setCompleted("todo.shopping", bread, completed = true)
        runCurrent()

        assertTrue(viewModel.uiState.value.hasActionError)
        assertEquals(listOf(milk, breadCompleted), viewModel.uiState.value.items)

        secondUpdate.complete(true)
        advanceUntilIdle()

        assertEquals(listOf(milk, breadCompleted), viewModel.uiState.value.items)
        assertTrue(viewModel.uiState.value.hasActionError)

        viewModel.load("todo.shopping")
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.hasActionError)
    }

    @Test
    fun `Given an item with a due date when ticked optimistically then its due date is preserved`() = runTest {
        val milkWithDue = milk.copy(due = "2026-09-16")
        val pendingUpdate = CompletableDeferred<Boolean>()
        coEvery { webSocket.updateTodo("todo.shopping", "1", null, TodoItem.COMPLETED_STATUS) } coAnswers {
            pendingUpdate.await()
        }
        coEvery { webSocket.getTodos("todo.shopping") } returns serverItems("todo.shopping", milkWithDue)
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milkWithDue, completed = true)
        runCurrent()

        assertEquals(
            listOf(milkWithDue.copy(status = TodoItem.COMPLETED_STATUS)),
            viewModel.uiState.value.items,
        )

        pendingUpdate.complete(true)
        advanceUntilIdle()
    }

    @Test
    fun `Given a slow mutation on list A when list B is opened before A finishes then A does not cancel B loading`() = runTest {
        val listAUpdate = CompletableDeferred<Boolean>()
        val listBLoad = CompletableDeferred<GetTodosResponse?>()
        coEvery { webSocket.getTodos("todo.shopping") } returns serverItems("todo.shopping", milk)
        coEvery { webSocket.getTodos("todo.chores") } coAnswers { listBLoad.await() }
        coEvery { webSocket.updateTodo("todo.shopping", "1", null, TodoItem.COMPLETED_STATUS) } coAnswers {
            listAUpdate.await()
        }
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        runCurrent()
        viewModel.load("todo.chores")
        runCurrent()

        assertTrue(viewModel.uiState.value.isLoading)

        listAUpdate.complete(true)
        runCurrent()

        coVerify(exactly = 1) { webSocket.getTodos("todo.shopping") }
        assertTrue(viewModel.uiState.value.isLoading)

        listBLoad.complete(serverItems("todo.chores", bread))
        advanceUntilIdle()

        assertEquals("todo.chores", viewModel.uiState.value.entityId)
        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(listOf(bread), viewModel.uiState.value.items)
    }

    @Test
    fun `Given a refused toggle when refresh also fails then it reverts without undoing newer queued toggles`() = runTest {
        val breadCompleted = bread.copy(status = TodoItem.COMPLETED_STATUS)
        val secondUpdate = CompletableDeferred<Boolean>()
        var shoppingLoads = 0
        coEvery { webSocket.getTodos("todo.shopping") } coAnswers {
            if (shoppingLoads++ == 0) serverItems("todo.shopping", milk, bread) else null
        }
        coEvery { webSocket.updateTodo("todo.shopping", "1", null, TodoItem.COMPLETED_STATUS) } returns false
        coEvery {
            webSocket.updateTodo("todo.shopping", "2", null, TodoItem.COMPLETED_STATUS)
        } coAnswers { secondUpdate.await() }
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        viewModel.setCompleted("todo.shopping", bread, completed = true)
        runCurrent()

        assertEquals(listOf(milk, breadCompleted), viewModel.uiState.value.items)
        assertTrue(viewModel.uiState.value.hasActionError)
        assertTrue(viewModel.uiState.value.hasLoadError)

        secondUpdate.complete(true)
        advanceUntilIdle()

        assertEquals(listOf(milk, breadCompleted), viewModel.uiState.value.items)
        assertTrue(viewModel.uiState.value.hasActionError)
        assertTrue(viewModel.uiState.value.hasLoadError)
    }

    @Test
    fun `Given a refused toggle whose reload is superseded by a newer success then action error stays visible`() = runTest {
        val breadCompleted = bread.copy(status = TodoItem.COMPLETED_STATUS)
        val firstReload = CompletableDeferred<GetTodosResponse?>()
        val secondUpdate = CompletableDeferred<Boolean>()
        var shoppingLoads = 0
        coEvery { webSocket.getTodos("todo.shopping") } coAnswers {
            when (shoppingLoads++) {
                0 -> serverItems("todo.shopping", milk, bread)
                1 -> firstReload.await()
                else -> serverItems("todo.shopping", milk, breadCompleted)
            }
        }
        coEvery { webSocket.updateTodo("todo.shopping", "1", null, TodoItem.COMPLETED_STATUS) } returns false
        coEvery {
            webSocket.updateTodo("todo.shopping", "2", null, TodoItem.COMPLETED_STATUS)
        } coAnswers { secondUpdate.await() }
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        viewModel.setCompleted("todo.shopping", bread, completed = true)
        runCurrent()

        secondUpdate.complete(true)
        runCurrent()

        assertTrue(viewModel.uiState.value.hasActionError)
        assertEquals(listOf(milk, breadCompleted), viewModel.uiState.value.items)

        firstReload.complete(serverItems("todo.shopping", milk, bread))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasActionError)
        assertEquals(listOf(milk, breadCompleted), viewModel.uiState.value.items)
    }

    @Test
    fun `Given an active server when switching servers then retained state is cleared and stale requests are ignored`() = runTest {
        val staleLoad = CompletableDeferred<GetTodosResponse?>()
        val server1WebSocket: WebSocketRepository = mockk(relaxed = true)
        val server2WebSocket: WebSocketRepository = mockk(relaxed = true)
        coEvery { serverManager.webSocketRepository(1) } returns server1WebSocket
        coEvery { serverManager.webSocketRepository(2) } returns server2WebSocket
        coEvery { server1WebSocket.getTodos("todo.shopping") } coAnswers { staleLoad.await() }
        every {
            entitiesForDisplayManager.observeInContext(1, any<EntityFilter>())
        } returns flow {
            emit(EntityDisplayState.Loaded(listOf(fakeList("todo.shopping", "Shopping"))))
            awaitCancellation()
        }
        every {
            entitiesForDisplayManager.observeInContext(2, any<EntityFilter>())
        } returns flow {
            emit(EntityDisplayState.Loaded(listOf(fakeList("todo.work", "Work"))))
            awaitCancellation()
        }
        val viewModel = createViewModel()

        val firstObserver = backgroundScope.launch { viewModel.observeLists(serverId = 1) }
        runCurrent()
        viewModel.load("todo.shopping")
        runCurrent()
        assertEquals(listOf("Shopping"), viewModel.lists.value.map { it.name })

        firstObserver.cancel()
        backgroundScope.launch { viewModel.observeLists(serverId = 2) }
        runCurrent()

        assertEquals(2, viewModel.activeServerId.value)
        assertEquals(listOf("Work"), viewModel.lists.value.map { it.name })
        assertEquals(TodoListViewModel.UiState(), viewModel.uiState.value)

        staleLoad.complete(serverItems("todo.shopping", milk))
        advanceUntilIdle()

        assertEquals(TodoListViewModel.UiState(), viewModel.uiState.value)
    }

    @Test
    fun `Given duplicate UID-less items when toggling one and reload fails then only one item is marked completed`() = runTest {
        val openMilk = TodoItem(uid = null, summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
        val completedMilk = openMilk.copy(status = TodoItem.COMPLETED_STATUS)
        coEvery { webSocket.getTodos("todo.shopping") } returnsMany listOf(
            serverItems("todo.shopping", openMilk, openMilk),
            null,
        )
        coEvery { webSocket.updateTodo("todo.shopping", "Milk", null, TodoItem.COMPLETED_STATUS) } returns true
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", openMilk, completed = true)
        advanceUntilIdle()

        assertEquals(listOf(completedMilk, openMilk), viewModel.uiState.value.items)
        assertFalse(viewModel.uiState.value.hasActionError)
        assertTrue(viewModel.uiState.value.hasLoadError)
    }

    @Test
    fun `Given duplicate UID-less items when ticking another item before save finishes then untouched duplicate stays open`() = runTest {
        val openMilk = TodoItem(uid = null, summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
        val completedMilk = openMilk.copy(status = TodoItem.COMPLETED_STATUS)
        val completedBread = bread.copy(status = TodoItem.COMPLETED_STATUS)
        val firstUpdate = CompletableDeferred<Boolean>()
        coEvery { webSocket.getTodos("todo.shopping") } returns serverItems("todo.shopping", openMilk, openMilk, bread)
        coEvery {
            webSocket.updateTodo("todo.shopping", "Milk", null, TodoItem.COMPLETED_STATUS)
        } coAnswers { firstUpdate.await() }
        coEvery { webSocket.updateTodo("todo.shopping", "2", null, TodoItem.COMPLETED_STATUS) } returns true
        val viewModel = createViewModel()
        viewModel.load("todo.shopping")
        advanceUntilIdle()

        viewModel.setCompleted("todo.shopping", openMilk, completed = true)
        viewModel.setCompleted("todo.shopping", bread, completed = true)
        runCurrent()

        assertEquals(listOf(completedMilk, openMilk, completedBread), viewModel.uiState.value.items)

        firstUpdate.complete(true)
        advanceUntilIdle()
    }
}

package io.homeassistant.companion.android.home

import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.todo.TodoRefreshResult
import io.homeassistant.companion.android.common.data.todo.TodoRepository
import io.homeassistant.companion.android.common.data.todo.TodoSynchronizer
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.wear.CachedTodoList
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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

    private val lists = MutableStateFlow<List<CachedTodoList>>(emptyList())
    private val items = MutableStateFlow<List<TodoItem>>(emptyList())
    private val pendingChanges = MutableStateFlow(0)
    private val hasLoaded = MutableStateFlow(false)
    private val repository: TodoRepository = mockk(relaxed = true) {
        every { observeLists() } returns lists
        every { observeItems(any()) } returns items
        every { observePendingCount(any()) } returns pendingChanges
        every { observeHasLoaded(any()) } returns hasLoaded
    }
    private val synchronizer: TodoSynchronizer = mockk {
        coEvery { refresh(any()) } returns TodoRefreshResult(isOffline = false)
        coEvery { addItem(any(), any()) } returns true
    }
    private val entitiesForDisplayManager: EntitiesForDisplayManager = mockk()

    private val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
    private val bread = TodoItem(uid = "2", summary = "Bread", status = TodoItem.NEEDS_ACTION_STATUS)
    private val eggs = TodoItem(uid = "3", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)

    private fun createViewModel() = TodoListViewModel(repository, synchronizer, entitiesForDisplayManager)

    private fun fakeList(entityId: String, name: String) = EntityDisplayWithContext(EntityDisplayWithoutContext(entityId = entityId, name = name, icon = mockk()))

    private fun givenServerListsStates(vararg states: EntityDisplayState<EntityDisplayWithContext>) {
        every {
            entitiesForDisplayManager.observeInContext(ServerManager.SERVER_ID_ACTIVE, any<EntityFilter>())
        } returnsMany states.map { flowOf(it) }
    }

    @Test
    fun `Given kept items when opening a list then they show and the list is brought up to date`() = runTest {
        items.value = listOf(milk, eggs)
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("todo.shopping", state.entityId)
        assertEquals(listOf(milk, eggs), state.items)
        assertFalse(state.isOffline)
        coVerify { synchronizer.refresh("todo.shopping") }
    }

    @Test
    fun `Given the server cannot be reached and nothing is kept when opening a list then a load error shows`() = runTest {
        coEvery { synchronizer.refresh(any()) } returns TodoRefreshResult(isOffline = true)
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.hasLoadError)
        assertTrue(state.isOffline)
    }

    @Test
    fun `Given the server cannot be reached when opening a list with kept items then they show without an error`() = runTest {
        items.value = listOf(milk)
        coEvery { synchronizer.refresh(any()) } returns TodoRefreshResult(isOffline = true)
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf(milk), state.items)
        assertFalse(state.hasLoadError)
        assertTrue(state.isOffline)
    }

    @Test
    fun `Given an empty list that was loaded before when the server cannot be reached then it is empty and not an error`() = runTest {
        hasLoaded.value = true
        coEvery { synchronizer.refresh(any()) } returns TodoRefreshResult(isOffline = true)
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.hasLoadError)
        assertTrue(state.isOffline)
    }

    @Test
    fun `Given two refreshes when the older answers last then its answer is ignored`() = runTest {
        val olderAnswer = CompletableDeferred<TodoRefreshResult>()
        var calls = 0
        coEvery { synchronizer.refresh(any()) } coAnswers {
            if (calls++ == 0) olderAnswer.await() else TodoRefreshResult(isOffline = false)
        }
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        runCurrent()
        viewModel.load("todo.shopping")
        runCurrent()
        olderAnswer.complete(TodoRefreshResult(isOffline = true, rejected = 1))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isOffline)
        assertFalse(state.hasActionError)
    }

    @Test
    fun `Given changes waiting to be sent when opening a list then their number is in the state`() = runTest {
        pendingChanges.value = 2
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.pendingChanges)
    }

    @Test
    fun `Given the server refuses a change when refreshing then an action error shows`() = runTest {
        coEvery { synchronizer.refresh(any()) } returns TodoRefreshResult(isOffline = false, rejected = 1)
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasActionError)
    }

    @Test
    fun `Given another list when opening it then the state is the one of that list`() = runTest {
        val viewModel = createViewModel()

        viewModel.load("todo.shopping")
        advanceUntilIdle()
        viewModel.load("todo.chores")
        advanceUntilIdle()

        assertEquals("todo.chores", viewModel.uiState.value.entityId)
    }

    @Test
    fun `Given an item when ticking it then the change is made on the device and sent`() = runTest {
        val viewModel = createViewModel()

        viewModel.setCompleted("todo.shopping", milk, completed = true)
        advanceUntilIdle()

        coVerify { repository.setCompleted("todo.shopping", "1", true) }
        coVerify { synchronizer.refresh("todo.shopping") }
    }

    @Test
    fun `Given an item without uid when ticking it then its summary identifies it`() = runTest {
        val viewModel = createViewModel()

        viewModel.setCompleted("todo.shopping", TodoItem(uid = null, summary = "Butter", status = null), true)
        advanceUntilIdle()

        coVerify { repository.setCompleted("todo.shopping", "Butter", true) }
    }

    @Test
    fun `Given a list when adding, removing and clearing then the changes are made on the device`() = runTest {
        val viewModel = createViewModel()

        viewModel.addItem("todo.shopping", "Butter")
        viewModel.removeItem("todo.shopping", bread)
        viewModel.clearCompleted("todo.shopping")
        advanceUntilIdle()

        coVerify { synchronizer.addItem("todo.shopping", "Butter") }
        coVerify { repository.removeItem("todo.shopping", "2") }
        coVerify { repository.clearCompleted("todo.shopping") }
    }

    @Test
    fun `Given the server does not add the item when adding then an action error shows`() = runTest {
        coEvery { synchronizer.addItem(any(), any()) } returns false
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

        coVerify(exactly = 0) { synchronizer.addItem(any(), any()) }
    }

    @Test
    fun `Given lists on the server when observing then they are kept on the device`() = runTest {
        givenServerListsStates(
            EntityDisplayState.Loaded(listOf(fakeList("todo.b", "Zoo"), fakeList("todo.a", "Home"))),
        )
        val viewModel = createViewModel()

        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()

        coVerify { repository.saveLists(mapOf("todo.b" to "Zoo", "todo.a" to "Home")) }
        assertEquals(TodoListViewModel.ListsStatus.Loaded, viewModel.listsStatus.value)
    }

    @Test
    fun `Given the server cannot be reached and no lists are kept when observing then an error is reported`() = runTest {
        givenServerListsStates(EntityDisplayState.Error)
        val viewModel = createViewModel()

        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()

        assertEquals(TodoListViewModel.ListsStatus.Error, viewModel.listsStatus.value)
    }

    @Test
    fun `Given kept lists when the server cannot be reached then they show and no error is reported`() = runTest {
        lists.value = listOf(CachedTodoList(serverId = 1, entityId = "todo.a", name = "Home"))
        givenServerListsStates(EntityDisplayState.Error)
        val viewModel = createViewModel()

        backgroundScope.launch { viewModel.observeLists() }
        runCurrent()

        assertEquals(listOf("Home"), viewModel.lists.value.map { it.name })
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

        coVerify { repository.saveLists(mapOf("todo.a" to "Home")) }
    }
}

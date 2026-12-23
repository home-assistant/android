package io.homeassistant.companion.android.todo

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.prefs.WearPrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.todo.TodoItemsState
import io.homeassistant.companion.android.common.data.todo.TodoList
import io.homeassistant.companion.android.common.data.todo.TodoListsState
import io.homeassistant.companion.android.common.data.todo.TodoManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private const val SERVER_ID = 1
private const val OTHER_SERVER_ID = 2
private const val SHOPPING = "todo.shopping"
private const val CHORES = "todo.chores"

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class TodoListViewModelTest {

    private val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
    private val milkDone = milk.copy(status = TodoItem.COMPLETED_STATUS)
    private val shoppingList = TodoList(SHOPPING, "Shopping")

    // What the server reports, which keeps coming until the observation is cancelled
    private val serverLists = MutableStateFlow<TodoListsState>(TodoListsState.Loaded(listOf(shoppingList)))
    private val serverItems = MutableStateFlow<TodoItemsState>(TodoItemsState.Loaded(listOf(milk)))

    private val serverManager: ServerManager = mockk {
        coEvery { isRegistered() } returns true
        coEvery { getServer() } returns mockk { every { id } returns SERVER_ID }
    }
    private val todoManager: TodoManager = mockk {
        every { observeLists(any()) } returns serverLists
        every { observeItems(any(), any()) } returns serverItems
    }
    private val wearPrefsRepository: WearPrefsRepository = mockk {
        coEvery { getWearHapticFeedback() } returns true
        coEvery { isTodoListKeepScreenOnEnabled() } returns true
        coJustRun { setTodoListKeepScreenOnEnabled(any()) }
    }
    private val clock = FakeClock()

    private fun createViewModel(savedStateHandle: SavedStateHandle = SavedStateHandle()) = TodoListViewModel(savedStateHandle, serverManager, todoManager, wearPrefsRepository, clock)

    private fun givenActiveServer(serverId: Int) {
        coEvery { serverManager.getServer() } returns mockk { every { id } returns serverId }
    }

    @Test
    fun `Given a server when started then its lists and the settings are loaded`() = runTest {
        val viewModel = createViewModel()
        assertEquals(TodoListsUiState(), viewModel.listsState.value)

        viewModel.onStart()
        advanceUntilIdle()

        assertEquals(TodoListsUiState(listOf(shoppingList), TodoLoadStatus.Loaded), viewModel.listsState.value)
        assertTrue(viewModel.isHapticEnabled.value)
        assertTrue(viewModel.isKeepScreenOnEnabled.value)
        verify { todoManager.observeLists(SERVER_ID) }
    }

    @Test
    fun `Given keep screen on when turning it off then it shows and is stored`() = runTest {
        val viewModel = createViewModel()
        viewModel.onStart()
        advanceUntilIdle()

        viewModel.setKeepScreenOnEnabled(false)
        advanceUntilIdle()

        assertFalse(viewModel.isKeepScreenOnEnabled.value)
        coVerify { wearPrefsRepository.setTodoListKeepScreenOnEnabled(false) }
    }

    @Test
    fun `Given no registered server when started then the onboarding opens and nothing is observed`() = runTest {
        coEvery { serverManager.isRegistered() } returns false
        val viewModel = createViewModel()

        viewModel.events.test {
            viewModel.onStart()
            assertEquals(TodoListEvent.OpenOnboarding, awaitItem())
        }
        verify(exactly = 0) { todoManager.observeLists(any()) }
    }

    @Test
    fun `Given lists that were loaded when the server cannot be reached then only an error is left`() = runTest {
        val viewModel = createViewModel()
        viewModel.onStart()
        advanceUntilIdle()

        serverLists.value = TodoListsState.Error
        advanceUntilIdle()

        assertEquals(TodoListsUiState(status = TodoLoadStatus.Error), viewModel.listsState.value)
    }

    @Test
    fun `Given the updates of the lists stopped when retrying then the lists are observed again`() = runTest {
        every { todoManager.observeLists(SERVER_ID) } returnsMany
            listOf(flowOf(TodoListsState.Loaded(listOf(shoppingList))), serverLists)
        val viewModel = createViewModel()
        viewModel.onStart()
        advanceUntilIdle()
        assertEquals(TodoListsUiState(status = TodoLoadStatus.Error), viewModel.listsState.value)

        viewModel.retryLists()
        assertEquals(TodoLoadStatus.Loading, viewModel.listsState.value.status)
        advanceUntilIdle()

        assertEquals(TodoLoadStatus.Loaded, viewModel.listsState.value.status)
    }

    @Test
    fun `Given a list opened before the server is known when started then its items are loaded`() = runTest {
        val viewModel = createViewModel()

        viewModel.openList(SHOPPING)
        advanceUntilIdle()
        assertEquals(TodoListUiState(SHOPPING), viewModel.listState.value)

        viewModel.onStart()
        advanceUntilIdle()

        assertEquals(
            TodoListUiState(SHOPPING, "Shopping", listOf(milk).withUniqueKeys(), TodoLoadStatus.Loaded),
            viewModel.listState.value,
        )
    }

    @Test
    fun `Given an open list when it is renamed on the server then its new name shows`() = runTest {
        val viewModel = createViewModel()
        viewModel.onStart()
        advanceUntilIdle()
        viewModel.openList(SHOPPING)
        assertEquals("Shopping", viewModel.listState.value.name)

        serverLists.value = TodoListsState.Loaded(listOf(shoppingList.copy(name = "Groceries")))
        advanceUntilIdle()

        assertEquals("Groceries", viewModel.listState.value.name)
    }

    @Test
    fun `Given an open list when it changes on the server then the change shows without an action`() = runTest {
        val viewModel = createViewModel()
        viewModel.onStart()
        advanceUntilIdle()
        viewModel.openList(SHOPPING)
        advanceUntilIdle()

        serverItems.value = TodoItemsState.Loaded(listOf(milkDone))
        advanceUntilIdle()

        assertEquals(listOf(milkDone).withUniqueKeys(), viewModel.listState.value.items)
    }

    @Test
    fun `Given items that were loaded when loading fails then only an error is left until a retry succeeds`() = runTest {
        val viewModel = createViewModel()
        viewModel.onStart()
        viewModel.openList(SHOPPING)
        advanceUntilIdle()

        serverItems.value = TodoItemsState.Error
        advanceUntilIdle()
        assertEquals(
            TodoListUiState(SHOPPING, "Shopping", status = TodoLoadStatus.Error),
            viewModel.listState.value,
        )

        serverItems.value = TodoItemsState.Loaded(listOf(milkDone))
        viewModel.retryItems()
        advanceUntilIdle()
        assertEquals(
            TodoListUiState(SHOPPING, "Shopping", listOf(milkDone).withUniqueKeys(), TodoLoadStatus.Loaded),
            viewModel.listState.value,
        )
    }

    @Test
    fun `Given an open list when opening another then only the other one is followed`() = runTest {
        val choresItems = MutableStateFlow<TodoItemsState>(TodoItemsState.Loading)
        every { todoManager.observeItems(SERVER_ID, CHORES) } returns choresItems
        val viewModel = createViewModel()
        viewModel.onStart()
        viewModel.openList(SHOPPING)
        advanceUntilIdle()

        viewModel.openList(CHORES)
        serverItems.value = TodoItemsState.Loaded(listOf(milkDone))
        advanceUntilIdle()

        assertEquals(TodoListUiState(CHORES), viewModel.listState.value)
        assertEquals(0, serverItems.subscriptionCount.value)
    }

    @Test
    fun `Given lists that are followed when stopped then nothing is followed until started again`() = runTest {
        val viewModel = createViewModel()
        viewModel.onStart()
        viewModel.openList(SHOPPING)
        advanceUntilIdle()

        viewModel.onStop()
        advanceUntilIdle()
        assertEquals(0, serverLists.subscriptionCount.value)
        assertEquals(0, serverItems.subscriptionCount.value)
        assertEquals(TodoLoadStatus.Loaded, viewModel.listState.value.status)

        serverItems.value = TodoItemsState.Loaded(listOf(milkDone))
        viewModel.onStart()
        advanceUntilIdle()
        assertEquals(listOf(milkDone).withUniqueKeys(), viewModel.listState.value.items)
    }

    @Test
    fun `Given an open list when the active server changed while stopped then it closes and the new lists load`() = runTest {
        val viewModel = createViewModel()
        viewModel.onStart()
        viewModel.openList(SHOPPING)
        advanceUntilIdle()
        viewModel.onStop()
        givenActiveServer(OTHER_SERVER_ID)

        viewModel.events.test {
            viewModel.onStart()
            assertEquals(TodoListEvent.ShowLists, awaitItem())
            advanceUntilIdle()
            expectNoEvents()
        }

        assertEquals(TodoListUiState(), viewModel.listState.value)
        verify { todoManager.observeLists(OTHER_SERVER_ID) }
        verify(exactly = 0) { todoManager.observeItems(OTHER_SERVER_ID, any()) }
    }

    @Test
    fun `Given the process was killed when the active server changed since then the lists show`() = runTest {
        val viewModel = createViewModel(SavedStateHandle(mapOf(KEY_SERVER_ID to OTHER_SERVER_ID)))

        viewModel.events.test {
            viewModel.onStart()
            assertEquals(TodoListEvent.ShowLists, awaitItem())
        }
    }

    @Test
    fun `Given the process was killed when the active server is the same then the open list stays`() = runTest {
        val viewModel = createViewModel(SavedStateHandle(mapOf(KEY_SERVER_ID to SERVER_ID)))

        viewModel.events.test {
            viewModel.openList(SHOPPING)
            viewModel.onStart()
            advanceUntilIdle()
            expectNoEvents()
        }
        assertEquals(SHOPPING, viewModel.listState.value.entityId)
    }

    @Test
    fun `Given an item when ticking it then it only shows ticked once the server reports it`() = runTest {
        coEvery { todoManager.setCompleted(any(), any(), any(), any()) } returns true
        val viewModel = createViewModel()
        viewModel.onStart()
        viewModel.openList(SHOPPING)
        advanceUntilIdle()

        viewModel.setCompleted(SHOPPING, milk, completed = true)
        advanceUntilIdle()

        coVerify(exactly = 1) { todoManager.setCompleted(SERVER_ID, SHOPPING, milk, true) }
        assertEquals(listOf(milk).withUniqueKeys(), viewModel.listState.value.items)

        serverItems.value = TodoItemsState.Loaded(listOf(milkDone))
        advanceUntilIdle()
        assertEquals(listOf(milkDone).withUniqueKeys(), viewModel.listState.value.items)
    }

    @Test
    fun `Given a refused change when another one is accepted then the error is gone`() = runTest {
        coEvery { todoManager.setCompleted(any(), any(), any(), any()) } returnsMany listOf(false, true)
        val viewModel = createViewModel()
        viewModel.onStart()
        viewModel.openList(SHOPPING)
        advanceUntilIdle()

        viewModel.setCompleted(SHOPPING, milk, completed = true)
        advanceUntilIdle()
        assertTrue(viewModel.listState.value.hasActionError)

        viewModel.setCompleted(SHOPPING, milk, completed = true)
        advanceUntilIdle()
        assertFalse(viewModel.listState.value.hasActionError)
    }

    @Test
    fun `Given a change that is refused when another list is open then that list shows no error`() = runTest {
        coEvery { todoManager.clearCompleted(any(), any()) } returns false
        val viewModel = createViewModel()
        viewModel.onStart()
        viewModel.openList(SHOPPING)
        advanceUntilIdle()

        viewModel.clearCompleted(SHOPPING)
        viewModel.openList(CHORES)
        advanceUntilIdle()

        assertFalse(viewModel.listState.value.hasActionError)
    }

    @Test
    fun `Given a list when adding, removing and clearing then the server is asked to`() = runTest {
        coEvery { todoManager.addItem(any(), any(), any()) } returns true
        coEvery { todoManager.removeItem(any(), any(), any()) } returns true
        coEvery { todoManager.clearCompleted(any(), any()) } returns true
        val viewModel = createViewModel()
        viewModel.onStart()
        advanceUntilIdle()

        viewModel.addItem(SHOPPING, "Butter")
        viewModel.addItem(SHOPPING, "  ")
        viewModel.removeItem(SHOPPING, milk)
        viewModel.clearCompleted(SHOPPING)
        advanceUntilIdle()

        coVerify(exactly = 1) { todoManager.addItem(any(), any(), any()) }
        coVerify { todoManager.addItem(SERVER_ID, SHOPPING, "Butter") }
        coVerify { todoManager.removeItem(SERVER_ID, SHOPPING, milk) }
        coVerify { todoManager.clearCompleted(SERVER_ID, SHOPPING) }
    }

    @Test
    fun `Given the server is not known yet when adding an item then it goes to the active server`() = runTest {
        coEvery { todoManager.addItem(any(), any(), any()) } returns true
        val viewModel = createViewModel()

        viewModel.addItem(SHOPPING, "Butter")
        advanceUntilIdle()

        coVerify { todoManager.addItem(ServerManager.SERVER_ID_ACTIVE, SHOPPING, "Butter") }
    }

    @Test
    fun `Given the time is shown when a minute passes then it is refreshed`() = runTest {
        val start = clock.currentInstant
        val viewModel = createViewModel()

        viewModel.now.test {
            assertEquals(start, awaitItem())
            clock.currentInstant = start + 1.minutes
            assertEquals(start + 1.minutes, awaitItem())
        }
    }
}

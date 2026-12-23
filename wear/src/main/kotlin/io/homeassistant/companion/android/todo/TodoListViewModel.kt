package io.homeassistant.companion.android.todo

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.data.prefs.WearPrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.todo.TodoItemsState
import io.homeassistant.companion.android.common.data.todo.TodoList
import io.homeassistant.companion.android.common.data.todo.TodoListsState
import io.homeassistant.companion.android.common.data.todo.TodoManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import javax.inject.Inject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@VisibleForTesting
internal const val KEY_SERVER_ID = "server_id"

private val NOW_REFRESH_INTERVAL = 1.minutes

/**
 * The to-do lists of the active server and the items of the list that is open, both kept up to date between [onStart]
 * and [onStop]. A change is only sent to the server and shows once the server reports it, like a change made elsewhere.
 */
// One small function for each action of the screens, splitting them up would not make it easier to follow
@Suppress("TooManyFunctions")
@HiltViewModel
internal class TodoListViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val serverManager: ServerManager,
    private val todoManager: TodoManager,
    private val wearPrefsRepository: WearPrefsRepository,
    clock: Clock,
) : ViewModel() {

    private val _listsState = MutableStateFlow(TodoListsUiState())

    /** The to-do lists of the server. */
    val listsState: StateFlow<TodoListsUiState> = _listsState.asStateFlow()

    private val _listState = MutableStateFlow(TodoListUiState())

    /** The list that is open. */
    val listState: StateFlow<TodoListUiState> = _listState.asStateFlow()

    private val _isHapticEnabled = MutableStateFlow(false)

    /** Whether the watch should tick when an item is ticked off, the haptic feedback setting of the app. */
    val isHapticEnabled: StateFlow<Boolean> = _isHapticEnabled.asStateFlow()

    private val _isKeepScreenOnEnabled = MutableStateFlow(false)

    /** Whether the screen should stay on while a list is open. */
    val isKeepScreenOnEnabled: StateFlow<Boolean> = _isKeepScreenOnEnabled.asStateFlow()

    /** The time to show due dates relative to, refreshed while it is collected. */
    val now: StateFlow<Instant> = flow {
        while (true) {
            emit(clock.now())
            delay(NOW_REFRESH_INTERVAL)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), clock.now())

    private val _events = Channel<TodoListEvent>(Channel.BUFFERED)

    /** Events to handle exactly once. */
    val events: Flow<TodoListEvent> = _events.receiveAsFlow()

    // Null until the active server is known
    private var serverId: Int? = null

    private var startJob: Job? = null
    private var listsJob: Job? = null
    private var itemsJob: Job? = null

    /** Starts following the lists and the open list of the active server, which may have changed since [onStop]. */
    fun onStart() {
        startJob?.cancel()
        startJob = viewModelScope.launch {
            val activeServerId = if (serverManager.isRegistered()) serverManager.getServer()?.id else null
            if (activeServerId == null) {
                _events.send(TodoListEvent.OpenOnboarding)
                return@launch
            }
            useServer(activeServerId)
            observeLists()
            observeItems()
            _isHapticEnabled.value = wearPrefsRepository.getWearHapticFeedback()
            _isKeepScreenOnEnabled.value = wearPrefsRepository.isTodoListKeepScreenOnEnabled()
        }
    }

    /** Stops following the server, what was loaded stays. */
    fun onStop() {
        startJob?.cancel()
        listsJob?.cancel()
        itemsJob?.cancel()
    }

    /** Tries again to load the lists. */
    fun retryLists() = observeLists()

    /** Opens the list, which is followed until another one is opened or [onStop]. */
    fun openList(entityId: String) {
        if (_listState.value.entityId == entityId && itemsJob?.isActive == true) return
        if (_listState.value.entityId != entityId) {
            _listState.value = TodoListUiState(entityId = entityId, name = _listsState.value.lists.nameOf(entityId))
        }
        observeItems()
    }

    /** Tries again to load the items of the open list. */
    fun retryItems() = observeItems()

    /** Ticks or unticks the item of the list. */
    fun setCompleted(entityId: String, item: TodoItem, completed: Boolean) =
        change(entityId) { serverId -> todoManager.setCompleted(serverId, entityId, item, completed) }

    /** Adds an item with the given text to the list, blank text is ignored. */
    fun addItem(entityId: String, summary: String) {
        if (summary.isBlank()) return
        change(entityId) { serverId -> todoManager.addItem(serverId, entityId, summary) }
    }

    /** Removes the item from the list. */
    fun removeItem(entityId: String, item: TodoItem) =
        change(entityId) { serverId -> todoManager.removeItem(serverId, entityId, item) }

    /** Removes the ticked items from the list. */
    fun clearCompleted(entityId: String) =
        change(entityId) { serverId -> todoManager.clearCompleted(serverId, entityId) }

    /** Sets whether the screen should stay on while a list is open. */
    fun setKeepScreenOnEnabled(enabled: Boolean) {
        _isKeepScreenOnEnabled.value = enabled
        viewModelScope.launch { wearPrefsRepository.setTodoListKeepScreenOnEnabled(enabled) }
    }

    /** Forgets what belongs to the previous server, also when that one was in use before the process was killed. */
    private suspend fun useServer(activeServerId: Int) {
        val previousServerId: Int? = savedStateHandle[KEY_SERVER_ID]
        savedStateHandle[KEY_SERVER_ID] = activeServerId
        serverId = activeServerId
        if (previousServerId != null && previousServerId != activeServerId) {
            itemsJob?.cancel()
            _listsState.value = TodoListsUiState()
            _listState.value = TodoListUiState()
            _events.send(TodoListEvent.ShowLists)
        }
    }

    private fun observeLists() {
        val serverId = serverId ?: return
        listsJob?.cancel()
        _listsState.update { it.copy(status = it.status.whenLoadingAgain()) }
        listsJob = viewModelScope.launch {
            todoManager.observeLists(serverId).collect { state ->
                when (state) {
                    TodoListsState.Loading -> Unit
                    is TodoListsState.Loaded -> {
                        _listsState.value = TodoListsUiState(state.lists, TodoLoadStatus.Loaded)
                        _listState.update { it.copy(name = state.lists.nameOf(it.entityId) ?: it.name) }
                    }
                    TodoListsState.Error -> showListsError()
                }
            }
            // The updates stopped, the lists may go stale
            showListsError()
        }
    }

    private fun showListsError() {
        _listsState.value = TodoListsUiState(status = TodoLoadStatus.Error)
    }

    private fun observeItems() {
        val serverId = serverId ?: return
        val entityId = _listState.value.entityId ?: return
        itemsJob?.cancel()
        _listState.update { it.copy(status = it.status.whenLoadingAgain(), hasActionError = false) }
        itemsJob = viewModelScope.launch {
            todoManager.observeItems(serverId, entityId).collect { state ->
                when (state) {
                    TodoItemsState.Loading -> Unit
                    is TodoItemsState.Loaded -> _listState.update {
                        it.copy(items = state.items.withUniqueKeys(), status = TodoLoadStatus.Loaded)
                    }
                    TodoItemsState.Error -> showItemsError()
                }
            }
            // The updates stopped, the items may go stale
            showItemsError()
        }
    }

    private fun showItemsError() {
        _listState.update { it.copy(items = emptyList(), status = TodoLoadStatus.Error) }
    }

    private fun List<TodoList>.nameOf(entityId: String?): String? = find { it.entityId == entityId }?.name

    /** What was loaded stays as it is while it is loaded again, only an error makes place for loading. */
    private fun TodoLoadStatus.whenLoadingAgain(): TodoLoadStatus =
        if (this == TodoLoadStatus.Loaded) this else TodoLoadStatus.Loading

    private fun change(entityId: String, send: suspend (serverId: Int) -> Boolean) {
        // The text of a new item can come in before the server is known, when the app was killed during the input
        val serverId = serverId ?: ServerManager.SERVER_ID_ACTIVE
        updateActionError(entityId, hasError = false)
        viewModelScope.launch {
            if (!send(serverId)) updateActionError(entityId, hasError = true)
        }
    }

    private fun updateActionError(entityId: String, hasError: Boolean) {
        _listState.update { if (it.entityId == entityId) it.copy(hasActionError = hasError) else it }
    }
}

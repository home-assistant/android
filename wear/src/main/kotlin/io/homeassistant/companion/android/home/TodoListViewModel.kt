package io.homeassistant.companion.android.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.TODO_DOMAIN
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.prefs.WearPrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

private const val ADD_ITEM_ACTION = "add_item"
private const val REMOVE_ITEM_ACTION = "remove_item"
private const val REMOVE_COMPLETED_ACTION = "remove_completed_items"
private const val KEY_ENTITY_ID = "entity_id"
private const val KEY_ITEM = "item"

/** What Home Assistant identifies an item by: its uid, or its summary when it has none. */
private fun TodoItem.key(): String? = uid ?: summary

private data class PendingItem(val entityId: String, val itemKey: String)

private data class PendingStatus(val sequence: Long, val status: String)

private fun List<TodoItem>.withPendingStatuses(
    entityId: String,
    pendingStatuses: Map<PendingItem, PendingStatus>,
): List<TodoItem> = map { item ->
    val pending = item.key()?.let { pendingStatuses[PendingItem(entityId, it)] }
    if (pending != null) item.copy(status = pending.status) else item
}

/**
 * The to-do lists for their screens. The lists and their items are read from the server and changed on it, as the
 * To-do widget does, so they need a connection.
 */
@HiltViewModel
class TodoListViewModel @Inject constructor(
    private val serverManager: ServerManager,
    private val entitiesForDisplayManager: EntitiesForDisplayManager,
    private val wearPrefsRepository: WearPrefsRepository,
) : ViewModel() {

    /** A to-do list of the server. */
    data class TodoList(val entityId: String, val name: String)

    /** Where the loading of the to-do lists of the server stands. */
    sealed interface ListsStatus {
        data object Loading : ListsStatus

        data object Loaded : ListsStatus

        data object Error : ListsStatus
    }

    /** The open list: [hasLoadError] when it could not be loaded, [hasActionError] when a change was refused. */
    data class UiState(
        val entityId: String? = null,
        val items: List<TodoItem> = emptyList(),
        val isLoading: Boolean = false,
        val hasLoadError: Boolean = false,
        val hasActionError: Boolean = false,
    )

    private val _lists = MutableStateFlow<List<TodoList>>(emptyList())

    /** The to-do lists of the server. */
    val lists: StateFlow<List<TodoList>> = _lists.asStateFlow()

    private val _listsStatus = MutableStateFlow<ListsStatus>(ListsStatus.Loading)

    /** Tells lists that are still loading or failed to load from a server without to-do lists. */
    val listsStatus: StateFlow<ListsStatus> = _listsStatus.asStateFlow()

    private val listsRetry = MutableStateFlow(0)

    private val _uiState = MutableStateFlow(UiState())

    /** The items of the open list. */
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _isHapticEnabled = MutableStateFlow(false)

    /** Whether the watch should tick when an item is ticked off, the haptic feedback setting of the app. */
    val isHapticEnabled: StateFlow<Boolean> = _isHapticEnabled.asStateFlow()

    // The newest load of the open list, the answer of an older one may come after it. Only used on the main thread,
    // where the view model scope runs
    private var loadSequence = 0L

    // Serializes changes sent to the server so a quick tick and untick of the same item reach it in order
    private val mutationMutex = Mutex()

    // Optimistic statuses for items whose updates have not settled yet, applied over server loads until each
    // change finishes. Only used on the main thread, where the view model scope runs.
    private val pendingStatuses = mutableMapOf<PendingItem, PendingStatus>()

    // Last items confirmed by the server for the open list, used to roll back failed optimistic changes if refresh
    // also fails. Only used on the main thread, where the view model scope runs.
    private var confirmedItems: List<TodoItem> = emptyList()
    private var changeSequence = 0L

    /**
     * Keeps the lists up to date with the ones of the server until cancelled, see [retryLists]. Also reads the haptic
     * feedback setting again each time it starts, as it may have changed in the meantime.
     */
    suspend fun observeLists() {
        _isHapticEnabled.value = wearPrefsRepository.getWearHapticFeedback()
        listsRetry.collectLatest { _ ->
            // Lists that are already known stay on the screen while the server is asked again or cannot be reached
            _listsStatus.value = ListsStatus.Loading
            entitiesForDisplayManager
                .observeInContext(ServerManager.SERVER_ID_ACTIVE, EntityFilter(domains = setOf(TODO_DOMAIN)))
                .collect { state ->
                    when (state) {
                        is EntityDisplayState.Loaded -> {
                            _lists.value = state.entities.map { TodoList(it.entityId, it.name) }
                            _listsStatus.value = ListsStatus.Loaded
                        }
                        EntityDisplayState.Error -> _listsStatus.value = ListsStatus.Error
                        EntityDisplayState.Loading -> Unit
                    }
                }
            // The updates stopped, for instance when they could not be subscribed to: the lists shown may go stale
            _listsStatus.value = ListsStatus.Error
        }
    }

    /** Tries again to load the lists after [ListsStatus.Error]. */
    fun retryLists() {
        listsRetry.update { it + 1 }
    }

    /** Opens the list and loads its items from the server. */
    fun load(entityId: String) {
        val current = _uiState.value
        if (current.entityId != entityId) {
            confirmedItems = emptyList()
            _uiState.value = UiState(entityId = entityId, isLoading = true)
        } else if (current.items.isEmpty() && current.hasLoadError) {
            _uiState.value = UiState(entityId = entityId, isLoading = true)
        } else {
            _uiState.update { it.copy(hasActionError = false) }
        }
        viewModelScope.launch { reload(entityId) }
    }

    /**
     * Ticks or unticks the item of the list. It shows ticked or unticked at once, without waiting for the server; the
     * list loaded after the change puts it back if the server refused it.
     */
    fun setCompleted(entityId: String, item: TodoItem, completed: Boolean) {
        val key = item.key() ?: return
        val status = if (completed) TodoItem.COMPLETED_STATUS else TodoItem.NEEDS_ACTION_STATUS
        val pendingKey = PendingItem(entityId, key)
        val token = ++changeSequence
        pendingStatuses[pendingKey] = PendingStatus(token, status)
        _uiState.update { state ->
            if (state.entityId != entityId) {
                state
            } else {
                state.copy(items = state.items.withPendingStatuses(entityId, pendingStatuses))
            }
        }
        change(
            entityId = entityId,
            onSettled = { succeeded ->
                if (succeeded && _uiState.value.entityId == entityId) {
                    confirmedItems = confirmedItems.map { current ->
                        if (current.key() == key) current.copy(status = status) else current
                    }
                }
                if (pendingStatuses[pendingKey]?.sequence == token) {
                    pendingStatuses.remove(pendingKey)
                }
            },
        ) {
            serverManager.webSocketRepository().updateTodo(entityId, key, null, status)
        }
    }

    /** Adds an item with the given text to the list. */
    fun addItem(entityId: String, summary: String) {
        if (summary.isBlank()) return
        val data = mapOf(KEY_ENTITY_ID to entityId, KEY_ITEM to summary.trim())
        change(entityId) { callTodoAction(ADD_ITEM_ACTION, data) }
    }

    /** Removes the item from the list. */
    fun removeItem(entityId: String, item: TodoItem) {
        val key = item.key() ?: return
        change(entityId) { callTodoAction(REMOVE_ITEM_ACTION, mapOf(KEY_ENTITY_ID to entityId, KEY_ITEM to key)) }
    }

    /** Removes the ticked items from the list. */
    fun clearCompleted(entityId: String) {
        change(entityId) { callTodoAction(REMOVE_COMPLETED_ACTION, mapOf(KEY_ENTITY_ID to entityId)) }
    }

    /** Makes the change on the server and loads the list again, which shows what the server has now. */
    private fun change(entityId: String, onSettled: (Boolean) -> Unit = {}, send: suspend () -> Boolean) {
        _uiState.update { if (it.entityId == entityId) it.copy(hasActionError = false) else it }
        viewModelScope.launch {
            var done = false
            try {
                done = mutationMutex.withLock {
                    try {
                        send()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(e, "Unable to change to-do list $entityId")
                        false
                    }
                }
            } finally {
                onSettled(done)
            }
            if (!done) {
                _uiState.update { state ->
                    if (state.entityId != entityId) {
                        state
                    } else {
                        state.copy(
                            items = confirmedItems.withPendingStatuses(entityId, pendingStatuses),
                            hasActionError = true,
                        )
                    }
                }
            }
            reload(entityId)
        }
    }

    private suspend fun callTodoAction(action: String, data: Map<String, Any>): Boolean {
        serverManager.integrationRepository().callAction(TODO_DOMAIN, action, data)
        return true
    }

    private suspend fun reload(entityId: String) {
        if (_uiState.value.entityId != entityId) return
        val sequence = ++loadSequence
        val items = fetchItems(entityId)
        // Only the newest load of the open list counts, an older answer or one of another list is dropped
        if (sequence != loadSequence || _uiState.value.entityId != entityId) return
        if (items != null) {
            confirmedItems = items
        }
        val baseItems = items ?: confirmedItems
        _uiState.update {
            UiState(
                entityId = entityId,
                items = baseItems.withPendingStatuses(entityId, pendingStatuses),
                hasLoadError = items == null,
                hasActionError = it.hasActionError,
            )
        }
    }

    private suspend fun fetchItems(entityId: String): List<TodoItem>? = try {
        serverManager.webSocketRepository().getTodos(entityId)?.response?.get(entityId)?.items
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "Unable to load to-do list $entityId")
        null
    }
}

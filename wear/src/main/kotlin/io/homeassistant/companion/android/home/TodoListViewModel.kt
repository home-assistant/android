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

private data class PendingItem(val serverId: Int, val entityId: String, val itemKey: String)

private data class PendingStatus(
    val sequence: Long,
    val status: String,
    val previousStatus: String?,
    val isAmbiguous: Boolean,
)

private fun List<TodoItem>.withPendingStatuses(
    serverId: Int,
    entityId: String,
    pendingStatuses: Map<PendingItem, PendingStatus>,
): List<TodoItem> {
    val appliedAmbiguous = mutableSetOf<String>()
    return map { item ->
        val key = item.key() ?: return@map item
        val pending = pendingStatuses[PendingItem(serverId, entityId, key)] ?: return@map item
        val shouldApply = item.uid != null ||
            !pending.isAmbiguous ||
            (item.status == pending.previousStatus && appliedAmbiguous.add(key))
        if (shouldApply) item.copy(status = pending.status) else item
    }
}

private fun List<TodoItem>.withConfirmedStatus(
    key: String,
    previousStatus: String?,
    status: String,
    isAmbiguous: Boolean,
): List<TodoItem> {
    var updated = false
    return map { current ->
        val matches = current.key() == key &&
            (current.uid != null || !isAmbiguous || (!updated && current.status == previousStatus))
        if (matches) {
            updated = true
            current.copy(status = status)
        } else {
            current
        }
    }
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

    private val _activeServerId = MutableStateFlow<Int?>(null)

    /** The server whose lists and items are currently loaded, or null before observation starts. */
    val activeServerId: StateFlow<Int?> = _activeServerId.asStateFlow()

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
     * Keeps the lists up to date with the ones of [serverId] until cancelled, see [retryLists]. Clears retained state
     * if [serverId] changed since the last observation, and reads the haptic feedback setting again each time it
     * starts.
     */
    suspend fun observeLists(serverId: Int = ServerManager.SERVER_ID_ACTIVE) {
        if (_activeServerId.value != null && _activeServerId.value != serverId) {
            ++loadSequence
            ++changeSequence
            pendingStatuses.clear()
            confirmedItems = emptyList()
            _lists.value = emptyList()
            _listsStatus.value = ListsStatus.Loading
            _uiState.value = UiState()
        }
        _activeServerId.value = serverId
        _isHapticEnabled.value = wearPrefsRepository.getWearHapticFeedback()
        listsRetry.collectLatest { _ ->
            // Lists that are already known stay on the screen while the server is asked again or cannot be reached
            _listsStatus.value = ListsStatus.Loading
            entitiesForDisplayManager
                .observeInContext(serverId, EntityFilter(domains = setOf(TODO_DOMAIN)))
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
        val serverId = _activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE
        val current = _uiState.value
        if (current.entityId != entityId) {
            confirmedItems = emptyList()
            _uiState.value = UiState(entityId = entityId, isLoading = true)
        } else if (current.items.isEmpty() && current.hasLoadError) {
            _uiState.value = UiState(entityId = entityId, isLoading = true)
        } else {
            _uiState.update { it.copy(hasActionError = false) }
        }
        viewModelScope.launch { reload(serverId, entityId) }
    }

    /**
     * Ticks or unticks the item of the list. It shows ticked or unticked at once, without waiting for the server; the
     * list loaded after the change puts it back if the server refused it.
     */
    fun setCompleted(entityId: String, item: TodoItem, completed: Boolean) {
        val key = item.key() ?: return
        val serverId = _activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE
        val status = if (completed) TodoItem.COMPLETED_STATUS else TodoItem.NEEDS_ACTION_STATUS
        val baseItems = confirmedItems.ifEmpty { _uiState.value.items }
        val isAmbiguous = item.uid == null && baseItems.count { it.key() == key } > 1
        val pendingKey = PendingItem(serverId, entityId, key)
        val token = ++changeSequence
        pendingStatuses[pendingKey] = PendingStatus(
            sequence = token,
            status = status,
            previousStatus = item.status,
            isAmbiguous = isAmbiguous,
        )
        _uiState.update { state ->
            if (state.entityId != entityId) {
                state
            } else {
                state.copy(items = baseItems.withPendingStatuses(serverId, entityId, pendingStatuses))
            }
        }
        change(
            serverId = serverId,
            entityId = entityId,
            onSettled = { succeeded ->
                val isCurrentServer = (_activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE) == serverId
                if (succeeded && isCurrentServer && _uiState.value.entityId == entityId) {
                    confirmedItems = confirmedItems.withConfirmedStatus(
                        key = key,
                        previousStatus = item.status,
                        status = status,
                        isAmbiguous = isAmbiguous,
                    )
                }
                if (pendingStatuses[pendingKey]?.sequence == token) {
                    pendingStatuses.remove(pendingKey)
                }
            },
        ) {
            serverManager.webSocketRepository(serverId).updateTodo(
                entityId = entityId,
                todoItem = key,
                newName = null,
                status = status,
            )
        }
    }

    /** Adds an item with the given text to the list. */
    fun addItem(entityId: String, summary: String) {
        if (summary.isBlank()) return
        val serverId = _activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE
        val data = mapOf(KEY_ENTITY_ID to entityId, KEY_ITEM to summary.trim())
        change(serverId, entityId) { callTodoAction(serverId, ADD_ITEM_ACTION, data) }
    }

    /** Removes the item from the list. */
    fun removeItem(entityId: String, item: TodoItem) {
        val key = item.key() ?: return
        val serverId = _activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE
        change(serverId, entityId) {
            callTodoAction(serverId, REMOVE_ITEM_ACTION, mapOf(KEY_ENTITY_ID to entityId, KEY_ITEM to key))
        }
    }

    /** Removes the ticked items from the list. */
    fun clearCompleted(entityId: String) {
        val serverId = _activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE
        change(serverId, entityId) {
            callTodoAction(serverId, REMOVE_COMPLETED_ACTION, mapOf(KEY_ENTITY_ID to entityId))
        }
    }

    /** Makes the change on the server and loads the list again, which shows what the server has now. */
    private fun change(
        serverId: Int,
        entityId: String,
        onSettled: (Boolean) -> Unit = {},
        send: suspend () -> Boolean,
    ) {
        _uiState.update { if (it.entityId == entityId) it.copy(hasActionError = false) else it }
        viewModelScope.launch {
            var done = false
            try {
                done = mutationMutex.withLock {
                    if ((_activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE) != serverId) {
                        return@withLock false
                    }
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
            if ((_activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE) != serverId) return@launch
            if (!done) {
                _uiState.update { state ->
                    if (state.entityId != entityId) {
                        state
                    } else {
                        state.copy(
                            items = confirmedItems.withPendingStatuses(serverId, entityId, pendingStatuses),
                            hasActionError = true,
                        )
                    }
                }
            }
            reload(serverId, entityId)
        }
    }

    private suspend fun callTodoAction(serverId: Int, action: String, data: Map<String, Any>): Boolean {
        serverManager.integrationRepository(serverId).callAction(TODO_DOMAIN, action, data)
        return true
    }

    private suspend fun reload(serverId: Int, entityId: String) {
        if ((_activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE) != serverId ||
            _uiState.value.entityId != entityId
        ) {
            return
        }
        val sequence = ++loadSequence
        val items = fetchItems(serverId, entityId)
        // Only the newest load of the open list counts, an older answer or one of another list/server is dropped
        if (sequence != loadSequence ||
            (_activeServerId.value ?: ServerManager.SERVER_ID_ACTIVE) != serverId ||
            _uiState.value.entityId != entityId
        ) {
            return
        }
        if (items != null) {
            confirmedItems = items
        }
        val baseItems = items ?: confirmedItems
        _uiState.update {
            UiState(
                entityId = entityId,
                items = baseItems.withPendingStatuses(serverId, entityId, pendingStatuses),
                hasLoadError = items == null,
                hasActionError = it.hasActionError,
            )
        }
    }

    private suspend fun fetchItems(serverId: Int, entityId: String): List<TodoItem>? = try {
        serverManager.webSocketRepository(serverId).getTodos(entityId)?.response?.get(entityId)?.items
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "Unable to load to-do list $entityId")
        null
    }
}

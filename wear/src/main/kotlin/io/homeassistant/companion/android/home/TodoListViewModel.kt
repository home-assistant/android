@file:OptIn(ExperimentalCoroutinesApi::class)

package io.homeassistant.companion.android.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.TODO_DOMAIN
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.todo.TodoRepository
import io.homeassistant.companion.android.common.data.todo.TodoSynchronizer
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.wear.CachedTodoList
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What happened the last time the open list was brought up to date with the server. */
private data class Refresh(
    val entityId: String? = null,
    val isRefreshing: Boolean = false,
    val hasRefreshed: Boolean = false,
    val isOffline: Boolean = false,
    val rejected: Int = 0,
    val addFailed: Boolean = false,
)

/** What Home Assistant identifies an item by: its uid, or its summary when it has none. */
private fun TodoItem.key(): String? = uid ?: summary

private fun toUiState(
    entityId: String,
    items: List<TodoItem>,
    pendingChanges: Int,
    hasLoaded: Boolean,
    refresh: Refresh,
) = TodoListViewModel.UiState(
    entityId = entityId,
    items = items,
    // The kept items are shown at once, a spinner is only for a list that was never loaded
    isLoading = refresh.isRefreshing && !refresh.hasRefreshed && items.isEmpty(),
    // An empty list that was loaded before is empty, only one never loaded is an error
    hasLoadError = refresh.isOffline && items.isEmpty() && !hasLoaded,
    hasActionError = refresh.rejected > 0 || refresh.addFailed,
    isOffline = refresh.isOffline,
    pendingChanges = pendingChanges,
)

/**
 * The to-do lists for their screens. They come from what is kept on the device, so they show without the server and
 * can be changed offline, the changes are sent once the server can be reached.
 */
@HiltViewModel
class TodoListViewModel @Inject constructor(
    private val repository: TodoRepository,
    private val synchronizer: TodoSynchronizer,
    private val entitiesForDisplayManager: EntitiesForDisplayManager,
) : ViewModel() {

    /** Where the loading of the to-do lists of the server stands. */
    sealed interface ListsStatus {
        data object Loading : ListsStatus

        data object Loaded : ListsStatus

        data object Error : ListsStatus
    }

    data class UiState(
        val entityId: String? = null,
        val items: List<TodoItem> = emptyList(),
        val isLoading: Boolean = false,
        val hasLoadError: Boolean = false,
        val hasActionError: Boolean = false,
        /** The server could not be reached the last time the list was brought up to date */
        val isOffline: Boolean = false,
        /** How many changes wait to be sent to the server */
        val pendingChanges: Int = 0,
    )

    /** The to-do lists, the ones kept on the device until [observeLists] has the ones of the server. */
    val lists: StateFlow<List<CachedTodoList>> =
        repository.observeLists().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val serverListsStatus = MutableStateFlow<ListsStatus>(ListsStatus.Loading)

    /** Tells lists that are still loading or failed to load from a server without to-do lists. */
    val listsStatus: StateFlow<ListsStatus> = combine(lists, serverListsStatus) { lists, serverStatus ->
        // Lists kept on the device are shown whatever the server says
        if (lists.isNotEmpty()) ListsStatus.Loaded else serverStatus
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ListsStatus.Loading)

    private val listsRetry = MutableStateFlow(0)

    private val openEntityId = MutableStateFlow<String?>(null)
    private val refresh = MutableStateFlow(Refresh())

    // The newest refresh of each list, so a refresh of another list does not discard the answer of this one.
    // Only used on the main thread, where the view model scope runs
    private val refreshSequences = mutableMapOf<String, Long>()

    /** The items of the open list. */
    val uiState: StateFlow<UiState> = openEntityId.flatMapLatest { entityId ->
        if (entityId == null) {
            flowOf(UiState())
        } else {
            combine(
                repository.observeItems(entityId),
                repository.observePendingCount(entityId),
                repository.observeHasLoaded(entityId),
                refresh,
            ) { items, pendingChanges, hasLoaded, lastRefresh ->
                toUiState(entityId, items, pendingChanges, hasLoaded, lastRefresh)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, UiState())

    /** Keeps the lists of the device up to date with the ones of the server until cancelled, see [retryLists]. */
    suspend fun observeLists() {
        listsRetry.collectLatest { _ ->
            if (serverListsStatus.value != ListsStatus.Loaded) serverListsStatus.value = ListsStatus.Loading
            entitiesForDisplayManager
                .observeInContext(ServerManager.SERVER_ID_ACTIVE, EntityFilter(domains = setOf(TODO_DOMAIN)))
                .collect { state ->
                    when (state) {
                        is EntityDisplayState.Loaded -> {
                            repository.saveLists(state.entities.associate { it.entityId to it.name })
                            serverListsStatus.value = ListsStatus.Loaded
                        }
                        EntityDisplayState.Error -> serverListsStatus.value = ListsStatus.Error
                        EntityDisplayState.Loading -> Unit
                    }
                }
        }
    }

    /** Tries again to load the lists after [ListsStatus.Error]. */
    fun retryLists() {
        listsRetry.update { it + 1 }
    }

    /** Opens the list and brings it up to date with the server, what is kept on the device shows meanwhile. */
    fun load(entityId: String) {
        if (openEntityId.value != entityId) {
            refresh.value = Refresh(entityId = entityId)
            openEntityId.value = entityId
        }
        bringUpToDate(entityId)
    }

    /** Ticks or unticks the item of the list, which shows at once and is sent to the server when it can be. */
    fun setCompleted(entityId: String, item: TodoItem, completed: Boolean) {
        val key = item.key() ?: return
        change(entityId) { repository.setCompleted(entityId, key, completed) }
    }

    /** Adds the item on the server, which needs a connection: adding is the one change that is not kept for later. */
    fun addItem(entityId: String, summary: String) {
        if (summary.isBlank()) return
        viewModelScope.launch {
            setAddFailed(entityId, failed = false)
            if (!synchronizer.addItem(entityId, summary)) setAddFailed(entityId, failed = true)
            bringUpToDate(entityId)
        }
    }

    private fun setAddFailed(entityId: String, failed: Boolean) {
        refresh.update { if (it.entityId == entityId) it.copy(addFailed = failed) else it }
    }

    /** Removes the item from the list, which shows at once and is sent to the server when it can be. */
    fun removeItem(entityId: String, item: TodoItem) {
        val key = item.key() ?: return
        change(entityId) { repository.removeItem(entityId, key) }
    }

    /** Removes the ticked items from the list, which shows at once and is sent to the server when it can be. */
    fun clearCompleted(entityId: String) {
        change(entityId) { repository.clearCompleted(entityId) }
    }

    /** Makes the change on the device, which shows it, and then tries to send it to the server. */
    private fun change(entityId: String, write: suspend () -> Unit) {
        viewModelScope.launch {
            setAddFailed(entityId, failed = false)
            write()
            bringUpToDate(entityId)
        }
    }

    private fun bringUpToDate(entityId: String) {
        viewModelScope.launch {
            val sequence = (refreshSequences[entityId] ?: 0L) + 1
            refreshSequences[entityId] = sequence
            refresh.update { if (it.entityId == entityId) it.copy(isRefreshing = true) else it }
            val result = synchronizer.refresh(entityId)
            // Only the newest refresh tells where things stand, an older one may have been answered after it
            refresh.update {
                if (it.entityId == entityId && sequence == refreshSequences[entityId]) {
                    it.copy(
                        isRefreshing = false,
                        hasRefreshed = true,
                        isOffline = result.isOffline,
                        rejected = result.rejected,
                    )
                } else {
                    it
                }
            }
        }
    }
}

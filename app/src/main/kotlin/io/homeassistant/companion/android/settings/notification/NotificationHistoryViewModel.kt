package io.homeassistant.companion.android.settings.notification

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.database.notification.NotificationItem
import java.util.Date
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private val STOP_TIMEOUT = 5.seconds

/** Exposes the history of received notifications, and lets the user limit, search and delete it. */
@HiltViewModel
internal class NotificationHistoryViewModel @VisibleForTesting constructor(
    private val repository: NotificationHistoryRepository,
    backgroundDispatcher: CoroutineDispatcher,
) : ViewModel() {

    @Inject
    constructor(repository: NotificationHistoryRepository) : this(repository, Dispatchers.Default)

    private val limit = MutableStateFlow<NotificationHistoryLimit>(NotificationHistoryLimit.Last25)
    private val searchQuery = MutableStateFlow("")

    /** What to display, updated when the history, the limit or the search query changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<NotificationHistoryUiState> =
        combine(limit, searchQuery.map { it.isNotEmpty() }.distinctUntilChanged(), ::Pair)
            .flatMapLatest { (limit, isSearching) ->
                if (isSearching) observeSearchResults(limit) else observeLastNotifications(limit)
            }
            .flowOn(backgroundDispatcher)
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT),
                NotificationHistoryUiState.Loading,
            )

    private val _events = Channel<NotificationHistoryEvent>(Channel.BUFFERED)

    /** One-shot effects that the host of the screen must handle. */
    val events: Flow<NotificationHistoryEvent> = _events.receiveAsFlow()

    /** Changes how many notifications are displayed when not searching. */
    fun onLimitSelected(limit: NotificationHistoryLimit) {
        this.limit.value = limit
    }

    /** Searches the messages of the whole history, or stops searching when [query] is empty. */
    fun onSearchQueryChange(query: String) {
        searchQuery.value = query
    }

    /** Deletes the whole history, then leaves the screen. */
    fun onDeleteAllConfirmed() {
        viewModelScope.launch {
            repository.deleteAll()
            _events.send(NotificationHistoryEvent.NavigateBack)
        }
    }

    private fun observeLastNotifications(limit: NotificationHistoryLimit): Flow<NotificationHistoryUiState> =
        repository.observeLastNotifications(limit.count).map { notifications ->
            if (notifications.isEmpty()) {
                NotificationHistoryUiState.Empty
            } else {
                notifications.toContent(limit = limit, isSearching = false)
            }
        }

    private fun observeSearchResults(limit: NotificationHistoryLimit): Flow<NotificationHistoryUiState> = combine(
        repository.observeAllNotifications(),
        // Clearing the query ends the search, it must not match the whole history in the meantime
        searchQuery.filter { it.isNotEmpty() },
    ) { history, query ->
        if (history.isEmpty()) {
            NotificationHistoryUiState.Empty
        } else {
            history
                .filter { it.message.contains(query, ignoreCase = true) }
                .toContent(limit = limit, isSearching = true)
        }
    }
}

private fun List<NotificationItem>.toContent(limit: NotificationHistoryLimit, isSearching: Boolean) =
    NotificationHistoryUiState.Content(
        notifications = map { it.toHistoryItem() },
        limit = limit,
        isSearching = isSearching,
    )

private fun NotificationItem.toHistoryItem() = NotificationHistoryItem(
    id = id,
    title = "${Date(received)} - $source",
    message = message,
)

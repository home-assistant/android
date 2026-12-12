package io.homeassistant.companion.android.calendar

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.CALENDAR_DOMAIN
import io.homeassistant.companion.android.common.data.integration.IntegrationException
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.displayNameWithoutRegistry
import io.homeassistant.companion.android.common.data.integration.supportsCalendarCreateEvent
import io.homeassistant.companion.android.common.data.servers.ServerManager
import java.time.ZoneId
import javax.inject.Inject
import kotlin.time.Clock
import kotlin.time.toJavaInstant
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import timber.log.Timber

private const val KEY_DRAFT = "draft"
private const val KEY_SERVER_ID = "server_id"
private const val KEY_CALENDAR_ID = "calendar_id"

/**
 * Lets the user pick a writable Home Assistant calendar and adjust an event received from another
 * app before adding it with the `calendar.create_event` action.
 *
 * The event and the chosen server and calendar are kept in [savedStateHandle], so they survive
 * Android stopping the app while the screen is in the background.
 */
@HiltViewModel
internal class CalendarEventViewModel @Inject constructor(
    private val serverManager: ServerManager,
    private val entitiesForDisplayManager: EntitiesForDisplayManager,
    private val clock: Clock,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val restoredServerId: Int? = savedStateHandle[KEY_SERVER_ID]
    private val restoredCalendarId: String? = savedStateHandle[KEY_CALENDAR_ID]

    private val _uiState = MutableStateFlow(CalendarEventUiState(draft = savedStateHandle[KEY_DRAFT]))

    /** Current state of the screen. */
    val uiState: StateFlow<CalendarEventUiState> = _uiState.asStateFlow()

    private val _effects = Channel<CalendarEventEffect>(Channel.BUFFERED)

    /** One-shot outcomes of adding the event. */
    val effects: Flow<CalendarEventEffect> = _effects.receiveAsFlow()

    private var calendarsJob: Job? = null

    init {
        viewModelScope.launch { loadServers() }
    }

    /**
     * Fills the event with the values sent by the calling app, interpreting times in [zone]. Only
     * the first call is used, so recreating the activity or the app process keeps the user's edits.
     */
    fun onIntentReceived(request: CalendarInsertRequest, zone: ZoneId) {
        if (_uiState.value.draft != null) return
        updateDraft { request.toDraft(now = clock.now().toJavaInstant(), zone = zone) }
    }

    /** Switches to [serverId] and loads its calendars. */
    fun onServerSelected(serverId: Int) {
        if (serverId == _uiState.value.selectedServerId) return
        updateState { it.copy(selectedServerId = serverId) }
        loadCalendars(serverId)
    }

    /** Selects the calendar receiving the event. */
    fun onCalendarSelected(entityId: String) = updateState { it.copy(selectedCalendarId = entityId) }

    /** Applies an edit the user made to the event. */
    fun onDraftEdited(edit: CalendarDraftEdit) = updateDraft { it?.let(edit::applyTo) }

    /** Adds the event to the selected calendar, reporting the outcome through [effects]. */
    fun onSubmit() {
        val state = _uiState.value
        val request = state.submissionOrNull() ?: return

        updateState { it.copy(isSubmitting = true) }
        viewModelScope.launch {
            val added = try {
                serverManager.integrationRepository(request.serverId).callAction(
                    domain = CALENDAR_DOMAIN,
                    action = CALENDAR_CREATE_EVENT_ACTION,
                    actionData = request.draft.toCreateEventData(entityId = request.calendarId),
                )
                true
            } catch (e: IntegrationException) {
                Timber.e(e, "Failed to create calendar event in ${request.calendarId} on server ${request.serverId}")
                false
            }
            if (added) {
                // Submission stays disabled, the screen closes once the effect is handled
                _effects.send(CalendarEventEffect.EventAdded(calendarName = state.calendarLabel(request.calendarId)))
            } else {
                updateState { it.copy(isSubmitting = false) }
                _effects.send(CalendarEventEffect.AddFailed)
            }
        }
    }

    private suspend fun loadServers() {
        val servers = serverManager.servers().filter { it.supportsCalendarCreateEvent() }
        if (servers.isEmpty()) {
            updateState { it.copy(calendars = CalendarsState.NoSupportedServer) }
            return
        }
        val preferredServerId = restoredServerId ?: serverManager.getServer()?.id
        val selectedServerId = servers.firstOrNull { it.id == preferredServerId }?.id ?: servers.first().id
        updateState {
            it.copy(
                servers = servers.map { server -> HADropdownItem(key = server.id, label = server.friendlyName) },
                showServerSelector = servers.size > 1,
                selectedServerId = selectedServerId,
            )
        }
        loadCalendars(selectedServerId)
    }

    private fun loadCalendars(serverId: Int) {
        calendarsJob?.cancel()
        updateState { it.copy(calendars = CalendarsState.Loading, selectedCalendarId = null) }
        calendarsJob = viewModelScope.launch {
            val calendars = fetchWritableCalendars(serverId)
            val items = (calendars as? CalendarsState.Loaded)?.items
            updateState {
                it.copy(
                    calendars = calendars,
                    selectedCalendarId = items?.firstOrNull { item -> item.key == restoredCalendarId }?.key
                        ?: items?.first()?.key,
                )
            }
        }
    }

    private suspend fun fetchWritableCalendars(serverId: Int): CalendarsState {
        val entities = serverManager.integrationRepository(serverId)
            .getEntities(EntityFilter(domains = setOf(CALENDAR_DOMAIN)))
        val writableCalendars = entities?.filter { it.supportsCalendarCreateEvent() }
        return when {
            writableCalendars == null -> {
                Timber.w("Unable to retrieve the calendars of server $serverId")
                CalendarsState.Error
            }
            writableCalendars.isEmpty() -> CalendarsState.Empty
            else -> CalendarsState.Loaded(calendarItems(serverId, writableCalendars))
        }
    }

    /**
     * Dropdown items for [calendars], labelled with their display name and sorted by it. The name
     * comes from the entity registry when it can be resolved, otherwise from the calendar state.
     */
    private suspend fun calendarItems(serverId: Int, calendars: List<Entity>): List<HADropdownItem<String>> {
        val displayNames = entitiesForDisplayManager
            .snapshot(serverId, EntityFilter(entityIds = calendars.map { it.entityId }.toSet()))
            .firstOrNull { it !is EntityDisplayState.Loading } as? EntityDisplayState.Loaded
        return calendars
            .map { calendar ->
                HADropdownItem(
                    key = calendar.entityId,
                    label = displayNames?.entity(calendar.entityId)?.name ?: calendar.displayNameWithoutRegistry(),
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun updateDraft(transform: (CalendarEventDraft?) -> CalendarEventDraft?) =
        updateState { it.copy(draft = transform(it.draft)) }

    /** Applies [transform], refreshes the values derived from the result and saves what the user chose. */
    private fun updateState(transform: (CalendarEventUiState) -> CalendarEventUiState) {
        val state = _uiState.updateAndGet { current ->
            val next = transform(current)
            val isRangeValid = next.draft?.hasValidRange() ?: true
            next.copy(
                isRangeValid = isRangeValid,
                canSubmit = next.draft != null &&
                    next.draft.summary.isNotBlank() &&
                    isRangeValid &&
                    next.selectedCalendarId != null &&
                    !next.isSubmitting,
            )
        }
        savedStateHandle[KEY_DRAFT] = state.draft
        savedStateHandle[KEY_SERVER_ID] = state.selectedServerId
        // Kept while the calendars of the restored server load, so the restored choice can be reselected
        state.selectedCalendarId?.let { savedStateHandle[KEY_CALENDAR_ID] = it }
    }
}

private fun CalendarEventUiState.calendarLabel(entityId: String): String =
    (calendars as? CalendarsState.Loaded)?.items?.firstOrNull { it.key == entityId }?.label ?: entityId

/** What is needed to send the event, available only once it can be submitted. */
private data class CalendarEventSubmission(val serverId: Int, val calendarId: String, val draft: CalendarEventDraft)

private fun CalendarEventUiState.submissionOrNull(): CalendarEventSubmission? = takeIf { it.canSubmit }?.let { state ->
    val serverId = state.selectedServerId
    val calendarId = state.selectedCalendarId
    val draft = state.draft
    if (serverId != null && calendarId != null && draft != null) {
        CalendarEventSubmission(serverId, calendarId, draft)
    } else {
        null
    }
}

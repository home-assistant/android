package io.homeassistant.companion.android.calendar

import io.homeassistant.companion.android.common.compose.composable.HADropdownItem

/**
 * State of the screen adding an event received from another app to a Home Assistant calendar.
 *
 * @property servers Servers able to receive calendar events, ready to display.
 * @property showServerSelector Whether the user has a server to choose, only when more than one supports events.
 * @property draft The event to add, null until the calling intent has been read.
 * @property isRangeValid Whether the draft ends after it starts.
 * @property canSubmit Whether the event is complete and can be sent.
 */
internal data class CalendarEventUiState(
    val servers: List<HADropdownItem<Int>> = emptyList(),
    val showServerSelector: Boolean = false,
    val selectedServerId: Int? = null,
    val calendars: CalendarsState = CalendarsState.Loading,
    val selectedCalendarId: String? = null,
    val draft: CalendarEventDraft? = null,
    val isRangeValid: Boolean = true,
    val isSubmitting: Boolean = false,
    val canSubmit: Boolean = false,
)

/** Calendars of the selected server on which the event can be created. */
internal sealed interface CalendarsState {
    /** The calendars are being retrieved. */
    data object Loading : CalendarsState

    /** The writable calendars of the server, ready to display. */
    data class Loaded(val items: List<HADropdownItem<String>>) : CalendarsState

    /** The server has no calendar accepting new events. */
    data object Empty : CalendarsState

    /** The calendars could not be retrieved. */
    data object Error : CalendarsState

    /** No registered server is recent enough to create calendar events. */
    data object NoSupportedServer : CalendarsState
}

/** One-shot outcomes of adding the event. */
internal sealed interface CalendarEventEffect {
    /** The event was added to the calendar named [calendarName]. */
    data class EventAdded(val calendarName: String) : CalendarEventEffect

    /** Home Assistant could not be reached or refused the event. */
    data object AddFailed : CalendarEventEffect
}

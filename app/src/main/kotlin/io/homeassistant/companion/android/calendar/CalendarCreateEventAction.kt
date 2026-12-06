package io.homeassistant.companion.android.calendar

import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Name of the Home Assistant action creating an event in a calendar entity. */
internal const val CALENDAR_CREATE_EVENT_ACTION = "create_event"

private const val FIELD_ENTITY_ID = "entity_id"
private const val FIELD_SUMMARY = "summary"
private const val FIELD_DESCRIPTION = "description"
private const val FIELD_LOCATION = "location"
private const val FIELD_START_DATE = "start_date"
private const val FIELD_END_DATE = "end_date"
private const val FIELD_START_DATE_TIME = "start_date_time"
private const val FIELD_END_DATE_TIME = "end_date_time"

/**
 * Builds the data of the `calendar.create_event` action adding this event to [entityId].
 *
 * Timed events are sent with the offset of [zone], so Home Assistant keeps the instant the user
 * picked even when its own time zone differs. All-day events are sent as dates with an exclusive
 * end, as Home Assistant expects.
 */
internal fun CalendarEventDraft.toCreateEventData(entityId: String, zone: ZoneId): Map<String, Any?> = buildMap {
    put(FIELD_ENTITY_ID, entityId)
    put(FIELD_SUMMARY, summary.trim())
    description.takeIf { it.isNotBlank() }?.let { put(FIELD_DESCRIPTION, it.trim()) }
    location.takeIf { it.isNotBlank() }?.let { put(FIELD_LOCATION, it.trim()) }
    if (allDay) {
        put(FIELD_START_DATE, startDate.format(DateTimeFormatter.ISO_LOCAL_DATE))
        put(FIELD_END_DATE, endDate.plusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE))
    } else {
        put(FIELD_START_DATE_TIME, startDateTime.atZone(zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
        put(FIELD_END_DATE_TIME, endDateTime.atZone(zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
    }
}

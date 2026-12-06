package io.homeassistant.companion.android.calendar

import android.content.Intent
import android.os.Parcelable
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlinx.parcelize.Parcelize

private const val DEFAULT_EVENT_DURATION_HOURS = 1L
private const val ALL_DAY_INT_TRUE = 1

/**
 * Raw event values carried by an `ACTION_INSERT` intent on [CalendarContract.Events], as sent by
 * other apps through the "add to calendar" contract. Every value is optional.
 *
 * @property beginMillis Start of the event in epoch milliseconds; UTC midnight for all-day events.
 * @property endMillis End of the event in epoch milliseconds; UTC midnight for all-day events.
 */
internal data class CalendarInsertRequest(
    val title: String? = null,
    val description: String? = null,
    val location: String? = null,
    val allDay: Boolean = false,
    val beginMillis: Long? = null,
    val endMillis: Long? = null,
    val hasRecurrence: Boolean = false,
)

/**
 * The event the user is about to add to a Home Assistant calendar, as shown and edited on screen.
 *
 * Start and end are kept as separate dates and times so toggling [allDay] keeps the times picked
 * before. For all-day events [endDate] is inclusive: an event on a single day has the same start
 * and end date.
 *
 * Timed values are local to [zone]. [startOffset] and [endOffset] tell which instant is meant when a
 * local time happens twice, as when daylight saving time ends.
 */
@Parcelize
internal data class CalendarEventDraft(
    val summary: String,
    val description: String,
    val location: String,
    val allDay: Boolean,
    val startDate: LocalDate,
    val startTime: LocalTime,
    val endDate: LocalDate,
    val endTime: LocalTime,
    val zone: ZoneId,
    val startOffset: ZoneOffset,
    val endOffset: ZoneOffset,
    val hasRecurrence: Boolean,
) : Parcelable {
    /** Start of a timed event. */
    val start: ZonedDateTime get() = ZonedDateTime.ofLocal(LocalDateTime.of(startDate, startTime), zone, startOffset)

    /** End of a timed event. */
    val end: ZonedDateTime get() = ZonedDateTime.ofLocal(LocalDateTime.of(endDate, endTime), zone, endOffset)

    /** Whether the event ends after it starts, or on or after its start day when it lasts all day. */
    fun hasValidRange(): Boolean = if (allDay) {
        !endDate.isBefore(startDate)
    } else {
        end.isAfter(start)
    }
}

/** Extracts the event values of an `ACTION_INSERT` calendar intent. */
internal fun Intent.toCalendarInsertRequest(): CalendarInsertRequest = CalendarInsertRequest(
    title = getStringExtra(CalendarContract.Events.TITLE),
    description = getStringExtra(CalendarContract.Events.DESCRIPTION),
    location = getStringExtra(CalendarContract.Events.EVENT_LOCATION),
    // Callers send the flag either as a boolean (documented) or as the column's integer value
    allDay = getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false) ||
        getIntExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, 0) == ALL_DAY_INT_TRUE,
    beginMillis = longExtraOrNull(CalendarContract.EXTRA_EVENT_BEGIN_TIME)
        ?: longExtraOrNull(CalendarContract.Events.DTSTART),
    endMillis = longExtraOrNull(CalendarContract.EXTRA_EVENT_END_TIME)
        ?: longExtraOrNull(CalendarContract.Events.DTEND),
    hasRecurrence = !getStringExtra(CalendarContract.Events.RRULE).isNullOrBlank(),
)

private fun Intent.longExtraOrNull(key: String): Long? = if (hasExtra(key)) getLongExtra(key, 0L) else null

/**
 * Turns the raw request into a complete [CalendarEventDraft], filling the gaps the calling app left:
 * a missing start becomes the next full hour after [now], and a missing or inconsistent end becomes
 * one hour (or one day for all-day events) after the start.
 *
 * Timed values are converted in [zone]. All-day values are UTC midnights per the calendar
 * contract, so they are converted in UTC to keep the intended day.
 */
internal fun CalendarInsertRequest.toDraft(now: Instant, zone: ZoneId): CalendarEventDraft {
    val nextHour = now.atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1)
    val timedStart = beginMillis?.takeIf { !allDay }?.toZonedDateTime(zone) ?: nextHour
    // Compared as instants, local times can be reversed in the hour repeated when daylight saving time ends
    val timedEnd = endMillis?.takeIf { !allDay }?.toZonedDateTime(zone)?.takeIf { it.isAfter(timedStart) }
        ?: timedStart.plusHours(DEFAULT_EVENT_DURATION_HOURS)

    val (startDate, endDate) = if (allDay) {
        val start = beginMillis?.toZonedDateTime(ZoneOffset.UTC)?.toLocalDate() ?: nextHour.toLocalDate()
        // The contract end is exclusive, the draft end is the inclusive last day of the event
        val lastDay = endMillis?.toZonedDateTime(ZoneOffset.UTC)?.toLocalDate()?.minusDays(1)
        start to (lastDay?.takeIf { !it.isBefore(start) } ?: start)
    } else {
        timedStart.toLocalDate() to timedEnd.toLocalDate()
    }

    return CalendarEventDraft(
        summary = title.orEmpty(),
        description = description.orEmpty(),
        location = location.orEmpty(),
        allDay = allDay,
        startDate = startDate,
        startTime = timedStart.toLocalTime(),
        endDate = endDate,
        endTime = timedEnd.toLocalTime(),
        zone = zone,
        startOffset = timedStart.offset,
        endOffset = timedEnd.offset,
        hasRecurrence = hasRecurrence,
    )
}

private fun Long.toZonedDateTime(zone: ZoneId): ZonedDateTime = Instant.ofEpochMilli(this).atZone(zone)

/** An edit the user makes to a [CalendarEventDraft]. */
internal sealed interface CalendarDraftEdit {
    /** Returns [draft] with this edit applied. */
    fun applyTo(draft: CalendarEventDraft): CalendarEventDraft

    data class Summary(val value: String) : CalendarDraftEdit {
        override fun applyTo(draft: CalendarEventDraft) = draft.copy(summary = value)
    }

    data class Description(val value: String) : CalendarDraftEdit {
        override fun applyTo(draft: CalendarEventDraft) = draft.copy(description = value)
    }

    data class Location(val value: String) : CalendarDraftEdit {
        override fun applyTo(draft: CalendarEventDraft) = draft.copy(location = value)
    }

    data class AllDay(val value: Boolean) : CalendarDraftEdit {
        override fun applyTo(draft: CalendarEventDraft) = draft.copy(allDay = value)
    }

    /** Moves the start day, shifting the end by the same number of days to keep the event duration. */
    data class StartDate(val value: LocalDate) : CalendarDraftEdit {
        override fun applyTo(draft: CalendarEventDraft): CalendarEventDraft {
            val shift = ChronoUnit.DAYS.between(draft.startDate, value)
            return draft.copy(startDate = value, endDate = draft.endDate.plusDays(shift))
        }
    }

    data class StartTime(val value: LocalTime) : CalendarDraftEdit {
        override fun applyTo(draft: CalendarEventDraft) = draft.copy(startTime = value)
    }

    data class EndDate(val value: LocalDate) : CalendarDraftEdit {
        override fun applyTo(draft: CalendarEventDraft) = draft.copy(endDate = value)
    }

    data class EndTime(val value: LocalTime) : CalendarDraftEdit {
        override fun applyTo(draft: CalendarEventDraft) = draft.copy(endTime = value)
    }
}

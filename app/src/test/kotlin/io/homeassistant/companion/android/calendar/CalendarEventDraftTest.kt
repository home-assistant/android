package io.homeassistant.companion.android.calendar

import android.content.Intent
import android.provider.CalendarContract
import dagger.hilt.android.testing.HiltTestApplication
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric provides real intents for the extraction tests
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class CalendarEventDraftTest {

    private val zone = ZoneId.of("America/New_York")

    // 2026-12-06 09:20 in New York
    private val now = ZonedDateTime.of(2026, 12, 6, 9, 20, 0, 0, zone).toInstant()

    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int, zone: ZoneId): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `Given a timed request with every value, when converting to a draft, then values are kept in the device zone`() {
        val request = CalendarInsertRequest(
            title = "Dentist",
            description = "Checkup",
            location = "Main Street",
            beginMillis = millis(2026, 12, 8, 10, 0, zone),
            endMillis = millis(2026, 12, 8, 11, 30, zone),
            hasRecurrence = true,
        )

        val draft = request.toDraft(now, zone)

        assertEquals(
            CalendarEventDraft(
                summary = "Dentist",
                description = "Checkup",
                location = "Main Street",
                allDay = false,
                startDate = LocalDate.of(2026, 12, 8),
                startTime = LocalTime.of(10, 0),
                endDate = LocalDate.of(2026, 12, 8),
                endTime = LocalTime.of(11, 30),
                zone = zone,
                startOffset = ZoneOffset.ofHours(-5),
                endOffset = ZoneOffset.ofHours(-5),
                hasRecurrence = true,
            ),
            draft,
        )
    }

    @Test
    fun `Given an empty request, when converting to a draft, then it starts at the next full hour for one hour`() {
        val draft = CalendarInsertRequest().toDraft(now, zone)

        assertEquals("", draft.summary)
        assertEquals(LocalDate.of(2026, 12, 6), draft.startDate)
        assertEquals(LocalTime.of(10, 0), draft.startTime)
        assertEquals(LocalDate.of(2026, 12, 6), draft.endDate)
        assertEquals(LocalTime.of(11, 0), draft.endTime)
        assertFalse(draft.allDay)
    }

    @Test
    fun `Given an end before the start, when converting to a draft, then the end is one hour after the start`() {
        val request = CalendarInsertRequest(
            beginMillis = millis(2026, 12, 8, 23, 30, zone),
            endMillis = millis(2026, 12, 8, 9, 0, zone),
        )

        val draft = request.toDraft(now, zone)

        assertEquals(LocalDate.of(2026, 12, 9), draft.endDate)
        assertEquals(LocalTime.of(0, 30), draft.endTime)
    }

    @Test
    fun `Given an all-day request on UTC midnights, when converting in a negative offset zone, then the days are kept`() {
        val request = CalendarInsertRequest(
            allDay = true,
            beginMillis = Instant.parse("2026-12-24T00:00:00Z").toEpochMilli(),
            endMillis = Instant.parse("2026-12-26T00:00:00Z").toEpochMilli(),
        )

        val draft = request.toDraft(now, zone)

        assertTrue(draft.allDay)
        assertEquals(LocalDate.of(2026, 12, 24), draft.startDate)
        // The contract end is exclusive, the draft end is the last day of the event
        assertEquals(LocalDate.of(2026, 12, 25), draft.endDate)
    }

    @Test
    fun `Given an all-day request without end, when converting to a draft, then it lasts the start day`() {
        val request = CalendarInsertRequest(
            allDay = true,
            beginMillis = Instant.parse("2026-12-24T00:00:00Z").toEpochMilli(),
        )

        val draft = request.toDraft(now, zone)

        assertEquals(LocalDate.of(2026, 12, 24), draft.startDate)
        assertEquals(LocalDate.of(2026, 12, 24), draft.endDate)
    }

    @Test
    fun `Given drafts, when checking the range, then the end must follow the start`() {
        val timed = CalendarInsertRequest().toDraft(now, zone)

        assertTrue(timed.hasValidRange())
        assertFalse(timed.copy(endTime = timed.startTime).hasValidRange())
        assertTrue(timed.copy(allDay = true, endTime = timed.startTime).hasValidRange())
        assertFalse(timed.copy(allDay = true, endDate = timed.startDate.minusDays(1)).hasValidRange())
    }

    @Test
    fun `Given a timed draft, when building the action data, then dates are sent with the zone offset`() {
        val draft = CalendarInsertRequest(
            title = " Dentist ",
            description = "  ",
            location = "Main Street",
            beginMillis = millis(2026, 12, 8, 10, 0, zone),
            endMillis = millis(2026, 12, 8, 11, 0, zone),
        ).toDraft(now, zone)

        val data = draft.toCreateEventData(entityId = "calendar.family")

        assertEquals(
            mapOf(
                "entity_id" to "calendar.family",
                "summary" to "Dentist",
                "location" to "Main Street",
                "start_date_time" to "2026-12-08T10:00:00-05:00",
                "end_date_time" to "2026-12-08T11:00:00-05:00",
            ),
            data,
        )
    }

    @Test
    fun `Given an all-day draft, when building the action data, then dates are sent with an exclusive end`() {
        val draft = CalendarInsertRequest(
            title = "Holidays",
            allDay = true,
            beginMillis = Instant.parse("2026-12-24T00:00:00Z").toEpochMilli(),
            endMillis = Instant.parse("2026-12-26T00:00:00Z").toEpochMilli(),
        ).toDraft(now, zone)

        val data = draft.toCreateEventData(entityId = "calendar.family")

        assertEquals(
            mapOf(
                "entity_id" to "calendar.family",
                "summary" to "Holidays",
                "start_date" to "2026-12-24",
                "end_date" to "2026-12-26",
            ),
            data,
        )
    }

    @Test
    fun `Given a start in the hour repeated when daylight saving time ends, when building the action data, then the instant is kept`() {
        // 06:30 UTC is 01:30 EST, the second 01:30 of the night in New York
        val draft = CalendarInsertRequest(
            title = "Night shift",
            beginMillis = Instant.parse("2026-11-01T06:30:00Z").toEpochMilli(),
            endMillis = Instant.parse("2026-11-01T07:30:00Z").toEpochMilli(),
        ).toDraft(now, zone)

        val data = draft.toCreateEventData(entityId = "calendar.family")

        assertEquals("2026-11-01T01:30:00-05:00", data["start_date_time"])
        assertEquals("2026-11-01T02:30:00-05:00", data["end_date_time"])
    }

    @Test
    fun `Given a range whose local times are reversed by the daylight saving time change, when converting to a draft, then the end is kept`() {
        // 01:45 EDT to 01:15 EST, a valid half hour
        val draft = CalendarInsertRequest(
            beginMillis = Instant.parse("2026-11-01T05:45:00Z").toEpochMilli(),
            endMillis = Instant.parse("2026-11-01T06:15:00Z").toEpochMilli(),
        ).toDraft(now, zone)

        assertTrue(draft.hasValidRange())
        assertEquals(LocalTime.of(1, 15), draft.endTime)
        val data = draft.toCreateEventData(entityId = "calendar.family")
        assertEquals("2026-11-01T01:45:00-04:00", data["start_date_time"])
        assertEquals("2026-11-01T01:15:00-05:00", data["end_date_time"])
    }

    @Test
    fun `Given an insert intent with every extra, when extracting the request, then every value is read`() {
        val intent = insertIntent().apply {
            putExtra(CalendarContract.Events.TITLE, "Dentist")
            putExtra(CalendarContract.Events.DESCRIPTION, "Checkup")
            putExtra(CalendarContract.Events.EVENT_LOCATION, "Main Street")
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 1_000L)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, 2_000L)
            putExtra(CalendarContract.Events.RRULE, "FREQ=WEEKLY")
        }

        assertEquals(
            CalendarInsertRequest(
                title = "Dentist",
                description = "Checkup",
                location = "Main Street",
                allDay = false,
                beginMillis = 1_000L,
                endMillis = 2_000L,
                hasRecurrence = true,
            ),
            intent.toCalendarInsertRequest(),
        )
    }

    @Test
    fun `Given an insert intent without extras, when extracting the request, then every value is absent`() {
        assertEquals(CalendarInsertRequest(), insertIntent().toCalendarInsertRequest())
    }

    @Test
    fun `Given the all-day flag as a boolean or an integer, when extracting the request, then the event lasts all day`() {
        assertTrue(insertIntent().putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true).toCalendarInsertRequest().allDay)
        assertTrue(insertIntent().putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, 1).toCalendarInsertRequest().allDay)
        assertFalse(insertIntent().putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, 0).toCalendarInsertRequest().allDay)
    }

    @Test
    fun `Given a blank recurrence rule, when extracting the request, then the event does not repeat`() {
        val intent = insertIntent().putExtra(CalendarContract.Events.RRULE, " ")

        assertFalse(intent.toCalendarInsertRequest().hasRecurrence)
    }

    @Test
    fun `Given both time extras, when extracting the request, then the begin and end time extras take precedence`() {
        val intent = insertIntent().apply {
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 1_000L)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, 2_000L)
            putExtra(CalendarContract.Events.DTSTART, 3_000L)
            putExtra(CalendarContract.Events.DTEND, 4_000L)
        }

        val request = intent.toCalendarInsertRequest()

        assertEquals(1_000L, request.beginMillis)
        assertEquals(2_000L, request.endMillis)
    }

    @Test
    fun `Given only the event column extras, when extracting the request, then DTSTART and DTEND are used`() {
        val intent = insertIntent().apply {
            putExtra(CalendarContract.Events.DTSTART, 3_000L)
            putExtra(CalendarContract.Events.DTEND, 4_000L)
        }

        val request = intent.toCalendarInsertRequest()

        assertEquals(3_000L, request.beginMillis)
        assertEquals(4_000L, request.endMillis)
    }

    private fun insertIntent(): Intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
}

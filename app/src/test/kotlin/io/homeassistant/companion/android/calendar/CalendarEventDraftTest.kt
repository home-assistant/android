package io.homeassistant.companion.android.calendar

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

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

        val data = draft.toCreateEventData(entityId = "calendar.family", zone = zone)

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

        val data = draft.toCreateEventData(entityId = "calendar.family", zone = zone)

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
}

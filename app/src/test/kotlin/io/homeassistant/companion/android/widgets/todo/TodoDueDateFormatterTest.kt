package io.homeassistant.companion.android.widgets.todo

import android.os.Build
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.util.SdkVersion
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TodoDueDateFormatterTest {

    // 2026-09-17T12:41:35+02:00 (Thursday, CEST)
    private val now: ZonedDateTime = Instant.parse("2026-09-17T10:41:35Z").atZone(ZoneId.of("Europe/Berlin"))

    @Test
    fun `Given null, blank, or invalid due string when formatting then returns null`() {
        assertNull(TodoDueDateFormatter.format(due = null, isCompleted = false, now = now, locale = Locale.US))
        assertNull(TodoDueDateFormatter.format(due = "", isCompleted = false, now = now, locale = Locale.US))
        assertNull(TodoDueDateFormatter.format(due = "   ", isCompleted = false, now = now, locale = Locale.US))
        assertNull(TodoDueDateFormatter.format(due = "not-a-date", isCompleted = false, now = now, locale = Locale.US))
    }

    @Test
    fun `Given date-only due values when formatting on API 28+ then returns HA relative labels and overdue status`() {
        assertDateOnlyCases()
    }

    @Test
    fun `Given date-only due values when formatting on API 24 then returns HA relative labels and overdue status`() {
        SdkVersion.sdkInt = Build.VERSION_CODES.N
        assertDateOnlyCases()
    }

    private fun assertDateOnlyCases() {
        assertEquals(
            FormattedDueDate("Today", isOverdue = false),
            TodoDueDateFormatter.format("2026-09-17", isCompleted = false, now = now, locale = Locale.US),
        )
        assertEquals(
            FormattedDueDate("Yesterday", isOverdue = true),
            TodoDueDateFormatter.format("2026-09-16", isCompleted = false, now = now, locale = Locale.US),
        )
        assertEquals(
            FormattedDueDate("2 days ago", isOverdue = true),
            TodoDueDateFormatter.format("2026-09-15", isCompleted = false, now = now, locale = Locale.US),
        )
        assertEquals(
            FormattedDueDate("Tomorrow", isOverdue = false),
            TodoDueDateFormatter.format("2026-09-18", isCompleted = false, now = now, locale = Locale.US),
        )
        assertEquals(
            FormattedDueDate("Next week", isOverdue = false),
            TodoDueDateFormatter.format("2026-09-24", isCompleted = false, now = now, locale = Locale.US),
        )
        assertEquals(
            FormattedDueDate("Next month", isOverdue = false),
            TodoDueDateFormatter.format("2026-10-17", isCompleted = false, now = now, locale = Locale.US),
        )
        assertEquals(
            FormattedDueDate("Next year", isOverdue = false),
            TodoDueDateFormatter.format("2027-09-17", isCompleted = false, now = now, locale = Locale.US),
        )
        assertEquals(
            FormattedDueDate("Last year", isOverdue = true),
            TodoDueDateFormatter.format("2025-09-17", isCompleted = false, now = now, locale = Locale.US),
        )
    }

    @Test
    fun `Given datetime due values when formatting on API 28+ then uses absolute time only for today`() {
        assertDateTimeCases()
    }

    @Test
    fun `Given datetime due values when formatting on API 24 then uses absolute time only for today`() {
        SdkVersion.sdkInt = Build.VERSION_CODES.N
        assertDateTimeCases()
    }

    private fun assertDateTimeCases() {
        // Same day in 24-hour format (13:41+01:00 == 14:41+02:00)
        assertEquals(
            FormattedDueDate("Today, 14:41", isOverdue = false),
            TodoDueDateFormatter.format(
                due = "2026-09-17T13:41:35+01:00",
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
        // Same day overdue in 24-hour format (09:41+01:00 == 10:41+02:00)
        assertEquals(
            FormattedDueDate("Today, 10:41", isOverdue = true),
            TodoDueDateFormatter.format(
                due = "2026-09-17T09:41:35+01:00",
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
        // Same day in 12-hour format
        val twelveHourResult = TodoDueDateFormatter.format(
            due = "2026-09-17T13:41:35+01:00",
            isCompleted = false,
            now = now,
            locale = Locale.US,
            is24Hour = false,
        )
        assertNotNull(twelveHourResult)
        assertFalse(twelveHourResult!!.isOverdue)
        assertEquals("Today, 2:41 PM", twelveHourResult.text.replace('\u202F', ' '))

        // Same day without timezone offset (local time in zone)
        assertEquals(
            FormattedDueDate("Today, 14:41", isOverdue = false),
            TodoDueDateFormatter.format(
                due = "2026-09-17T14:41:35",
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
        // Other days omit the clock time and use relative date labels
        assertEquals(
            FormattedDueDate("Tomorrow", isOverdue = false),
            TodoDueDateFormatter.format(
                due = "2026-09-18T09:30:00+02:00",
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
        assertEquals(
            FormattedDueDate("Yesterday", isOverdue = true),
            TodoDueDateFormatter.format(
                due = "2026-09-16T23:00:00+02:00",
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
        assertEquals(
            FormattedDueDate("2 days ago", isOverdue = true),
            TodoDueDateFormatter.format(
                due = "2026-09-15T18:00:00+02:00",
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
    }

    @Test
    fun `Given completed item with past due date when formatting then returns label without overdue flag`() {
        val dateOnlyResult = TodoDueDateFormatter.format(
            due = "2026-09-15",
            isCompleted = true,
            now = now,
            locale = Locale.US,
        )
        assertEquals(FormattedDueDate("2 days ago", isOverdue = false), dateOnlyResult)

        val dateTimeResult = TodoDueDateFormatter.format(
            due = "2026-09-17T09:41:35+01:00",
            isCompleted = true,
            now = now,
            locale = Locale.US,
            is24Hour = true,
        )
        assertEquals(FormattedDueDate("Today, 10:41", isOverdue = false), dateTimeResult)
    }

    @Test
    fun `Given non-English locales when formatting then returns translated strings`() {
        assertNonEnglishLocales()
        SdkVersion.sdkInt = Build.VERSION_CODES.N
        assertNonEnglishLocales()
    }

    private fun assertNonEnglishLocales() {
        val germanToday = TodoDueDateFormatter.format("2026-09-17", false, now, Locale.GERMAN)
        assertEquals(FormattedDueDate("Heute", isOverdue = false), germanToday)

        val germanTodayTime = TodoDueDateFormatter.format(
            due = "2026-09-17T13:41:35+01:00",
            isCompleted = false,
            now = now,
            locale = Locale.GERMAN,
            is24Hour = true,
        )
        assertEquals(FormattedDueDate("Heute, 14:41", isOverdue = false), germanTodayTime)

        val frenchToday = TodoDueDateFormatter.format("2026-09-17", false, now, Locale.FRENCH)
        assertNotNull(frenchToday)
        assertFalse(frenchToday!!.isOverdue)
        assertTrue(frenchToday.text.startsWith("Aujourd"))

        val dutchPast = TodoDueDateFormatter.format("2026-09-16", false, now, Locale.forLanguageTag("nl"))
        assertEquals(FormattedDueDate("Gisteren", isOverdue = true), dutchPast)
    }
}

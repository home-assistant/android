package io.homeassistant.companion.android.widgets.todo

import android.os.Build
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.util.SdkVersion
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.time.Instant
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TodoDueDateFormatterTest {

    // 2026-09-17T12:41:35 in the system's default time zone
    private val zoneId: ZoneId = ZoneId.systemDefault()
    private val nowZoned: ZonedDateTime = LocalDateTime.of(2026, 9, 17, 12, 41, 35).atZone(zoneId)
    private val now: Instant = nowZoned.toInstant().let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }

    // Offset 1 hour away from the system zone to verify inputs with another offset convert to local time
    private val differentOffset: ZoneOffset = if (nowZoned.offset.totalSeconds >= 0) {
        ZoneOffset.ofTotalSeconds(nowZoned.offset.totalSeconds - 3600)
    } else {
        ZoneOffset.ofTotalSeconds(nowZoned.offset.totalSeconds + 3600)
    }

    @Test
    fun `Given null, blank, or invalid due string when formatting then returns null`() {
        assertNull(TodoDueDateFormatter.format(due = null, isCompleted = false, now = now, locale = Locale.US, is24Hour = true))
        assertNull(TodoDueDateFormatter.format(due = "", isCompleted = false, now = now, locale = Locale.US, is24Hour = true))
        assertNull(TodoDueDateFormatter.format(due = "   ", isCompleted = false, now = now, locale = Locale.US, is24Hour = true))
        assertNull(TodoDueDateFormatter.format(due = "not-a-date", isCompleted = false, now = now, locale = Locale.US, is24Hour = true))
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
            TodoDueDateFormatter.format("2026-09-17", isCompleted = false, now = now, locale = Locale.US, is24Hour = true),
        )
        assertEquals(
            FormattedDueDate("Yesterday", isOverdue = true),
            TodoDueDateFormatter.format("2026-09-16", isCompleted = false, now = now, locale = Locale.US, is24Hour = true),
        )
        assertEquals(
            FormattedDueDate("2 days ago", isOverdue = true),
            TodoDueDateFormatter.format("2026-09-15", isCompleted = false, now = now, locale = Locale.US, is24Hour = true),
        )
        assertEquals(
            FormattedDueDate("Tomorrow", isOverdue = false),
            TodoDueDateFormatter.format("2026-09-18", isCompleted = false, now = now, locale = Locale.US, is24Hour = true),
        )
        assertEquals(
            FormattedDueDate("Next week", isOverdue = false),
            TodoDueDateFormatter.format("2026-09-24", isCompleted = false, now = now, locale = Locale.US, is24Hour = true),
        )
        assertEquals(
            FormattedDueDate("Next month", isOverdue = false),
            TodoDueDateFormatter.format("2026-10-17", isCompleted = false, now = now, locale = Locale.US, is24Hour = true),
        )
        assertEquals(
            FormattedDueDate("Next year", isOverdue = false),
            TodoDueDateFormatter.format("2027-09-17", isCompleted = false, now = now, locale = Locale.US, is24Hour = true),
        )
        assertEquals(
            FormattedDueDate("Last year", isOverdue = true),
            TodoDueDateFormatter.format("2025-09-17", isCompleted = false, now = now, locale = Locale.US, is24Hour = true),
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
        // Same day in 24-hour format (different offset converted to system zone == 14:41)
        assertEquals(
            FormattedDueDate("Today, 14:41", isOverdue = false),
            TodoDueDateFormatter.format(
                due = nowZoned.withHour(14).toOffsetDateTime().withOffsetSameInstant(differentOffset).toString(),
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
        // Same day overdue in 24-hour format (different offset converted to system zone == 10:41)
        assertEquals(
            FormattedDueDate("Today, 10:41", isOverdue = true),
            TodoDueDateFormatter.format(
                due = nowZoned.withHour(10).toOffsetDateTime().withOffsetSameInstant(differentOffset).toString(),
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
        // Same day in 12-hour format
        val twelveHourResult = TodoDueDateFormatter.format(
            due = nowZoned.withHour(14).toOffsetDateTime().withOffsetSameInstant(differentOffset).toString(),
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
                due = nowZoned.plusDays(1).withHour(9).withMinute(30).withSecond(0).toOffsetDateTime().toString(),
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
        assertEquals(
            FormattedDueDate("Yesterday", isOverdue = true),
            TodoDueDateFormatter.format(
                due = nowZoned.minusDays(1).withHour(23).withMinute(0).withSecond(0).toOffsetDateTime().toString(),
                isCompleted = false,
                now = now,
                locale = Locale.US,
                is24Hour = true,
            ),
        )
        assertEquals(
            FormattedDueDate("2 days ago", isOverdue = true),
            TodoDueDateFormatter.format(
                due = nowZoned.minusDays(2).withHour(18).withMinute(0).withSecond(0).toOffsetDateTime().toString(),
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
            is24Hour = true,
        )
        assertEquals(FormattedDueDate("2 days ago", isOverdue = false), dateOnlyResult)

        val dateTimeResult = TodoDueDateFormatter.format(
            due = nowZoned.withHour(10).toOffsetDateTime().withOffsetSameInstant(differentOffset).toString(),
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
        val germanToday = TodoDueDateFormatter.format("2026-09-17", false, now, Locale.GERMAN, is24Hour = true)
        assertEquals(FormattedDueDate("Heute", isOverdue = false), germanToday)

        val germanTodayTime = TodoDueDateFormatter.format(
            due = nowZoned.withHour(14).toOffsetDateTime().withOffsetSameInstant(differentOffset).toString(),
            isCompleted = false,
            now = now,
            locale = Locale.GERMAN,
            is24Hour = true,
        )
        assertEquals(FormattedDueDate("Heute, 14:41", isOverdue = false), germanTodayTime)

        val frenchToday = TodoDueDateFormatter.format("2026-09-17", false, now, Locale.FRENCH, is24Hour = true)
        assertNotNull(frenchToday)
        assertFalse(frenchToday!!.isOverdue)
        assertTrue(frenchToday.text.startsWith("Aujourd"))

        val dutchPast = TodoDueDateFormatter.format("2026-09-16", false, now, Locale.forLanguageTag("nl"), is24Hour = true)
        assertEquals(FormattedDueDate("Gisteren", isOverdue = true), dutchPast)

        val persianLocale = Locale.forLanguageTag("fa")
        val persianTodayTime = TodoDueDateFormatter.format(
            due = nowZoned.withHour(14).toOffsetDateTime().withOffsetSameInstant(differentOffset).toString(),
            isCompleted = false,
            now = now,
            locale = persianLocale,
            is24Hour = true,
        )
        assertNotNull(persianTodayTime)
        assertFalse(persianTodayTime!!.isOverdue)
        assertTrue(persianTodayTime.text.contains("۱۴:۴۱"), "Expected localized digits in '${persianTodayTime.text}'")
    }

    @Test
    fun `Given dates across unit selection boundaries when formatting on API 28+ then uses expected relative unit`() {
        assertUnitSelectionBoundaries()
    }

    @Test
    fun `Given dates across unit selection boundaries when formatting on API 24 then uses expected relative unit`() {
        SdkVersion.sdkInt = Build.VERSION_CODES.N
        assertUnitSelectionBoundaries()
    }

    private fun assertUnitSelectionBoundaries() {
        // months == 0 week fallback (4 weeks within same calendar month)
        assertEquals(
            FormattedDueDate("In 4 weeks", isOverdue = false),
            TodoDueDateFormatter.format("2026-09-30", false, instantIn2026(9, 1), Locale.US, is24Hour = true),
        )
        // years == 0 month branch (11 months within same calendar year)
        assertEquals(
            FormattedDueDate("In 11 months", isOverdue = false),
            TodoDueDateFormatter.format("2026-12-20", false, instantIn2026(1, 5), Locale.US, is24Hour = true),
        )
        // weeks == 0 with >= 5 days in a Monday-first locale
        assertEquals(
            FormattedDueDate("In 5 days", isOverdue = false),
            TodoDueDateFormatter.format("2026-09-19", false, instantIn2026(9, 14), Locale.UK, is24Hour = true),
        )
        // Locale-dependent week start: Monday -> Sunday crosses week boundary in US, stays same week in Germany
        assertEquals(
            FormattedDueDate("Next week", isOverdue = false),
            TodoDueDateFormatter.format("2026-09-20", false, instantIn2026(9, 14), Locale.US, is24Hour = true),
        )
        assertEquals(
            FormattedDueDate("In 6 Tagen", isOverdue = false),
            TodoDueDateFormatter.format("2026-09-20", false, instantIn2026(9, 14), Locale.GERMANY, is24Hour = true),
        )
        // Year boundary: December -> January uses month, not year
        assertEquals(
            FormattedDueDate("Next month", isOverdue = false),
            TodoDueDateFormatter.format("2027-01-15", false, instantIn2026(12, 15), Locale.US, is24Hour = true),
        )
    }

    private fun instantIn2026(month: Int, day: Int): Instant {
        return LocalDateTime.of(2026, month, day, 12, 0, 0)
            .atZone(zoneId)
            .toInstant()
            .let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }
    }
}

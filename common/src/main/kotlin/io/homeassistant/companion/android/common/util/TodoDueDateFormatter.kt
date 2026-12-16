package io.homeassistant.companion.android.common.util

import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.RelativeDateTimeFormatter.AbsoluteUnit
import android.icu.text.RelativeDateTimeFormatter.Direction
import android.icu.text.RelativeDateTimeFormatter.RelativeDateTimeUnit
import android.icu.text.RelativeDateTimeFormatter.RelativeUnit
import android.icu.util.ULocale
import android.os.Build
import android.text.format.DateFormat
import androidx.annotation.RequiresApi
import java.time.Instant as JavaInstant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.DecimalStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs
import kotlin.time.Instant
import timber.log.Timber

// Thresholds matching Home Assistant frontend's select-unit.ts
private const val DAYS_THRESHOLD = 5
private const val WEEKS_THRESHOLD = 4
private const val MONTHS_THRESHOLD = 11

private const val SKELETON_TIME_24H = "Hm"
private const val SKELETON_TIME_12H = "hm"

/** A localized due date label and whether the to-do item is overdue. */
data class FormattedDueDate(val text: String, val isOverdue: Boolean)

private sealed interface ParsedDue {
    data class DateOnly(val date: LocalDate) : ParsedDue
    data class DateTime(val instant: JavaInstant) : ParsedDue
}

private enum class RelativeTimeUnit(val icuRelativeUnit: RelativeUnit, val icuAbsoluteUnit: AbsoluteUnit) {
    DAY(RelativeUnit.DAYS, AbsoluteUnit.DAY),
    WEEK(RelativeUnit.WEEKS, AbsoluteUnit.WEEK),
    MONTH(RelativeUnit.MONTHS, AbsoluteUnit.MONTH),
    YEAR(RelativeUnit.YEARS, AbsoluteUnit.YEAR),
    ;

    @RequiresApi(Build.VERSION_CODES.P)
    fun toIcuDateTimeUnit(): RelativeDateTimeUnit = when (this) {
        DAY -> RelativeDateTimeUnit.DAY
        WEEK -> RelativeDateTimeUnit.WEEK
        MONTH -> RelativeDateTimeUnit.MONTH
        YEAR -> RelativeDateTimeUnit.YEAR
    }
}

private data class RelativeAmount(val value: Int, val unit: RelativeTimeUnit) {
    fun format(formatter: RelativeDateTimeFormatter): String {
        return if (SdkVersion.isAtLeast(Build.VERSION_CODES.P)) {
            formatter.format(value.toDouble(), unit.toIcuDateTimeUnit())
        } else {
            formatAbsolutePreApi28(formatter).takeUnless { it.isNullOrEmpty() }
                ?: formatter.format(
                    abs(value).toDouble(),
                    if (value < 0) Direction.LAST else Direction.NEXT,
                    unit.icuRelativeUnit,
                )
        }
    }

    private fun formatAbsolutePreApi28(formatter: RelativeDateTimeFormatter): String? {
        val direction = when (value) {
            0 -> Direction.THIS
            -1 -> Direction.LAST
            1 -> Direction.NEXT
            -2 -> Direction.LAST_2
            2 -> Direction.NEXT_2
            else -> null
        }
        return direction?.let { dir -> formatter.format(dir, unit.icuAbsoluteUnit) }
    }
}

/** Formats Home Assistant to-do item due dates into localized labels matching the frontend. */
object TodoDueDateFormatter {

    /**
     * Formats a Home Assistant to-do item's ISO-8601 [due] string into a localized label
     * (e.g., "Today", "Today, 14:00", "2 days ago", "Next month") and determines whether it is overdue.
     *
     * Datetime values falling on the current day include the localized clock time (respecting [is24Hour]);
     * all other dates use relative calendar labels.
     *
     * Returns `null` when [due] is null, blank, or cannot be parsed.
     */
    fun format(
        due: String?,
        isCompleted: Boolean,
        now: Instant,
        locale: Locale,
        is24Hour: Boolean,
    ): FormattedDueDate? {
        val zoneId = ZoneId.systemDefault()
        val parsed = due?.takeIf { it.isNotBlank() }?.let { parseDue(it, zoneId) } ?: return null
        val nowInstant = JavaInstant.ofEpochSecond(now.epochSeconds, now.nanosecondsOfSecond.toLong())
        val today = nowInstant.atZone(zoneId).toLocalDate()

        val isOverdue = !isCompleted &&
            when (parsed) {
                is ParsedDue.DateOnly -> parsed.date.isBefore(today)
                is ParsedDue.DateTime -> parsed.instant.isBefore(nowInstant)
            }

        val formatter = RelativeDateTimeFormatter.getInstance(
            ULocale.forLocale(locale),
            null,
            RelativeDateTimeFormatter.Style.LONG,
            DisplayContext.CAPITALIZATION_FOR_BEGINNING_OF_SENTENCE,
        )

        val text = when (parsed) {
            is ParsedDue.DateOnly -> selectCalendarAmount(parsed.date, today, locale).format(formatter)
            is ParsedDue.DateTime -> {
                val dueDateTime = parsed.instant.atZone(zoneId)
                val dueDate = dueDateTime.toLocalDate()
                val dateText = selectCalendarAmount(dueDate, today, locale).format(formatter)
                if (dueDate == today) {
                    formatter.combineDateAndTime(
                        dateText,
                        formatTime(dueDateTime.toLocalTime(), locale, is24Hour),
                    )
                } else {
                    dateText
                }
            }
        }
        return FormattedDueDate(text = text, isOverdue = isOverdue)
    }

    private fun parseDue(due: String, zoneId: ZoneId): ParsedDue? = try {
        if ('T' in due) {
            val instant = try {
                ZonedDateTime.parse(due).toInstant()
            } catch (_: DateTimeParseException) {
                LocalDateTime.parse(due).atZone(zoneId).toInstant()
            }
            ParsedDue.DateTime(instant)
        } else {
            ParsedDue.DateOnly(LocalDate.parse(due))
        }
    } catch (e: DateTimeParseException) {
        Timber.w(e, "Failed to parse to-do item due date")
        null
    }

    private fun selectCalendarAmount(dueDate: LocalDate, today: LocalDate, locale: Locale): RelativeAmount {
        val days = ChronoUnit.DAYS.between(today, dueDate).toInt()
        return if (abs(days) < DAYS_THRESHOLD) {
            RelativeAmount(days, RelativeTimeUnit.DAY)
        } else {
            selectWeekOrLargerAmount(dueDate, today, days, locale)
        }
    }

    private fun selectWeekOrLargerAmount(
        dueDate: LocalDate,
        today: LocalDate,
        days: Int,
        locale: Locale,
    ): RelativeAmount {
        val firstDayOfWeek = WeekFields.of(locale).firstDayOfWeek
        val dueWeekStart = dueDate.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
        val todayWeekStart = today.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
        val weeks = ChronoUnit.WEEKS.between(todayWeekStart, dueWeekStart).toInt()
        val years = dueDate.year - today.year
        val months = ChronoUnit.MONTHS.between(YearMonth.from(today), YearMonth.from(dueDate)).toInt()
        return when {
            weeks == 0 -> RelativeAmount(days, RelativeTimeUnit.DAY)
            abs(weeks) < WEEKS_THRESHOLD || months == 0 -> RelativeAmount(weeks, RelativeTimeUnit.WEEK)
            abs(months) < MONTHS_THRESHOLD || years == 0 -> RelativeAmount(months, RelativeTimeUnit.MONTH)
            else -> RelativeAmount(years, RelativeTimeUnit.YEAR)
        }
    }

    private fun formatTime(dueTime: LocalTime, locale: Locale, is24Hour: Boolean): String {
        val skeleton = if (is24Hour) SKELETON_TIME_24H else SKELETON_TIME_12H
        val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
        return dueTime.format(DateTimeFormatter.ofPattern(pattern, locale).withDecimalStyle(DecimalStyle.of(locale)))
    }
}

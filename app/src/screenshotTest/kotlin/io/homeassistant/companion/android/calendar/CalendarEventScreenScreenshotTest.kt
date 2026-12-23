package io.homeassistant.companion.android.calendar

import androidx.compose.runtime.Composable
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.util.compose.HAPreviews

class CalendarEventScreenScreenshotTest {

    @Composable
    private fun Content(state: CalendarEventUiState) {
        HAThemeForPreview {
            CalendarEventContent(
                state = state,
                onClose = {},
                onServerSelected = {},
                onCalendarSelected = {},
                onDraftEdited = {},
                onSubmit = {},
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `CalendarEventScreen loaded`() {
        Content(previewCalendarEventState)
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `CalendarEventScreen loading`() {
        Content(
            previewCalendarEventState.copy(calendars = CalendarsState.Loading, selectedCalendarId = null, canSubmit = false),
        )
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `CalendarEventScreen empty`() {
        Content(
            previewCalendarEventState.copy(calendars = CalendarsState.Empty, selectedCalendarId = null, canSubmit = false),
        )
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `CalendarEventScreen invalid range`() {
        Content(previewCalendarEventState.copy(isRangeValid = false, canSubmit = false))
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `CalendarEventScreen no supported server`() {
        Content(CalendarEventUiState(calendars = CalendarsState.NoSupportedServer))
    }
}

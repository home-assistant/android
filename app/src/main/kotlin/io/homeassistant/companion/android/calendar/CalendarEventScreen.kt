package io.homeassistant.companion.android.calendar

import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAAccentButton
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.composable.HADropdownMenu
import io.homeassistant.companion.android.common.compose.composable.HAHint
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.composable.HAPlainButton
import io.homeassistant.companion.android.common.compose.composable.HASwitch
import io.homeassistant.companion.android.common.compose.composable.HATextField
import io.homeassistant.companion.android.common.compose.composable.HATopBar
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.widgets.configure.formControlWidth
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val DESCRIPTION_MIN_LINES = 3
private const val SKELETON_TIME_24H = "Hm"
private const val SKELETON_TIME_12H = "hm"

/**
 * Stateful entry point connecting [CalendarEventViewModel] to [CalendarEventContent]. Failures are
 * shown in a Snackbar, a successful addition is reported through [onEventAdded].
 */
@SuppressLint("ComposeViewModelForwarding")
@Composable
internal fun CalendarEventScreen(
    viewModel: CalendarEventViewModel,
    onEventAdded: (calendarName: String) -> Unit,
    onClose: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is CalendarEventEffect.EventAdded -> onEventAdded(effect.calendarName)
                CalendarEventEffect.AddFailed ->
                    snackbarHostState.showSnackbar(resources.getString(commonR.string.calendar_event_add_error))
            }
        }
    }

    CalendarEventContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onClose = onClose,
        onServerSelected = viewModel::onServerSelected,
        onCalendarSelected = viewModel::onCalendarSelected,
        onDraftEdited = viewModel::onDraftEdited,
        onSubmit = viewModel::onSubmit,
    )
}

/** Stateless screen previewing and editing the event before adding it to a Home Assistant calendar. */
@Composable
internal fun CalendarEventContent(
    state: CalendarEventUiState,
    onClose: () -> Unit,
    onServerSelected: (Int) -> Unit,
    onCalendarSelected: (String) -> Unit,
    onDraftEdited: (CalendarDraftEdit) -> Unit,
    onSubmit: () -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    Scaffold(
        topBar = {
            HATopBar(
                title = { Text(stringResource(commonR.string.calendar_event_title)) },
                onCloseClick = onClose,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(contentPadding)
                .padding(HADimens.SPACE4)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
        ) {
            if (state.calendars == CalendarsState.NoSupportedServer) {
                HAHint(
                    text = stringResource(commonR.string.calendar_event_unsupported),
                    modifier = Modifier.formControlWidth(),
                )
                return@Column
            }
            if (state.showServerSelector) {
                HADropdownMenu(
                    items = state.servers,
                    selectedKey = state.selectedServerId,
                    onItemSelected = onServerSelected,
                    label = stringResource(commonR.string.server_select),
                    modifier = Modifier.formControlWidth(),
                    enabled = !state.isSubmitting,
                )
            }
            CalendarSelector(
                calendars = state.calendars,
                selectedCalendarId = state.selectedCalendarId,
                enabled = !state.isSubmitting,
                onCalendarSelected = onCalendarSelected,
            )
            state.draft?.let { draft ->
                EventFields(
                    draft = draft,
                    isRangeValid = state.isRangeValid,
                    enabled = !state.isSubmitting,
                    onDraftEdited = onDraftEdited,
                )
            }
            SubmitButton(isSubmitting = state.isSubmitting, enabled = state.canSubmit, onSubmit = onSubmit)
        }
    }
}

@Composable
private fun CalendarSelector(
    calendars: CalendarsState,
    selectedCalendarId: String?,
    enabled: Boolean,
    onCalendarSelected: (String) -> Unit,
) {
    when (calendars) {
        CalendarsState.Loading -> HALoading()
        is CalendarsState.Loaded -> HADropdownMenu(
            items = calendars.items,
            selectedKey = selectedCalendarId,
            onItemSelected = onCalendarSelected,
            label = stringResource(commonR.string.calendar_event_calendar),
            modifier = Modifier.formControlWidth(),
            enabled = enabled,
        )
        CalendarsState.Empty -> HAHint(
            text = stringResource(commonR.string.calendar_event_no_calendars),
            modifier = Modifier.formControlWidth(),
        )
        CalendarsState.Error -> HAHint(
            text = stringResource(commonR.string.calendar_event_load_error),
            modifier = Modifier.formControlWidth(),
        )
        CalendarsState.NoSupportedServer -> Unit // Handled by the whole screen
    }
}

@Composable
private fun ColumnScope.EventFields(
    draft: CalendarEventDraft,
    isRangeValid: Boolean,
    enabled: Boolean,
    onDraftEdited: (CalendarDraftEdit) -> Unit,
) {
    HATextField(
        value = draft.summary,
        onValueChange = { onDraftEdited(CalendarDraftEdit.Summary(it)) },
        label = { Text(stringResource(commonR.string.calendar_event_summary)) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = ImeAction.Next,
        ),
        modifier = Modifier.formControlWidth(),
    )
    AllDayRow(allDay = draft.allDay, enabled = enabled, onAllDayChanged = {
        onDraftEdited(CalendarDraftEdit.AllDay(it))
    })
    DateTimeRow(
        label = stringResource(commonR.string.calendar_event_start),
        date = draft.startDate,
        time = draft.startTime.takeUnless { draft.allDay },
        enabled = enabled,
        onDateChanged = { onDraftEdited(CalendarDraftEdit.StartDate(it)) },
        onTimeChanged = { onDraftEdited(CalendarDraftEdit.StartTime(it)) },
    )
    DateTimeRow(
        label = stringResource(commonR.string.calendar_event_end),
        date = draft.endDate,
        time = draft.endTime.takeUnless { draft.allDay },
        enabled = enabled,
        onDateChanged = { onDraftEdited(CalendarDraftEdit.EndDate(it)) },
        onTimeChanged = { onDraftEdited(CalendarDraftEdit.EndTime(it)) },
    )
    EventWarnings(isRangeValid = isRangeValid, hasRecurrence = draft.hasRecurrence)
    HATextField(
        value = draft.location,
        onValueChange = { onDraftEdited(CalendarDraftEdit.Location(it)) },
        label = { Text(stringResource(commonR.string.calendar_event_location)) },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.formControlWidth(),
    )
    HATextField(
        value = draft.description,
        onValueChange = { onDraftEdited(CalendarDraftEdit.Description(it)) },
        label = { Text(stringResource(commonR.string.calendar_event_description)) },
        minLines = DESCRIPTION_MIN_LINES,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.formControlWidth(),
    )
}

@Composable
private fun ColumnScope.EventWarnings(isRangeValid: Boolean, hasRecurrence: Boolean) {
    if (!isRangeValid) {
        Text(
            text = stringResource(commonR.string.calendar_event_invalid_range),
            style = HATextStyle.BodyMedium,
            color = LocalHAColorScheme.current.colorFillDangerLoudResting,
            modifier = Modifier.formControlWidth(),
        )
    }
    if (hasRecurrence) {
        HAHint(
            text = stringResource(commonR.string.calendar_event_recurrence_not_supported),
            modifier = Modifier.formControlWidth(),
        )
    }
}

@Composable
private fun AllDayRow(allDay: Boolean, enabled: Boolean, onAllDayChanged: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .formControlWidth()
            .toggleable(value = allDay, enabled = enabled, role = Role.Switch, onValueChange = onAllDayChanged),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(commonR.string.calendar_event_all_day),
            style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
            color = LocalHAColorScheme.current.colorTextPrimary,
            modifier = Modifier.weight(1f),
        )
        // The whole row is toggleable, the switch only reflects the state
        HASwitch(checked = allDay, onCheckedChange = null, enabled = enabled)
    }
}

/** Row showing a date, and a time when [time] is set, each opening a picker when clicked. */
@Composable
private fun DateTimeRow(
    label: String,
    date: LocalDate,
    time: LocalTime?,
    enabled: Boolean,
    onDateChanged: (LocalDate) -> Unit,
    onTimeChanged: (LocalTime) -> Unit,
) {
    val context = LocalContext.current
    val dateFormatter = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    val is24Hour = DateFormat.is24HourFormat(context)
    val locale = LocalConfiguration.current.locales[0]
    val timeFormatter = remember(is24Hour, locale) {
        // Follows the 12 or 24-hour setting of the device, like the time picker
        val pattern = DateFormat.getBestDateTimePattern(locale, if (is24Hour) SKELETON_TIME_24H else SKELETON_TIME_12H)
        DateTimeFormatter.ofPattern(pattern, locale)
    }
    Row(modifier = Modifier.formControlWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
            color = LocalHAColorScheme.current.colorTextPrimary,
            modifier = Modifier.weight(1f),
        )
        HAPlainButton(
            text = date.format(dateFormatter),
            enabled = enabled,
            onClick = {
                DatePickerDialog(
                    context,
                    { _, year, month, dayOfMonth ->
                        // DatePickerDialog months are 0-based
                        onDateChanged(LocalDate.of(year, month + 1, dayOfMonth))
                    },
                    date.year,
                    date.monthValue - 1,
                    date.dayOfMonth,
                ).show()
            },
        )
        if (time != null) {
            HAPlainButton(
                text = time.format(timeFormatter),
                enabled = enabled,
                onClick = {
                    TimePickerDialog(
                        context,
                        { _, hour, minute -> onTimeChanged(LocalTime.of(hour, minute)) },
                        time.hour,
                        time.minute,
                        is24Hour,
                    ).show()
                },
            )
        }
    }
}

@Composable
private fun SubmitButton(isSubmitting: Boolean, enabled: Boolean, onSubmit: () -> Unit) {
    if (isSubmitting) {
        HALoading()
    } else {
        HAAccentButton(
            text = stringResource(commonR.string.calendar_event_add),
            onClick = onSubmit,
            enabled = enabled,
            modifier = Modifier.formControlWidth(),
        )
    }
}

private val previewDraft = CalendarEventDraft(
    summary = "Dentist appointment",
    description = "Bring the insurance card",
    location = "12 Main Street",
    allDay = false,
    startDate = LocalDate.of(2026, 12, 8),
    startTime = LocalTime.of(10, 0),
    endDate = LocalDate.of(2026, 12, 8),
    endTime = LocalTime.of(11, 0),
    zone = ZoneOffset.UTC,
    startOffset = ZoneOffset.UTC,
    endOffset = ZoneOffset.UTC,
    hasRecurrence = true,
)

/** State shown by the previews and screenshot tests, an event ready to be added. */
internal val previewCalendarEventState = CalendarEventUiState(
    servers = listOf(HADropdownItem(key = 1, label = "Home"), HADropdownItem(key = 2, label = "Cabin")),
    showServerSelector = true,
    selectedServerId = 1,
    calendars = CalendarsState.Loaded(listOf(HADropdownItem(key = "calendar.family", label = "Family"))),
    selectedCalendarId = "calendar.family",
    draft = previewDraft,
    canSubmit = true,
)

@Preview
@Composable
private fun CalendarEventContentPreview() {
    HAThemeForPreview {
        CalendarEventContent(
            state = previewCalendarEventState,
            onClose = {},
            onServerSelected = {},
            onCalendarSelected = {},
            onDraftEdited = {},
            onSubmit = {},
        )
    }
}

@Preview
@Composable
private fun CalendarEventContentEmptyPreview() {
    HAThemeForPreview {
        CalendarEventContent(
            state = previewCalendarEventState.copy(
                calendars = CalendarsState.Empty,
                selectedCalendarId = null,
                canSubmit = false,
            ),
            onClose = {},
            onServerSelected = {},
            onCalendarSelected = {},
            onDraftEdited = {},
            onSubmit = {},
        )
    }
}

@Preview
@Composable
private fun CalendarEventContentUnsupportedPreview() {
    HAThemeForPreview {
        CalendarEventContent(
            state = CalendarEventUiState(calendars = CalendarsState.NoSupportedServer),
            onClose = {},
            onServerSelected = {},
            onCalendarSelected = {},
            onDraftEdited = {},
            onSubmit = {},
        )
    }
}

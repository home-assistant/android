package io.homeassistant.companion.android.calendar

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.testing.unit.stringResource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class CalendarEventScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val state = previewCalendarEventState.copy(
        calendars = CalendarsState.Loaded(
            listOf(
                HADropdownItem(key = "calendar.family", label = "Family"),
                HADropdownItem(key = "calendar.work", label = "Work"),
            ),
        ),
    )

    private val selectedServers = mutableListOf<Int>()
    private val selectedCalendars = mutableListOf<String>()
    private val edits = mutableListOf<CalendarDraftEdit>()
    private var submitCount = 0
    private var closeCount = 0

    private fun setContent(state: CalendarEventUiState) {
        composeTestRule.setContent {
            HATheme {
                CalendarEventContent(
                    state = state,
                    onClose = { closeCount++ },
                    onServerSelected = { selectedServers += it },
                    onCalendarSelected = { selectedCalendars += it },
                    onDraftEdited = { edits += it },
                    onSubmit = { submitCount++ },
                )
            }
        }
    }

    @Test
    fun `Given two servers when selecting the other one then onServerSelected is invoked with it`() {
        setContent(state)

        composeTestRule.onNodeWithText("Home").performClick()
        composeTestRule.onNodeWithText("Cabin").performClick()

        assertEquals(listOf(2), selectedServers)
    }

    @Test
    fun `Given calendars when selecting another one then onCalendarSelected is invoked with it`() {
        setContent(state)

        composeTestRule.onNodeWithText("Family").performClick()
        composeTestRule.onNodeWithText("Work").performClick()

        assertEquals(listOf("calendar.work"), selectedCalendars)
    }

    @Test
    fun `Given an event when editing the title and all day then the edits are reported`() {
        setContent(state)

        composeTestRule.onNode(hasSetTextAction() and hasText("Dentist appointment")).performTextReplacement("Party")
        composeTestRule.onNodeWithText(composeTestRule.stringResource(commonR.string.calendar_event_all_day))
            .performClick()

        assertEquals(listOf(CalendarDraftEdit.Summary("Party"), CalendarDraftEdit.AllDay(true)), edits)
    }

    @Test
    fun `Given a complete event when clicking Add event then onSubmit is invoked`() {
        setContent(state)

        composeTestRule.onNodeWithText(composeTestRule.stringResource(commonR.string.calendar_event_add))
            .performScrollTo()
            .assertIsEnabled()
            .performClick()

        assertEquals(1, submitCount)
    }

    @Test
    fun `Given an invalid range when showing the event then the error is shown and Add event is disabled`() {
        setContent(state.copy(isRangeValid = false, canSubmit = false))

        composeTestRule.onNodeWithText(composeTestRule.stringResource(commonR.string.calendar_event_invalid_range))
            .assertExists()
        composeTestRule.onNodeWithText(composeTestRule.stringResource(commonR.string.calendar_event_add))
            .performScrollTo()
            .assertIsNotEnabled()
            .performClick()

        assertEquals(0, submitCount)
    }

    @Test
    fun `Given the event is being added when showing the screen then Add event is not shown`() {
        setContent(state.copy(isSubmitting = true, canSubmit = false))

        composeTestRule.onNodeWithText(composeTestRule.stringResource(commonR.string.calendar_event_add))
            .assertDoesNotExist()
    }

    @Test
    fun `Given a repeating event when showing the event then the recurrence hint is shown`() {
        setContent(state)

        composeTestRule.onNodeWithText(
            composeTestRule.stringResource(commonR.string.calendar_event_recurrence_not_supported),
        ).assertExists()
    }

    @Test
    fun `Given no writable calendar when showing the screen then the empty hint is shown`() {
        setContent(state.copy(calendars = CalendarsState.Empty, selectedCalendarId = null, canSubmit = false))

        composeTestRule.onNodeWithText(composeTestRule.stringResource(commonR.string.calendar_event_no_calendars))
            .assertExists()
    }

    @Test
    fun `Given no supported server when showing the screen then only the unsupported hint is shown`() {
        setContent(CalendarEventUiState(calendars = CalendarsState.NoSupportedServer))

        composeTestRule.onNodeWithText(composeTestRule.stringResource(commonR.string.calendar_event_unsupported))
            .assertExists()
        composeTestRule.onNodeWithText(composeTestRule.stringResource(commonR.string.calendar_event_add))
            .assertDoesNotExist()
    }

    @Test
    fun `Given the screen when clicking close then onClose is invoked`() {
        setContent(state)

        composeTestRule.onNodeWithContentDescription(composeTestRule.stringResource(commonR.string.close))
            .performClick()

        assertEquals(1, closeCount)
    }
}

package io.homeassistant.companion.android.calendar

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Calendar
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.data.HomeAssistantVersion
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationException
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.time.toKotlinInstant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private const val SERVER_ID = 1
private const val OTHER_SERVER_ID = 2
private const val FAMILY_CALENDAR = "calendar.family"
private const val WORK_CALENDAR = "calendar.work"
private const val HOLIDAYS_CALENDAR = "calendar.holidays"
private const val CREATE_EVENT_FEATURE = 1

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class CalendarEventViewModelTest {

    private val zone = ZoneId.of("Europe/Paris")
    private val serverManager: ServerManager = mockk(relaxed = true)
    private val entitiesForDisplayManager: EntitiesForDisplayManager = mockk()
    private val integrationRepository: IntegrationRepository = mockk(relaxed = true)
    private val otherIntegrationRepository: IntegrationRepository = mockk(relaxed = true)
    private val clock = FakeClock().apply {
        currentInstant = ZonedDateTime.of(2026, 12, 6, 9, 20, 0, 0, zone).toInstant().toKotlinInstant()
    }

    @BeforeEach
    fun setUp() {
        coEvery { serverManager.servers() } returns listOf(server(SERVER_ID))
        coEvery { serverManager.getServer() } returns server(SERVER_ID)
        coEvery { serverManager.integrationRepository(SERVER_ID) } returns integrationRepository
        coEvery { serverManager.integrationRepository(OTHER_SERVER_ID) } returns otherIntegrationRepository
        coEvery { integrationRepository.getEntities(any()) } returns listOf(
            calendar(WORK_CALENDAR, writable = true),
            calendar(FAMILY_CALENDAR, writable = true),
            calendar(HOLIDAYS_CALENDAR, writable = false),
        )
        every { entitiesForDisplayManager.snapshot(any(), any()) } answers {
            val filter = secondArg<EntityFilter>()
            flowOf(
                EntityDisplayState.Loading,
                EntityDisplayState.Loaded(
                    filter.entityIds.map { EntityDisplayWithoutContext(it, it.displayName(), Mdi.Calendar) },
                ),
            )
        }
    }

    private fun server(id: Int, version: HomeAssistantVersion = HomeAssistantVersion(2025, 1, 0)): Server = mockk(relaxed = true) {
        every { this@mockk.id } returns id
        every { this@mockk.version } returns version
        every { friendlyName } returns "Server $id"
    }

    private fun calendar(entityId: String, writable: Boolean, friendlyName: String? = null) = Entity(
        entityId = entityId,
        state = "off",
        attributes = buildMap {
            put("supported_features", if (writable) CREATE_EVENT_FEATURE else 0)
            friendlyName?.let { put("friendly_name", it) }
        },
        lastChanged = LocalDateTime.of(2026, 1, 1, 12, 0),
        lastUpdated = LocalDateTime.of(2026, 1, 1, 12, 0),
    )

    private fun String.displayName(): String = substringAfter('.').replaceFirstChar { it.uppercase() }

    private fun TestScope.createViewModel(
        request: CalendarInsertRequest = CalendarInsertRequest(title = "Dentist"),
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): CalendarEventViewModel = CalendarEventViewModel(serverManager, entitiesForDisplayManager, clock, savedStateHandle).also {
        it.onIntentReceived(request, zone)
        advanceUntilIdle()
    }

    @Test
    fun `Given calendars on the server, when loading, then only writable ones are listed by name and the first is selected`() = runTest {
        val viewModel = createViewModel()

        val state = viewModel.uiState.value
        assertEquals(
            CalendarsState.Loaded(
                listOf(HADropdownItem(FAMILY_CALENDAR, "Family"), HADropdownItem(WORK_CALENDAR, "Work")),
            ),
            state.calendars,
        )
        assertEquals(FAMILY_CALENDAR, state.selectedCalendarId)
        assertEquals(SERVER_ID, state.selectedServerId)
        assertFalse(state.showServerSelector)
        assertTrue(state.canSubmit)
    }

    @Test
    fun `Given the display names cannot be resolved, when loading, then calendars are named after their friendly name`() = runTest {
        coEvery { integrationRepository.getEntities(any()) } returns listOf(
            calendar(WORK_CALENDAR, writable = true, friendlyName = "Office"),
            calendar(FAMILY_CALENDAR, writable = true),
        )
        every { entitiesForDisplayManager.snapshot(any(), any()) } returns
            flowOf(EntityDisplayState.Loading, EntityDisplayState.Error)

        val state = createViewModel().uiState.value

        assertEquals(
            CalendarsState.Loaded(
                listOf(HADropdownItem(FAMILY_CALENDAR, FAMILY_CALENDAR), HADropdownItem(WORK_CALENDAR, "Office")),
            ),
            state.calendars,
        )
        assertEquals(FAMILY_CALENDAR, state.selectedCalendarId)
    }

    @Test
    fun `Given no writable calendar, when loading, then the state is empty and submit is disabled`() = runTest {
        coEvery { integrationRepository.getEntities(any()) } returns listOf(calendar(HOLIDAYS_CALENDAR, writable = false))

        val state = createViewModel().uiState.value

        assertEquals(CalendarsState.Empty, state.calendars)
        assertNull(state.selectedCalendarId)
        assertFalse(state.canSubmit)
    }

    @Test
    fun `Given the entities cannot be retrieved, when loading, then the state is an error`() = runTest {
        coEvery { integrationRepository.getEntities(any()) } returns null

        assertEquals(CalendarsState.Error, createViewModel().uiState.value.calendars)
    }

    @Test
    fun `Given only servers older than the minimum version, when loading, then no supported server is reported`() = runTest {
        coEvery { serverManager.servers() } returns listOf(server(SERVER_ID, HomeAssistantVersion(2023, 2, 5)))

        val state = createViewModel().uiState.value

        assertEquals(CalendarsState.NoSupportedServer, state.calendars)
        assertFalse(state.canSubmit)
    }

    @Test
    fun `Given two supported servers, when selecting the other one, then its calendars are loaded`() = runTest {
        coEvery { serverManager.servers() } returns listOf(server(SERVER_ID), server(OTHER_SERVER_ID))
        coEvery { otherIntegrationRepository.getEntities(any()) } returns listOf(calendar(WORK_CALENDAR, writable = true))
        val viewModel = createViewModel()
        assertTrue(viewModel.uiState.value.showServerSelector)

        viewModel.onServerSelected(OTHER_SERVER_ID)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(OTHER_SERVER_ID, state.selectedServerId)
        assertEquals(CalendarsState.Loaded(listOf(HADropdownItem(WORK_CALENDAR, "Work"))), state.calendars)
        assertEquals(WORK_CALENDAR, state.selectedCalendarId)
    }

    @Test
    fun `Given an invalid draft, when editing, then submit is disabled until it is fixed`() = runTest {
        val viewModel = createViewModel()

        viewModel.onDraftEdited(CalendarDraftEdit.Summary(" "))
        assertFalse(viewModel.uiState.value.canSubmit)

        viewModel.onDraftEdited(CalendarDraftEdit.Summary("Dentist"))
        viewModel.onDraftEdited(CalendarDraftEdit.EndTime(LocalTime.of(8, 0)))
        assertFalse(viewModel.uiState.value.isRangeValid)
        assertFalse(viewModel.uiState.value.canSubmit)

        viewModel.onDraftEdited(CalendarDraftEdit.AllDay(true))
        assertTrue(viewModel.uiState.value.isRangeValid)
        assertTrue(viewModel.uiState.value.canSubmit)
    }

    @Test
    fun `Given a new start date, when changing it, then the end date moves along`() = runTest {
        val viewModel = createViewModel()
        val draft = viewModel.uiState.value.draft!!

        viewModel.onDraftEdited(CalendarDraftEdit.StartDate(draft.startDate.plusDays(3)))

        assertEquals(draft.endDate.plusDays(3), viewModel.uiState.value.draft?.endDate)
    }

    @Test
    fun `Given the intent was already received, when receiving it again, then the edits are kept`() = runTest {
        val viewModel = createViewModel()
        viewModel.onDraftEdited(CalendarDraftEdit.Summary("Edited"))

        viewModel.onIntentReceived(CalendarInsertRequest(title = "Dentist"), zone)

        assertEquals("Edited", viewModel.uiState.value.draft?.summary)
    }

    @Test
    fun `Given edits and choices, when the process is recreated, then they are restored instead of the intent values`() = runTest {
        coEvery { serverManager.servers() } returns listOf(server(SERVER_ID), server(OTHER_SERVER_ID))
        coEvery { otherIntegrationRepository.getEntities(any()) } returns listOf(
            calendar(FAMILY_CALENDAR, writable = true),
            calendar(WORK_CALENDAR, writable = true),
        )
        val savedStateHandle = SavedStateHandle()
        val viewModel = createViewModel(savedStateHandle = savedStateHandle)
        viewModel.onServerSelected(OTHER_SERVER_ID)
        advanceUntilIdle()
        viewModel.onCalendarSelected(WORK_CALENDAR)
        viewModel.onDraftEdited(CalendarDraftEdit.Summary("Edited"))

        // A new process only keeps the saved values
        val restored = createViewModel(savedStateHandle = SavedStateHandle(savedStateHandle.keys().associateWith { savedStateHandle.get<Any>(it) }))

        val state = restored.uiState.value
        assertEquals("Edited", state.draft?.summary)
        assertEquals(OTHER_SERVER_ID, state.selectedServerId)
        assertEquals(WORK_CALENDAR, state.selectedCalendarId)
        assertTrue(state.canSubmit)
    }

    @Test
    fun `Given a valid event, when submitting, then the event is added once and submit stays disabled`() = runTest {
        val viewModel = createViewModel()

        viewModel.effects.test {
            viewModel.onSubmit()
            advanceUntilIdle()

            assertEquals(CalendarEventEffect.EventAdded("Family"), awaitItem())

            // The screen is closing, a second tap must not add the event twice
            viewModel.onSubmit()
            advanceUntilIdle()
            expectNoEvents()
        }
        coVerify {
            integrationRepository.callAction(
                "calendar",
                "create_event",
                mapOf(
                    "entity_id" to FAMILY_CALENDAR,
                    "summary" to "Dentist",
                    "start_date_time" to "2026-12-06T10:00:00+01:00",
                    "end_date_time" to "2026-12-06T11:00:00+01:00",
                ),
            )
        }
        coVerify(exactly = 1) { integrationRepository.callAction(any(), any(), any()) }
        assertTrue(viewModel.uiState.value.isSubmitting)
        assertFalse(viewModel.uiState.value.canSubmit)
    }

    @Test
    fun `Given Home Assistant fails, when submitting, then the failure is reported and submit is enabled again`() = runTest {
        coEvery { integrationRepository.callAction(any(), any(), any()) } throws IntegrationException("Failed")
        val viewModel = createViewModel()

        viewModel.effects.test {
            viewModel.onSubmit()
            advanceUntilIdle()

            assertEquals(CalendarEventEffect.AddFailed, awaitItem())
        }
        assertFalse(viewModel.uiState.value.isSubmitting)
        assertTrue(viewModel.uiState.value.canSubmit)
    }

    @Test
    fun `Given an all-day request, when submitting, then dates are sent with an exclusive end`() = runTest {
        val viewModel = createViewModel(
            CalendarInsertRequest(
                title = "Holidays",
                allDay = true,
                beginMillis = Instant.parse("2026-12-24T00:00:00Z").toEpochMilli(),
                endMillis = Instant.parse("2026-12-25T00:00:00Z").toEpochMilli(),
            ),
        )

        viewModel.onSubmit()
        advanceUntilIdle()

        coVerify {
            integrationRepository.callAction(
                "calendar",
                "create_event",
                mapOf(
                    "entity_id" to FAMILY_CALENDAR,
                    "summary" to "Holidays",
                    "start_date" to "2026-12-24",
                    "end_date" to "2026-12-25",
                ),
            )
        }
    }
}

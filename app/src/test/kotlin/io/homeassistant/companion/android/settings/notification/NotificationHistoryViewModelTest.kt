package io.homeassistant.companion.android.settings.notification

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import io.homeassistant.companion.android.database.notification.NotificationDao
import io.homeassistant.companion.android.database.notification.NotificationItem
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.Date
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

private const val HISTORY_SIZE = 120
private const val RECEIVED_MS = 1_636_389_288_682

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationHistoryViewModelTest {

    @RegisterExtension
    val mainDispatcherExtension = MainDispatcherJUnit5Extension()

    private val testDispatcher get() = mainDispatcherExtension.testDispatcher
    private val history = MutableStateFlow<List<NotificationItem>>(emptyList())
    private val notificationDao: NotificationDao = mockk()

    private lateinit var viewModel: NotificationHistoryViewModel

    @BeforeEach
    fun setUp() {
        every { notificationDao.getAllFlow() } returns history
        every { notificationDao.getLastItemsFlow(any()) } answers {
            val amount = firstArg<Int>()
            history.map { it.take(amount) }
        }
        coEvery { notificationDao.deleteAll() } answers { history.value = emptyList() }
        viewModel = NotificationHistoryViewModel(
            repository = NotificationHistoryRepository(notificationDao),
            backgroundDispatcher = testDispatcher,
        )
    }

    @Test
    fun `Given no notifications when observing then state goes from loading to empty`() = runTest(testDispatcher) {
        viewModel.uiState.test {
            assertEquals(NotificationHistoryUiState.Loading, awaitItem())
            assertEquals(NotificationHistoryUiState.Empty, awaitItem())
        }
    }

    @Test
    fun `Given a notification when observing then it is displayed with its date and source`() = runTest(testDispatcher) {
        history.value = listOf(notification(id = 1, message = "<b>Door</b> open"))

        viewModel.uiState.test {
            skipItems(1)
            assertEquals(
                NotificationHistoryUiState.Content(
                    notifications = listOf(
                        NotificationHistoryItem(
                            id = 1,
                            title = "${Date(RECEIVED_MS)} - FCM",
                            message = "<b>Door</b> open",
                        ),
                    ),
                    limit = NotificationHistoryLimit.Last25,
                    isSearching = false,
                ),
                awaitItem(),
            )
        }
    }

    @Test
    fun `Given a long history when selecting a limit then only that many recent notifications are displayed`() = runTest(testDispatcher) {
        history.value = longHistory()

        viewModel.uiState.test {
            skipItems(1)
            assertEquals((1..25).toList(), awaitContent().ids())

            viewModel.onLimitSelected(NotificationHistoryLimit.Last50)
            val last50 = awaitContent()
            assertEquals((1..50).toList(), last50.ids())
            assertEquals(NotificationHistoryLimit.Last50, last50.limit)

            viewModel.onLimitSelected(NotificationHistoryLimit.Last100)
            assertEquals((1..100).toList(), awaitContent().ids())
        }
        verify(exactly = 0) { notificationDao.getAllFlow() }
    }

    @Test
    fun `Given a match older than the limit when searching then it is found ignoring case`() = runTest(testDispatcher) {
        history.value = longHistory() + notification(id = HISTORY_SIZE + 1, message = "Front DOOR open")

        viewModel.uiState.test {
            skipItems(2)

            viewModel.onSearchQueryChange("door")
            val results = awaitContent()
            assertEquals(listOf(HISTORY_SIZE + 1), results.ids())
            assertEquals(true, results.isSearching)
        }
    }

    @Test
    fun `Given a search when changing the query then the history is not loaded again`() = runTest(testDispatcher) {
        history.value = longHistory()

        viewModel.uiState.test {
            skipItems(2)

            viewModel.onSearchQueryChange("Message 11")
            assertEquals(listOf(11) + (110..119), awaitContent().ids())

            viewModel.onSearchQueryChange("Message 111")
            assertEquals(listOf(111), awaitContent().ids())
        }
        verify(exactly = 1) { notificationDao.getAllFlow() }
    }

    @Test
    fun `Given a search without match when clearing it then the selected limit is displayed again`() = runTest(testDispatcher) {
        history.value = longHistory()

        viewModel.uiState.test {
            skipItems(2)
            viewModel.onLimitSelected(NotificationHistoryLimit.Last50)
            skipItems(1)

            viewModel.onSearchQueryChange("nothing matches")
            val results = awaitContent()
            assertEquals(emptyList<Int>(), results.ids())
            assertEquals(true, results.isSearching)

            viewModel.onSearchQueryChange("")
            val cleared = awaitContent()
            assertEquals((1..50).toList(), cleared.ids())
            assertEquals(false, cleared.isSearching)
        }
    }

    @Test
    fun `Given notifications when one is removed from the history then it is no longer displayed`() = runTest(testDispatcher) {
        history.value = listOf(notification(id = 1), notification(id = 2))

        viewModel.uiState.test {
            skipItems(1)
            assertEquals(listOf(1, 2), awaitContent().ids())

            history.value = listOf(notification(id = 2))
            assertEquals(listOf(2), awaitContent().ids())
        }
    }

    @Test
    fun `Given notifications when delete all is confirmed then history is deleted and back is sent once`() = runTest(testDispatcher) {
        history.value = listOf(notification(id = 1))

        viewModel.onDeleteAllConfirmed()
        advanceUntilIdle()

        coVerify(exactly = 1) { notificationDao.deleteAll() }
        viewModel.uiState.test {
            skipItems(1)
            assertEquals(NotificationHistoryUiState.Empty, awaitItem())
        }
        viewModel.events.test {
            assertEquals(NotificationHistoryEvent.NavigateBack, awaitItem())
        }
        viewModel.events.test {
            expectNoEvents()
        }
    }

    private suspend fun ReceiveTurbine<NotificationHistoryUiState>.awaitContent() = awaitItem() as NotificationHistoryUiState.Content

    private fun NotificationHistoryUiState.Content.ids() = notifications.map { it.id }

    private fun longHistory() = (1..HISTORY_SIZE).map { notification(id = it) }

    private fun notification(id: Int, message: String = "Message $id") = NotificationItem(
        id = id,
        received = RECEIVED_MS,
        message = message,
        data = "{}",
        source = "FCM",
        serverId = null,
    )
}

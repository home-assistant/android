package io.homeassistant.companion.android.websocket

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.WebSocketState
import io.homeassistant.companion.android.common.util.CheckLocalNetworkPermissionUseCase
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.settings.SensorUpdateFrequencySetting
import io.homeassistant.companion.android.database.settings.Setting
import io.homeassistant.companion.android.database.settings.SettingsDao
import io.homeassistant.companion.android.database.settings.WebsocketSetting
import io.homeassistant.companion.android.notifications.MessagingManager
import io.homeassistant.companion.android.util.hasActiveConnection
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class WebsocketManagerTest {

    private val powerManager = mockk<PowerManager>()
    private val notificationManager = mockk<NotificationManager>(relaxed = true)
    private val context = mockk<Context>(relaxed = true) {
        every { applicationContext } returns this
        every { getSystemService(NotificationManager::class.java) } returns notificationManager
        every { getSystemService(PowerManager::class.java) } returns powerManager
    }

    private val entryPoint = object : WebsocketManager.WebsocketManagerEntryPoint {
        val dao = mockk<SettingsDao>()
        val messagingManager = mockk<MessagingManager>()
        val serverManager = mockk<ServerManager>(relaxed = true).apply {
            coEvery { servers() } returns listOf(mockk<Server>(relaxed = true))
            // Test does not cover websocket monitoring right now, failsafe to end quickly if it tries
            coEvery { webSocketRepository(any()) } throws IllegalStateException("Test should not interact with WS")
        }
        val checkLocalNetworkPermission = mockk<CheckLocalNetworkPermissionUseCase>().also {
            coEvery { it() } returns true
        }

        override fun serverManager(): ServerManager = serverManager
        override fun messagingManager(): MessagingManager = messagingManager
        override fun settingsDao(): SettingsDao = dao
        override fun checkLocalNetworkPermission(): CheckLocalNetworkPermissionUseCase = checkLocalNetworkPermission
    }

    private fun mockSetting(setting: WebsocketSetting) {
        coEvery { entryPoint.dao.get(any()) } returns Setting(
            id = 1,
            websocketSetting = setting,
            sensorUpdateFrequency = SensorUpdateFrequencySetting.NORMAL,
        )
    }

    // Real context backing the WorkManager used by the tests going through the companion object
    private val applicationContext = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun setup() {
        WorkManagerTestInitHelper.initializeTestWorkManager(applicationContext)
        mockkStatic(EntryPointAccessors::class)
        every {
            EntryPointAccessors.fromApplication(any(), WebsocketManager.WebsocketManagerEntryPoint::class.java)
        } returns
            entryPoint
    }

    @After
    fun tearDown() {
        WorkManager.getInstance(applicationContext).cancelAllWork()
        unmockkAll()
    }

    @Test
    fun `Given worker never started when checking isRunning then returns false`() = runTest {
        assertFalse(WebsocketManager.isRunning(applicationContext))
    }

    @Test
    fun `Given worker started when checking isRunning then returns true`() = runTest {
        startWorkerAndAwaitRunning()

        assertTrue(WebsocketManager.isRunning(applicationContext))
    }

    @Test
    fun `Given worker cancelled when checking isRunning then returns false`() = runTest {
        startWorkerAndAwaitRunning()
        WorkManager.getInstance(applicationContext).cancelAllWork()
        awaitWorkerState(WorkInfo.State.CANCELLED)

        assertFalse(WebsocketManager.isRunning(applicationContext))
    }

    private suspend fun startWorkerAndAwaitRunning() {
        // Keeps the worker suspended on its first check so it stays running
        coEvery { entryPoint.checkLocalNetworkPermission.invoke() } coAnswers { awaitCancellation() }
        WebsocketManager.start(applicationContext)
        awaitWorkerState(WorkInfo.State.RUNNING)
    }

    private suspend fun awaitWorkerState(state: WorkInfo.State) {
        WorkManager.getInstance(applicationContext)
            .getWorkInfosByTagFlow(WebsocketManager::class.java.name)
            .first { workInfos -> workInfos.any { it.state == state } }
    }

    @Test
    fun `Given setting NEVER when job runs then finishes without checks`() = runTest {
        mockSetting(WebsocketSetting.NEVER)
        val worker = TestListenableWorkerBuilder<WebsocketManager>(context).build()
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)

        // Has checked setting
        coVerify(exactly = 1) { entryPoint.dao.get(any()) }

        // Has not run other settings' checks
        verify(exactly = 0) {
            context.hasActiveConnection()
            context.getSystemService(PowerManager::class.java)
        }
        coVerify(exactly = 0) {
            entryPoint.serverManager.isRegistered()
            entryPoint.serverManager.connectionStateProvider(any())
        }
    }

    @Test
    fun `Given setting ALWAYS when job runs without connection then finishes without screen and network checks`() = runTest {
        mockSetting(WebsocketSetting.ALWAYS)
        every { context.hasActiveConnection() } returns false

        val worker = TestListenableWorkerBuilder<WebsocketManager>(context).build()
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)

        // Has checked setting
        coVerify(exactly = 1) { entryPoint.dao.get(any()) }
        verify(exactly = 1) { context.hasActiveConnection() }

        // Has not run other settings' checks
        verify(exactly = 0) { context.getSystemService(PowerManager::class.java) }
        coVerify(exactly = 0) { entryPoint.serverManager.connectionStateProvider(any()) }
    }

    @Test
    fun `Given setting ALWAYS when job runs without registration then finishes without screen and network checks`() = runTest {
        mockSetting(WebsocketSetting.ALWAYS)
        every { context.hasActiveConnection() } returns true
        coEvery { entryPoint.serverManager.isRegistered() } returns false

        val worker = TestListenableWorkerBuilder<WebsocketManager>(context).build()
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)

        // Has checked setting
        coVerify(exactly = 1) {
            entryPoint.dao.get(any())
            entryPoint.serverManager.isRegistered()
        }

        // Has not run other settings' checks
        verify(exactly = 0) { context.getSystemService(PowerManager::class.java) }
        coVerify(exactly = 0) { entryPoint.serverManager.connectionStateProvider(any()) }
    }

    @Test
    fun `Given setting SCREEN_ON when job runs with screen off then finishes without other checks`() = runTest {
        mockSetting(WebsocketSetting.SCREEN_ON)
        every { context.hasActiveConnection() } returns true
        coEvery { entryPoint.serverManager.isRegistered() } returns true
        every { powerManager.isInteractive } returns false

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)

        // Has checked setting
        coVerify(exactly = 1) { entryPoint.dao.get(any()) }
        verify(exactly = 1) { powerManager.isInteractive }

        // Has not run other settings' checks or tried to run worker
        coVerify(exactly = 0) { entryPoint.serverManager.connectionStateProvider(any()) }
        coVerify(exactly = 0) { worker.setForeground(any()) }
    }

    @Test
    fun `Given setting HOME_WIFI when job runs without home Wi-Fi then finishes without other checks`() = runTest {
        mockSetting(WebsocketSetting.HOME_WIFI)
        every { context.hasActiveConnection() } returns true
        coEvery { entryPoint.serverManager.isRegistered() } returns true
        coEvery { entryPoint.serverManager.connectionStateProvider(any()).isInternal(any()) } returns false

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)

        // Has checked setting
        coVerify(exactly = 1) {
            entryPoint.dao.get(any())
            entryPoint.serverManager.connectionStateProvider(any()).isInternal(any())
        }

        // Has not run other settings' checks or tried to run worker
        verify(exactly = 0) { context.getSystemService(PowerManager::class.java) }
        coVerify(exactly = 0) { worker.setForeground(any()) }
    }

    @Test
    fun `Given setting ALWAYS when job runs then does not run other setting checks`() = runTest {
        mockSetting(WebsocketSetting.ALWAYS)
        every { context.hasActiveConnection() } returns true
        coEvery { entryPoint.serverManager.isRegistered() } returns true

        mockkConstructor(NotificationCompat.Builder::class)
        every { anyConstructed<NotificationCompat.Builder>().build() } returns mockk<Notification>()

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        coEvery { worker.setForeground(any()) } throws CancellationException() // Prevent worker from running
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)

        // Has checked setting and tried to run worker
        coVerify(exactly = 1) {
            entryPoint.dao.get(any())
            worker.setForeground(any())
        }

        // Has not run other settings' checks
        verify(exactly = 0) { context.getSystemService(PowerManager::class.java) }
        coVerify(exactly = 0) { entryPoint.serverManager.connectionStateProvider(any()) }
    }

    @Test
    fun `Given a collector that stopped when listening for notifications then it is restarted on the next interval`() = runTest {
        mockSetting(WebsocketSetting.ALWAYS)
        every { context.hasActiveConnection() } returns true
        coEvery { entryPoint.serverManager.isRegistered() } returns true

        mockkConstructor(NotificationCompat.Builder::class)
        every { anyConstructed<NotificationCompat.Builder>().build() } returns mockk<Notification>()

        val repository = mockk<WebSocketRepository>(relaxed = true)
        coEvery { entryPoint.serverManager.webSocketRepository(any()) } returns repository
        // The first collection completes immediately (the initial subscribe failed, e.g. the
        // server was still starting), the second stays live
        coEvery { repository.getNotifications() } returnsMany
            listOf(null, MutableSharedFlow<Map<String, Any>>())

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        coJustRun { worker.setForeground(any()) }
        worker.dispatcher = StandardTestDispatcher(testScheduler)

        val work = launch { worker.doWork() }
        testScheduler.runCurrent()
        coVerify(exactly = 1) { repository.getNotifications() }

        // The next supervision interval restarts the stopped collector
        testScheduler.advanceTimeBy(31_000)
        testScheduler.runCurrent()
        coVerify(exactly = 2) { repository.getNotifications() }

        work.cancelAndJoin()
    }

    @Test
    fun `Given the device registered again when listening for notifications then the collector is restarted with the new webhook ID`() = runTest {
        mockSetting(WebsocketSetting.ALWAYS)
        every { context.hasActiveConnection() } returns true
        coEvery { entryPoint.serverManager.isRegistered() } returns true

        mockkConstructor(NotificationCompat.Builder::class)
        every { anyConstructed<NotificationCompat.Builder>().build() } returns mockk<Notification>()

        val server = mockk<Server>(relaxed = true)
        every { server.connection.webhookId } returns "old_webhook_id"
        coEvery { entryPoint.serverManager.servers() } returns listOf(server)
        coEvery { entryPoint.serverManager.getServer(any<Int>()) } returns server

        val repository = mockk<WebSocketRepository>(relaxed = true)
        coEvery { entryPoint.serverManager.webSocketRepository(any()) } returns repository
        coEvery { repository.getNotifications() } returns MutableSharedFlow<Map<String, Any>>()

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        coJustRun { worker.setForeground(any()) }
        worker.dispatcher = StandardTestDispatcher(testScheduler)

        val work = launch { worker.doWork() }
        testScheduler.runCurrent()
        coVerify(exactly = 1) { repository.getNotifications() }

        // Same registration, the live collector is kept
        testScheduler.advanceTimeBy(31_000)
        testScheduler.runCurrent()
        coVerify(exactly = 1) { repository.getNotifications() }

        // The subscription is bound to the webhook ID, a new registration needs a new one
        every { server.connection.webhookId } returns "new_webhook_id"
        testScheduler.advanceTimeBy(30_000)
        testScheduler.runCurrent()
        coVerify(exactly = 2) { repository.getNotifications() }

        work.cancelAndJoin()
    }

    @Test
    fun `Given no connection when listening for notifications then the notification never says connected`() = runTest {
        val repository = mockListening()
        every { repository.getConnectionState() } returns WebSocketState.Inactive
        // Without URL the subscription fails, so the collection completes immediately
        coEvery { repository.getNotifications() } returns emptyFlow()

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        coJustRun { worker.setForeground(any()) }
        worker.dispatcher = StandardTestDispatcher(testScheduler)

        val work = launch { worker.doWork() }
        testScheduler.advanceTimeBy(61_000)
        testScheduler.runCurrent()

        verifyTitleShown("connecting", times = 1)
        verifyTitleShown("not connected", times = 1)
        verifyTitleShown("connected", times = 0)
        coVerify(exactly = 2) { worker.setForeground(any()) }
        // Getting the URL reads the Wi-Fi, which triggers the location indicator
        coVerify(exactly = 0) { entryPoint.serverManager.connectionStateProvider(any()) }

        work.cancelAndJoin()
    }

    @Test
    fun `Given a connection lost then restored when listening for notifications then the notification follows it`() = runTest {
        val repository = mockListening()
        every { repository.getConnectionState() } returns WebSocketState.Active
        coEvery { repository.getNotifications() } returns MutableSharedFlow()

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        coJustRun { worker.setForeground(any()) }
        worker.dispatcher = StandardTestDispatcher(testScheduler)

        val work = launch { worker.doWork() }
        testScheduler.advanceTimeBy(6_000)
        testScheduler.runCurrent()
        verifyTitleShown("connected", times = 1)
        verifyTitleShown("not connected", times = 0)

        every { repository.getConnectionState() } returns WebSocketState.Inactive
        testScheduler.advanceTimeBy(30_000)
        testScheduler.runCurrent()
        verifyTitleShown("not connected", times = 1)

        every { repository.getConnectionState() } returns WebSocketState.Active
        testScheduler.advanceTimeBy(30_000)
        testScheduler.runCurrent()
        verifyTitleShown("connected", times = 2)

        // Nothing changed, the notification is not posted again
        testScheduler.advanceTimeBy(30_000)
        testScheduler.runCurrent()
        // The first one starts the foreground service. The updates must go through WorkManager too, otherwise it
        // restores the first notification when another worker finishes.
        coVerify(exactly = 4) { worker.setForeground(any()) }
        verify(exactly = 0) { notificationManager.notify(any<Int>(), any()) }

        work.cancelAndJoin()
    }

    @Test
    fun `Given a server removed when checking the connections then the other servers are still listened to`() = runTest {
        val repository = mockListening()
        every { repository.getConnectionState() } returns WebSocketState.Active
        coEvery { repository.getNotifications() } returns MutableSharedFlow()
        val removedServer = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val otherServer = mockk<Server>(relaxed = true) { every { id } returns 2 }
        coEvery { entryPoint.serverManager.servers() } returns listOf(removedServer, otherServer)

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        coJustRun { worker.setForeground(any()) }
        worker.dispatcher = StandardTestDispatcher(testScheduler)

        val work = launch { worker.doWork() }
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()

        // Removed before the first check, while the worker still has a job for it
        coEvery { entryPoint.serverManager.servers() } returns listOf(otherServer)
        coEvery { entryPoint.serverManager.webSocketRepository(1) } throws IllegalStateException("No server")
        testScheduler.advanceTimeBy(35_000)
        testScheduler.runCurrent()

        assertTrue(work.isActive)
        verifyTitleShown("connected", times = 1)
        coVerify(exactly = 1) { repository.sendPing() }

        work.cancelAndJoin()
    }

    @Test
    fun `Given the notification update is rejected when listening for notifications then it is retried on the next interval`() = runTest {
        val repository = mockListening()
        every { repository.getConnectionState() } returns WebSocketState.Active
        coEvery { repository.getNotifications() } returns MutableSharedFlow()

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        coJustRun { worker.setForeground(any()) }
        worker.dispatcher = StandardTestDispatcher(testScheduler)

        val work = launch { worker.doWork() }
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        coEvery { worker.setForeground(any()) } throws IllegalStateException("Not allowed")
        testScheduler.advanceTimeBy(5_000)
        testScheduler.runCurrent()
        assertTrue(work.isActive)
        verifyTitleShown("connected", times = 1)

        coJustRun { worker.setForeground(any()) }
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        verifyTitleShown("connected", times = 2)

        work.cancelAndJoin()
    }

    /** Lets the worker listen to a server, and returns the repository it listens with. */
    private fun mockListening(): WebSocketRepository {
        mockSetting(WebsocketSetting.ALWAYS)
        every { context.hasActiveConnection() } returns true
        coEvery { entryPoint.serverManager.isRegistered() } returns true

        every { context.getString(R.string.attempting_connection) } returns "connecting"
        every { context.getString(R.string.websocket_listening) } returns "connected"
        every { context.getString(R.string.websocket_not_connected) } returns "not connected"
        mockkConstructor(NotificationCompat.Builder::class)
        every { anyConstructed<NotificationCompat.Builder>().build() } returns mockk<Notification>()

        return mockk<WebSocketRepository>(relaxed = true).also {
            coEvery { entryPoint.serverManager.webSocketRepository(any()) } returns it
        }
    }

    private fun verifyTitleShown(title: String, times: Int) {
        verify(exactly = times) { anyConstructed<NotificationCompat.Builder>().setContentTitle(title) }
    }

    @Test
    fun `Given a notification with nested objects, lists, and actions when collected then flattens and forwards it to MessagingManager`() = runTest {
        mockSetting(WebsocketSetting.ALWAYS)
        every { context.hasActiveConnection() } returns true
        coEvery { entryPoint.serverManager.isRegistered() } returns true

        mockkConstructor(NotificationCompat.Builder::class)
        every { anyConstructed<NotificationCompat.Builder>().build() } returns mockk<Notification>()

        val server = mockk<Server>(relaxed = true)
        every { server.connection.webhookId } returns "test_webhook_id"
        coEvery { entryPoint.serverManager.servers() } returns listOf(server)
        coEvery { entryPoint.serverManager.getServer(any<Int>()) } returns server

        val notificationsFlow = MutableSharedFlow<Map<String, Any>>()
        val repository = mockk<WebSocketRepository>(relaxed = true)
        coEvery { entryPoint.serverManager.webSocketRepository(any()) } returns repository
        coEvery { repository.getNotifications() } returns notificationsFlow

        val capturedMessage = slot<Map<String, String>>()
        justRun { entryPoint.messagingManager.handleMessage(capture(capturedMessage), any()) }

        val worker = spyk(TestListenableWorkerBuilder<WebsocketManager>(context).build())
        coJustRun { worker.setForeground(any()) }
        worker.dispatcher = StandardTestDispatcher(testScheduler)

        val work = launch { worker.doWork() }
        testScheduler.runCurrent()

        notificationsFlow.emit(
            mapOf(
                "hass_confirm_id" to "confirm_123",
                "title" to "Car is currently charged to 50%",
                "message" to "Limit is set to 80%",
                "data" to mapOf(
                    "progress" to 50,
                    "tag" to "car_charging",
                    "progress_segments" to listOf(
                        mapOf("length" to 80),
                        mapOf("length" to 20, "color" to "#FF0000"),
                    ),
                    "progress_points" to setOf(
                        mapOf("position" to 80, "color" to "#00FF00"),
                    ),
                    "custom_object" to mapOf("nested" to "value", "count" to 2),
                    "actions" to listOf(
                        mapOf(
                            "action" to "URI",
                            "title" to "Open Cameras",
                            "uri" to "/lovelace/cameras",
                        ),
                        mapOf(
                            "action" to "DISMISS",
                            "title" to "Dismiss",
                        ),
                    ),
                ),
            ),
        )
        testScheduler.runCurrent()

        coVerify(exactly = 1) { repository.ackNotification("confirm_123") }
        verify(exactly = 1) { entryPoint.messagingManager.handleMessage(any(), "Websocket") }
        assertEquals(
            mapOf(
                "title" to "Car is currently charged to 50%",
                "message" to "Limit is set to 80%",
                "webhook_id" to "test_webhook_id",
                "progress" to "50",
                "tag" to "car_charging",
                "progress_segments" to """[{"length":80},{"length":20,"color":"#FF0000"}]""",
                "progress_points" to """[{"position":80,"color":"#00FF00"}]""",
                "custom_object" to """{"nested":"value","count":2}""",
                "action_1_key" to "URI",
                "action_1_title" to "Open Cameras",
                "action_1_uri" to "/lovelace/cameras",
                "action_2_key" to "DISMISS",
                "action_2_title" to "Dismiss",
            ),
            capturedMessage.captured,
        )

        work.cancelAndJoin()
    }
}

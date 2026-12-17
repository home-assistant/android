package io.homeassistant.companion.android.notifications

import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.common.modes.HomeAssistantModeManager
import io.homeassistant.companion.android.common.notifications.NotificationData
import io.homeassistant.companion.android.database.notification.NotificationDao
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val SOURCE = "test"
private const val COMMAND_DND = "command_dnd"
private const val DND_PRIORITY_ONLY = "priority_only"

// As automations send them, not taken from the app's constants: a changed value there must fail these tests
private const val MODE_ON = "mode_on"
private const val MODE_OFF = "mode_off"

/** Tests the `mode_on` and `mode_off` values of `command_dnd`, through [MessagingManager.handleMessage]. */
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class DndCommandTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)

    private val serverManager: ServerManager = mockk(relaxed = true) {
        coEvery { getServer(any<Int>()) } returns mockk(relaxed = true) { every { id } returns 1 }
        coEvery { integrationRepository(any()).isTrusted() } returns true
    }
    private val notificationDao: NotificationDao = mockk(relaxed = true)
    private val homeAssistantModeManager: HomeAssistantModeManager = mockk {
        every { isSupported() } returns true
        coEvery { setActive(any()) } returns HomeAssistantModeManager.ChangeResult.Applied
    }

    private val messagingManager = createMessagingManager()

    private fun createMessagingManager() = MessagingManager(
        context = context,
        okHttpClientProvider = mockk(relaxed = true),
        serverManager = serverManager,
        prefsRepository = mockk(relaxed = true),
        notificationDao = notificationDao,
        sensorRepository = mockk(relaxed = true),
        settingsDao = mockk(relaxed = true),
        textToSpeechClient = mockk(relaxed = true),
        flashlightHelper = mockk(relaxed = true),
        permissionRequestMediator = mockk(relaxed = true),
        assistConfigManager = mockk(relaxed = true),
        defaultAssistantManager = mockk(relaxed = true),
        bluetoothSensorManager = mockk(relaxed = true),
        homeAssistantModeManager = homeAssistantModeManager,
        clock = FakeClock(),
    )

    @Before
    fun setUp() {
        shadowOf(notificationManager).setNotificationPolicyAccessGranted(true)
        // In the background, where a command that misses the access posts a notification asking for it
        setAppImportance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
    }

    /** Puts the app at [importance], which decides how a command that misses the access asks for it. */
    private fun setAppImportance(importance: Int) {
        val appProcess = ActivityManager.RunningAppProcessInfo().apply {
            processName = context.applicationInfo.processName
            this.importance = importance
        }
        shadowOf(context.getSystemService(ActivityManager::class.java)).setProcesses(listOf(appProcess))
    }

    /**
     * @return whether the app started posting a notification: it creates the notification's channel first, on the main
     * thread, while the rest of the notification is built on other threads the test cannot wait for
     */
    private fun postsNotification(): Boolean = notificationManager.notificationChannels.isNotEmpty()

    private fun receive(command: String, manager: MessagingManager = messagingManager) {
        manager.handleMessage(
            mapOf(NotificationData.MESSAGE to COMMAND_DND, NotificationData.COMMAND to command),
            SOURCE,
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** @return the action of the screen the app opened, if any */
    private fun openedScreen(): String? = shadowOf(context as Application).peekNextStartedActivity()?.action

    @Test
    fun `Given mode_on when received then the mode is turned on`() {
        receive(MODE_ON)

        coVerify(exactly = 1) { homeAssistantModeManager.setActive(true) }
    }

    @Test
    fun `Given the mode is not added when mode_on is received then no notification is posted`() {
        coEvery { homeAssistantModeManager.setActive(any()) } returns HomeAssistantModeManager.ChangeResult.NotAdded

        receive(MODE_ON)

        assertFalse(postsNotification())
    }

    @Test
    fun `Given a pending mode_on confirmation when mode_off arrives then both commands apply before the response`() {
        val confirmation = CompletableDeferred<Unit>()
        val repository = mockk<IntegrationRepository> {
            coEvery { isTrusted() } returns true
            coEvery { fireEvent(any(), any()) } coAnswers { confirmation.await() }
        }
        coEvery { serverManager.integrationRepository(1) } returns repository
        val data = mapOf(
            NotificationData.MESSAGE to COMMAND_DND,
            NotificationData.COMMAND to MODE_ON,
            "confirmation" to "true",
        )

        try {
            messagingManager.handleMessage(data, SOURCE)
            shadowOf(Looper.getMainLooper()).idle()
            // The confirmation is already waiting for the server when mode_off arrives
            coVerify(exactly = 1) { repository.fireEvent("mobile_app_notification_received", data) }
            receive(MODE_OFF)

            coVerifyOrder {
                homeAssistantModeManager.setActive(true)
                homeAssistantModeManager.setActive(false)
            }
        } finally {
            confirmation.complete(Unit)
            shadowOf(Looper.getMainLooper()).idle()
        }
        coVerify(exactly = 2) { homeAssistantModeManager.setActive(any()) }
    }

    @Test
    fun `Given a delayed mode_on history write when mode_off arrives then the commands apply in order`() {
        val write = CompletableDeferred<Long>()
        coEvery { notificationDao.add(any()) } coAnswers { write.await() } andThen 2L

        try {
            // Inside the try: the first command holds the process-wide command lock until the write completes
            receive(MODE_ON)
            receive(MODE_OFF, createMessagingManager())
            coVerify(exactly = 0) { homeAssistantModeManager.setActive(any()) }
        } finally {
            write.complete(1L)
            shadowOf(Looper.getMainLooper()).idle()
        }

        coVerifyOrder {
            homeAssistantModeManager.setActive(true)
            homeAssistantModeManager.setActive(false)
        }
    }

    @Test
    fun `Given a mode command without a webhook ID when the active server changes trust then the sender decides`() {
        coEvery { serverManager.integrationRepository(1) } returns mockk(relaxed = true) {
            coEvery { isTrusted() } returns false
        }
        coEvery { serverManager.integrationRepository(ServerManager.SERVER_ID_ACTIVE) } returns mockk(relaxed = true) {
            coEvery { isTrusted() } returns true
        }

        receive(MODE_ON)

        coVerify(exactly = 0) { homeAssistantModeManager.setActive(any()) }
        coVerify(exactly = 0) { serverManager.integrationRepository(ServerManager.SERVER_ID_ACTIVE) }
    }

    @Test
    fun `Given an untrusted mode command loading an icon when a trusted command arrives then only the latter applies immediately`() {
        val loading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { serverManager.getServer(webhookId = "untrusted") } returns mockk { every { id } returns 2 }
        coEvery { serverManager.getServer(2) } returns mockk { every { id } returns 2 }
        coEvery { serverManager.integrationRepository(2) } returns mockk { coEvery { isTrusted() } returns false }
        coEvery { serverManager.connectionStateProvider(any()) } returns mockk {
            every { urlFlow() } returns flow {
                loading.complete(Unit)
                release.await()
                emit(UrlState.InsecureState)
            }
        }
        try {
            messagingManager.handleMessage(
                mapOf(
                    NotificationData.MESSAGE to COMMAND_DND,
                    NotificationData.COMMAND to MODE_ON,
                    NotificationData.WEBHOOK_ID to "untrusted",
                    "icon_url" to "/local/icon.png",
                ),
                SOURCE,
            )
            shadowOf(Looper.getMainLooper()).idle()
            // The icon is already loading when the trusted command arrives
            assertTrue(loading.isCompleted)
            receive(MODE_OFF)

            coVerify(exactly = 1) { homeAssistantModeManager.setActive(false) }
        } finally {
            release.complete(Unit)
            shadowOf(Looper.getMainLooper()).idle()
        }
        coVerify(exactly = 0) { homeAssistantModeManager.setActive(true) }
    }

    @Test
    fun `Given an unknown webhook when a mode or notification requests confirmation then no server receives it`() {
        coEvery { serverManager.getServer(webhookId = "removed") } returns null
        val data = mapOf(
            NotificationData.MESSAGE to COMMAND_DND,
            NotificationData.COMMAND to MODE_ON,
            NotificationData.WEBHOOK_ID to "removed",
            "confirmation" to "true",
        )

        messagingManager.handleMessage(data, SOURCE)
        messagingManager.handleMessage(data + (NotificationData.MESSAGE to "hello"), SOURCE)
        shadowOf(Looper.getMainLooper()).idle()

        coVerify(exactly = 0) { serverManager.integrationRepository(any()) }
        coVerify(exactly = 0) { homeAssistantModeManager.setActive(any()) }
    }

    @Test
    fun `Given mode_off when received then the mode is turned off`() {
        receive(MODE_OFF)

        coVerify(exactly = 1) { homeAssistantModeManager.setActive(false) }
    }

    @Test
    fun `Given a device without the mode when mode_on is received then it is ignored without a notification`() {
        every { homeAssistantModeManager.isSupported() } returns false

        receive(MODE_ON)

        coVerify(exactly = 0) { homeAssistantModeManager.setActive(any()) }
        assertFalse(postsNotification())
    }

    @Test
    fun `Given an invalid value when received then it is posted as a notification`() {
        receive("not_a_dnd_value")

        assertTrue(postsNotification())
    }

    @Test
    fun `Given no Do Not Disturb access when mode_on is received then the user is not asked for the access`() {
        shadowOf(notificationManager).setNotificationPolicyAccessGranted(false)
        coEvery { homeAssistantModeManager.setActive(any()) } returns HomeAssistantModeManager.ChangeResult.NoAccess

        receive(MODE_ON)
        assertFalse(postsNotification())

        // In the foreground, an existing value opens the access screen instead of posting a notification
        setAppImportance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
        receive(MODE_ON)
        assertNull(openedScreen())
    }

    @Test
    fun `Given no Do Not Disturb access in the background when an existing DND value is received then a notification asks for it`() {
        shadowOf(notificationManager).setNotificationPolicyAccessGranted(false)

        receive(DND_PRIORITY_ONLY)

        assertTrue(postsNotification())
    }

    @Test
    fun `Given no Do Not Disturb access in the foreground when an existing DND value is received then the access screen opens`() {
        shadowOf(notificationManager).setNotificationPolicyAccessGranted(false)
        setAppImportance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)

        receive(DND_PRIORITY_ONLY)

        assertEquals(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, openedScreen())
        coVerify(exactly = 0) { homeAssistantModeManager.setActive(any()) }
    }

    @Test
    fun `Given an existing DND value when received then the mode is not touched`() {
        receive(DND_PRIORITY_ONLY)

        coVerify(exactly = 0) { homeAssistantModeManager.setActive(any()) }
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, notificationManager.currentInterruptionFilter)
    }
}

package io.homeassistant.companion.android.notifications

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.notifications.NotificationData
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit4Rule
import io.mockk.coEvery
import io.mockk.mockk
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class MessagingManagerReplyActionsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherJUnit4Rule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val integrationRepository: IntegrationRepository = mockk(relaxed = true)
    private val serverManager: ServerManager = mockk(relaxed = true)

    private lateinit var messagingManager: MessagingManager

    @Before
    fun setUp() {
        coEvery { serverManager.getServer(any<Int>()) } returns mockk(relaxed = true)
        coEvery { serverManager.integrationRepository(any()) } returns integrationRepository
        coEvery { integrationRepository.isTrusted() } returns true

        messagingManager = MessagingManager(
            context = application,
            okHttpClientProvider = mockk(relaxed = true),
            serverManager = serverManager,
            prefsRepository = mockk(relaxed = true),
            notificationDao = mockk(relaxed = true),
            sensorRepository = mockk(relaxed = true),
            settingsDao = mockk(relaxed = true),
            textToSpeechClient = mockk(relaxed = true),
            flashlightHelper = mockk(relaxed = true),
            permissionRequestMediator = mockk(relaxed = true),
            assistConfigManager = mockk(relaxed = true),
            defaultAssistantManager = mockk(relaxed = true),
            bluetoothSensorManager = mockk(relaxed = true),
            clock = Clock.System,
        )
    }

    @Test
    fun `Given two text input actions when showing notification then each button fires its own action`() = runTest {
        messagingManager.handleMessage(
            notificationData = mapOf(
                NotificationData.MESSAGE to "Hello",
                "action_1_key" to "ONE",
                "action_1_title" to "Reply 1",
                "action_1_behavior" to "textInput",
                "action_2_key" to "TWO",
                "action_2_title" to "Reply 2",
                "action_2_behavior" to "textInput",
            ),
            source = "test",
        )

        assertEquals(listOf("ONE", "TWO"), awaitNotification().actions.map { it.firedKey() })
    }

    /** The notification is built partly on [Dispatchers.IO], so it has to be awaited in real time. */
    private suspend fun awaitNotification(): Notification {
        val notificationManager = shadowOf(application.getSystemService(NotificationManager::class.java))
        return withContext(Dispatchers.Default) {
            withTimeout(10.seconds) {
                while (notificationManager.allNotifications.isEmpty()) delay(10.milliseconds)
                notificationManager.allNotifications.single()
            }
        }
    }

    private fun Notification.Action.firedKey(): String? = IntentCompat.getParcelableExtra(
        shadowOf(actionIntent).savedIntent,
        NotificationActionReceiver.EXTRA_NOTIFICATION_ACTION,
        NotificationAction::class.java,
    )?.key
}

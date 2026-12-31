package io.homeassistant.companion.android.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.text.SpannedString
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.notifications.NotificationData
import io.homeassistant.companion.android.common.notifications.prepareText
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit4Rule
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val TAG = "find_phone"

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class MessagingManagerTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherJUnit4Rule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private val serverManager: ServerManager = mockk(relaxed = true)

    private lateinit var messagingManager: MessagingManager

    @Before
    fun setUp() {
        // Parsing the text switches to Dispatchers.IO, which the test scheduler does not control
        mockkStatic(::prepareText)
        coEvery { prepareText(any()) } answers { SpannedString(firstArg<String>()) }
        coEvery { serverManager.getServer(any<Int>()) } returns mockk(relaxed = true)
        coEvery { serverManager.integrationRepository(any()) } returns mockk(relaxed = true)

        messagingManager = MessagingManager(
            context = context,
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
            clock = mockk { every { now() } returns kotlin.time.Instant.fromEpochMilliseconds(0) },
        )
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `Given insistent notification when received then the notification is insistent`() = runTest {
        receive(NotificationData.INSISTENT to "true")
        advanceUntilIdle()

        assertTrue(postedNotification().isInsistent())
    }

    @Test
    fun `Given notification without insistent when received then the notification is not insistent`() = runTest {
        receive()
        advanceUntilIdle()

        assertFalse(postedNotification().isInsistent())
    }

    @Test
    fun `Given alert once when an insistent notification is updated then the update is not insistent`() = runTest {
        receive(NotificationData.INSISTENT to "true", NotificationData.ALERT_ONCE to "true")
        advanceUntilIdle()
        assertTrue(postedNotification().isInsistent())

        receive(NotificationData.INSISTENT to "true", NotificationData.ALERT_ONCE to "true")
        advanceUntilIdle()

        assertFalse(postedNotification().isInsistent())
    }

    @Test
    fun `Given insistent notification when updated by a reply then the update stays insistent to stop the sound`() = runTest {
        receive(NotificationData.INSISTENT to "true")
        advanceUntilIdle()

        receive(NotificationData.INSISTENT to "true", "${MessagingManager.SOURCE_REPLY_HISTORY}0" to "Coming")
        advanceUntilIdle()

        val update = postedNotification()
        assertTrue(update.isInsistent())
        assertTrue(update.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test
    fun `Given alert once when a reply updates an insistent notification then the update stays insistent`() = runTest {
        receive(NotificationData.INSISTENT to "true", NotificationData.ALERT_ONCE to "true")
        advanceUntilIdle()

        receive(
            NotificationData.INSISTENT to "true",
            NotificationData.ALERT_ONCE to "true",
            "${MessagingManager.SOURCE_REPLY_HISTORY}0" to "Coming",
        )
        advanceUntilIdle()

        assertTrue(postedNotification().isInsistent())
    }

    @Test
    fun `Given insistent notification in a group when received then only the child alerts`() = runTest {
        receive(NotificationData.INSISTENT to "true", "group" to "phone")
        advanceUntilIdle()

        val summary = shadowOf(notificationManager)
            .getNotification("${NotificationData.GROUP_PREFIX}phone", "${NotificationData.GROUP_PREFIX}phone".hashCode())
        assertEquals(Notification.GROUP_ALERT_CHILDREN, summary.groupAlertBehavior)
        assertTrue(postedNotification().isInsistent())
    }

    private fun receive(vararg data: Pair<String, String>) {
        messagingManager.handleMessage(
            mapOf(NotificationData.MESSAGE to "Here I am", "tag" to TAG, *data),
            "Websocket",
        )
    }

    private fun postedNotification(): Notification = shadowOf(notificationManager).getNotification(TAG, TAG.hashCode())

    private fun Notification.isInsistent() = flags and Notification.FLAG_INSISTENT != 0
}

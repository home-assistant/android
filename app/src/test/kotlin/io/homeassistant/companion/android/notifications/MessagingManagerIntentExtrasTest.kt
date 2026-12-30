package io.homeassistant.companion.android.notifications

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.notifications.NotificationData
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit4Rule
import io.mockk.coEvery
import io.mockk.mockk
import kotlin.time.Clock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val TEST_ACTION = "io.homeassistant.test.ACTION"
private const val TEST_PACKAGE = "io.homeassistant.test"
private const val EXTRA_NAME = "EXTRA"

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class MessagingManagerIntentExtrasTest {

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
    fun `Given urlencoded String array extra when sending broadcast intent then each element is decoded`() = runTest {
        val intent = sendBroadcastIntentCommand("$EXTRA_NAME:colon%3A;semicolon%3B;comma%2C:String[].urlencoded")

        assertArrayEquals(arrayOf("colon:", "semicolon;", "comma,"), intent.getStringArrayExtra(EXTRA_NAME))
    }

    @Test
    fun `Given urlencoded ArrayList extra when sending broadcast intent then each element is decoded`() = runTest {
        val intent = sendBroadcastIntentCommand(
            "$EXTRA_NAME:colon%3A;semicolon%3B;comma%2C:ArrayList<String>.urlencoded",
        )

        assertEquals(listOf("colon:", "semicolon;", "comma,"), intent.getStringArrayListExtra(EXTRA_NAME))
    }

    @Test
    fun `Given String array extra without urlencoded when sending broadcast intent then elements are not decoded`() = runTest {
        val intent = sendBroadcastIntentCommand("$EXTRA_NAME:colon%3A;plain:String[]")

        assertArrayEquals(arrayOf("colon%3A", "plain"), intent.getStringArrayExtra(EXTRA_NAME))
    }

    /**
     * Handles a `command_broadcast_intent` notification with the given [extras] and returns the intent it broadcast.
     */
    private fun TestScope.sendBroadcastIntentCommand(extras: String): Intent {
        messagingManager.handleMessage(
            notificationData = mapOf(
                NotificationData.MESSAGE to "command_broadcast_intent",
                "intent_action" to TEST_ACTION,
                "intent_package_name" to TEST_PACKAGE,
                "intent_extras" to extras,
            ),
            source = "test",
        )
        advanceUntilIdle()

        return shadowOf(application).broadcastIntents.single { it.action == TEST_ACTION }
    }
}

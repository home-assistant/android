package io.homeassistant.companion.android.phone

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import io.homeassistant.companion.android.common.util.WearDataMessages
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class PhoneSettingsListenerTest {
    private val secret = "0f1e2d3c4b5a69788796a5b4c3d2e1f00112233445566778899aabbccddeeff0"
    private val sentData = DataMap()
    private val dataClient = mockk<DataClient>()
    private val listener = PhoneSettingsListener()

    @BeforeEach
    fun setUp() {
        mockkStatic(PutDataMapRequest::class, Wearable::class)
        every { PutDataMapRequest.create("/config") } returns mockk(relaxed = true) {
            every { dataMap } returns sentData
        }
        every { Wearable.getDataClient(any<Context>()) } returns dataClient
        every { dataClient.putDataItem(any()) } returns Tasks.forResult(mockk())
        listener.favoritesDao = mockk { coEvery { getAllFavorites() } returns emptyList() }
        listener.wearPrefsRepository = mockk { coEvery { getAllTemplateTiles() } returns emptyMap() }
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(PutDataMapRequest::class, Wearable::class)
    }

    private fun requestConfig(secret: String?) {
        val server = Server(
            id = 1,
            _name = "Home",
            connection = ServerConnectionInfo(externalUrl = "http://homeassistant.local:8123", webhookId = "webhook_id", secret = secret),
            session = ServerSessionInfo(refreshToken = "refresh_token"),
            user = ServerUserInfo(),
        )
        listener.serverManager = mockk {
            coEvery { isRegistered() } returns true
            coEvery { getServer() } returns server
        }
        listener.onMessageReceived(mockk<MessageEvent> { every { path } returns "/requestConfig" })
        coVerify(timeout = 5_000) { dataClient.putDataItem(any()) }
    }

    @Test
    fun `Given a registration with a secret when the phone requests the config then the secret is sent`() {
        requestConfig(secret)

        assertEquals(secret, sentData.getString(WearDataMessages.CONFIG_SERVER_SECRET))
        assertEquals("refresh_token", sentData.getString(WearDataMessages.CONFIG_SERVER_REFRESH_TOKEN))
    }

    @Test
    fun `Given a registration without secret when the phone requests the config then an empty secret is sent`() {
        requestConfig(null)

        assertEquals("", sentData.getString(WearDataMessages.CONFIG_SERVER_SECRET))
    }
}

package io.homeassistant.companion.android.settings.wear

import android.app.Application
import android.net.Uri
import app.cash.turbine.turbineScope
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Node
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.prefs.impl.entities.TemplateTileConfig
import io.homeassistant.companion.android.common.util.WearDataMessages
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.fakes.FakeCapabilityClient
import io.homeassistant.companion.android.fakes.FakeNodeClient
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

private const val CAPABILITY_WEAR_APP = "verify_wear_app"

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsWearViewModelTest {

    private val settingsWearRepository: SettingsWearRepository = mockk()
    private lateinit var viewModel: SettingsWearViewModel

    private lateinit var nodeClient: FakeNodeClient
    private lateinit var capabilityClient: FakeCapabilityClient

    @BeforeEach
    fun setup() {
        val application = mockk<Application> {
            every { applicationContext } returns this
            every { packageManager } returns mockk()
        }
        capabilityClient = FakeCapabilityClient(application)
        capabilityClient.capabilities[CAPABILITY_WEAR_APP] = setOf("1234")
        nodeClient = FakeNodeClient(application)
        nodeClient.setNodes(listOf("1234"))
        viewModel = SettingsWearViewModel(settingsWearRepository, application)
    }

    @Test
    fun `Given viewModel initialized when collecting wearNodesWithApp then emits empty set`() {
        assertEquals(emptySet<Node>(), viewModel.wearNodesWithApp.value)
    }

    @Test
    fun `Given viewModel initialized when collecting allConnectedNodes then emits empty list`() {
        assertEquals(emptyList<Node>(), viewModel.allConnectedNodes.value)
    }

    @Test
    fun `Given viewModel initialized when collecting settingsWearOnboardingViewUiState then initial state is correct`() = runTest {
        turbineScope {
            val uiState = viewModel.settingsWearOnboardingViewUiState.testIn(backgroundScope)
            // Initial State, This is from a combined flow
            val initialState = uiState.awaitItem()
            assertEquals(commonR.string.message_no_connected_nodes, initialState.infoTextResourceId)
            assertTrue(initialState.shouldShowRemoteInstallButton)
            assertFalse(initialState.installedOnDevices)
        }
    }

    @Test
    fun `Given wear nodes with app present when findWearDevicesWithApp called then wearNodesWithApp flow emits these nodes`() = runTest {
        capabilityClient.capabilities[CAPABILITY_WEAR_APP] = setOf("1234", "567")

        val expectedNodes = capabilityClient.getNodes(CAPABILITY_WEAR_APP)
        viewModel.findWearDevicesWithApp(capabilityClient)

        assertEquals(expectedNodes, viewModel.wearNodesWithApp.value)
    }

    @Test
    fun `Given wear nodes present when findAllWearDevices called then allConnectedNodes flow emits these nodes`() = runTest {
        nodeClient.setNodes(listOf("1", "2", "3"))

        val expectedNodes: List<Node?>? = nodeClient.connectedNodes.result
        // Verify that the test is properly setup
        assertEquals(3, expectedNodes?.size)
        viewModel.findAllWearDevices(nodeClient)

        assertEquals(expectedNodes, viewModel.allConnectedNodes.value)
    }

    @Test
    fun `Given wear nodes without app when findAllWearDevices called then UI state shows message_missing_all`() = runTest {
        turbineScope {
            val uiState = viewModel.settingsWearOnboardingViewUiState.testIn(backgroundScope)
            viewModel.findAllWearDevices(nodeClient)

            val nodes = viewModel.allConnectedNodes.value
            assertEquals(nodes, nodeClient.connectedNodes.result)

            val newState = uiState.expectMostRecentItem()
            assertEquals(commonR.string.message_missing_all, newState.infoTextResourceId)
            assertTrue(newState.shouldShowRemoteInstallButton)
            assertFalse(newState.installedOnDevices)
        }
    }

    @Test
    fun `Given all wear nodes have app installed when findAllWearDevices and findWearDevicesWithApp called then installedOnDevices is true`() = runTest {
        turbineScope {
            val uiState = viewModel.settingsWearOnboardingViewUiState.testIn(backgroundScope)
            viewModel.findAllWearDevices(nodeClient)
            viewModel.findWearDevicesWithApp(capabilityClient)
            val newState = uiState.expectMostRecentItem()
            assertTrue(newState.installedOnDevices)
        }
    }

    @Test
    fun `Given some wear nodes have app installed when findAllWearDevices and findWearDevicesWithApp called then installedOnDevices is true`() = runTest {
        turbineScope {
            val uiState = viewModel.settingsWearOnboardingViewUiState.testIn(backgroundScope)
            nodeClient.setNodes(listOf("123", "1234"))

            viewModel.findAllWearDevices(nodeClient)
            val expectedNodesWithoutApp = nodeClient.connectedNodes.result
            assertEquals(expectedNodesWithoutApp, viewModel.allConnectedNodes.value)

            capabilityClient.capabilities[CAPABILITY_WEAR_APP] = setOf("1234")
            val expectedNodesWithApp = capabilityClient.getNodes(CAPABILITY_WEAR_APP)
            viewModel.findWearDevicesWithApp(capabilityClient)
            assertEquals(expectedNodesWithApp, viewModel.wearNodesWithApp.value)

            val newState = uiState.expectMostRecentItem()
            assertTrue(newState.installedOnDevices)
        }
    }

    @Nested
    inner class ConfigFromWearTest {
        @JvmField
        @RegisterExtension
        val mainDispatcherExtension = MainDispatcherJUnit5Extension()

        // The only value of the config that is a valid secret, so the secret can't come from another key
        private val secret = "0f1e2d3c4b5a69788796a5b4c3d2e1f00112233445566778899aabbccddeeff0"
        private val registeredServer = slot<WearServer>()
        private val renderedServer = slot<WearServer>()

        @BeforeEach
        fun setUpWear() {
            coEvery { settingsWearRepository.registerRefreshToken(capture(registeredServer), "refresh_token") } answers {
                registeredServer.captured.copy(accessToken = "access_token")
            }
            coEvery { settingsWearRepository.getEntities(any()) } returns emptyList()
            coEvery { settingsWearRepository.renderTemplate(capture(renderedServer), any()) } returns "rendered"
            mockkStatic(DataMapItem::class)
        }

        @AfterEach
        fun tearDownWear() {
            unmockkStatic(DataMapItem::class)
        }

        private fun receiveConfig(configure: DataMap.() -> Unit) {
            val data = DataMap().apply {
                putBoolean(WearDataMessages.CONFIG_IS_AUTHENTICATED, true)
                putInt(WearDataMessages.CONFIG_SERVER_ID, 1)
                putString(WearDataMessages.CONFIG_SERVER_EXTERNAL_URL, "http://homeassistant.local:8123")
                putString(WearDataMessages.CONFIG_SERVER_WEBHOOK_ID, "webhook_id")
                putString(WearDataMessages.CONFIG_SERVER_REFRESH_TOKEN, "refresh_token")
                putString(
                    WearDataMessages.CONFIG_TEMPLATE_TILES,
                    kotlinJsonMapper.encodeToString(mapOf(1 to TemplateTileConfig("{{ 1 }}", 0))),
                )
                configure()
            }
            val item = mockk<DataItem> {
                every { uri } returns mockk<Uri> { every { path } returns "/config" }
            }
            every { DataMapItem.fromDataItem(item) } returns mockk { every { dataMap } returns data }
            val event = mockk<DataEvent> {
                every { type } returns DataEvent.TYPE_CHANGED
                every { dataItem } returns item
            }
            viewModel.onDataChanged(
                mockk<DataEventBuffer>(relaxed = true) { every { iterator() } returns mutableListOf(event).iterator() },
            )
        }

        @Test
        fun `Given a secret in the config of the watch when rendering its templates then the secret is used`() = runTest {
            receiveConfig { putString(WearDataMessages.CONFIG_SERVER_SECRET, secret) }
            advanceUntilIdle()

            coVerify { settingsWearRepository.renderTemplate(any(), "{{ 1 }}") }
            assertNotNull(registeredServer.captured.secret)
            assertSame(registeredServer.captured.secret, renderedServer.captured.secret)
        }

        @Test
        fun `Given no secret in the config of an older watch app when rendering its templates then no secret is used`() = runTest {
            receiveConfig {}
            advanceUntilIdle()

            coVerify { settingsWearRepository.renderTemplate(any(), "{{ 1 }}") }
            assertNull(registeredServer.captured.secret)
            assertNull(renderedServer.captured.secret)
        }

        @Test
        fun `Given the same registration in a new config of the watch when receiving it then the server is kept`() = runTest {
            receiveConfig {}
            advanceUntilIdle()
            receiveConfig {}
            advanceUntilIdle()

            coVerify(exactly = 1) { settingsWearRepository.registerRefreshToken(any(), any()) }
        }

        @Test
        fun `Given the watch registered again to encrypt its webhooks when receiving its config then its new webhook and secret are used`() = runTest {
            receiveConfig {}
            advanceUntilIdle()
            receiveConfig {
                putString(WearDataMessages.CONFIG_SERVER_WEBHOOK_ID, "new_webhook_id")
                putString(WearDataMessages.CONFIG_SERVER_SECRET, secret)
            }
            advanceUntilIdle()

            coVerify(exactly = 2) { settingsWearRepository.registerRefreshToken(any(), any()) }
            assertEquals("new_webhook_id", renderedServer.captured.webhookId)
            assertNotNull(renderedServer.captured.secret)
        }
    }
}

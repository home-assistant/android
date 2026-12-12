package io.homeassistant.companion.android.thread

import android.content.IntentSender
import android.os.Build
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Status
import com.google.android.gms.tasks.OnFailureListener
import com.google.android.gms.tasks.OnSuccessListener
import com.google.android.gms.tasks.Task
import com.google.android.gms.threadnetwork.IntentSenderResult
import com.google.android.gms.threadnetwork.IsPreferredCredentialsResult
import com.google.android.gms.threadnetwork.ThreadNetworkClient
import com.google.android.gms.threadnetwork.ThreadNetworkCredentials
import com.google.android.gms.threadnetwork.ThreadNetworkStatusCodes
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.ThreadDatasetResponse
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.database.server.Server
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import java.util.stream.Stream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.fail
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadManagerImplTest {

    private val serverManager: ServerManager = mockk(relaxed = true)
    private val threadNetworkClient: ThreadNetworkClient = mockk(relaxed = true)
    private val webSocketRepository: WebSocketRepository = mockk(relaxed = true)

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    private fun createManager(
        isAutomotive: Boolean = false,
        sdkInt: Int = Build.VERSION_CODES.O_MR1,
    ): ThreadManagerImpl {
        SdkVersion.sdkInt = sdkInt
        return ThreadManagerImpl(
            serverManager = serverManager,
            isAutomotive = isAutomotive,
            threadNetworkClient = threadNetworkClient,
        )
    }

    @Test
    fun `Given SDK before O_MR1 when appSupportsThread then returns false`() {
        assertFalse(createManager(sdkInt = Build.VERSION_CODES.O).appSupportsThread())
    }

    @Test
    fun `Given automotive device when appSupportsThread then returns false`() {
        assertFalse(createManager(isAutomotive = true).appSupportsThread())
    }

    @Test
    fun `Given SDK O_MR1 plus and not automotive when appSupportsThread then returns true`() {
        assertTrue(createManager().appSupportsThread())
    }

    @Test
    fun `Given not registered when coreSupportsThread then returns false`() = runTest {
        coEvery { serverManager.isRegistered() } returns false
        assertFalse(createManager().coreSupportsThread(serverId = 1))
    }

    @Test
    fun `Given non-admin user when coreSupportsThread then returns false`() = runTest {
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.getServer(1) } returns mockServer(isAdmin = false)
        assertFalse(createManager().coreSupportsThread(serverId = 1))
    }

    @Test
    fun `Given server before 2023_3 when coreSupportsThread then returns false`() = runTest {
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.getServer(1) } returns mockServer(isAdmin = true)
        coEvery { serverManager.webSocketRepository(1) } returns webSocketRepository
        coEvery { webSocketRepository.getConfig() } returns mockk(relaxed = true) {
            every { components } returns listOf("thread")
            every { version } returns "2023.2.5"
        }

        assertFalse(createManager().coreSupportsThread(serverId = 1))
    }

    @Test
    fun `Given server 2023_3 plus with thread component when coreSupportsThread then returns true`() = runTest {
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.getServer(1) } returns mockServer(isAdmin = true)
        coEvery { serverManager.webSocketRepository(1) } returns webSocketRepository
        coEvery { webSocketRepository.getConfig() } returns mockk(relaxed = true) {
            every { components } returns listOf("thread", "light")
            every { version } returns "2024.1.0"
        }

        assertTrue(createManager().coreSupportsThread(serverId = 1))
    }

    @Test
    fun `Given app unsupported when export then returns AppUnsupported`() = runTest {
        val result = createManager(isAutomotive = true).exportPreferredDataset(serverId = 1)

        assertInstanceOf(ThreadManager.SyncResult.AppUnsupported::class.java, result)
    }

    @Test
    fun `Given server unsupported when export then returns ServerUnsupported`() = runTest {
        stubServerSupport(coreSupports = false)

        val result = createManager().exportPreferredDataset(serverId = 1)

        assertInstanceOf(ThreadManager.SyncResult.ServerUnsupported::class.java, result)
    }

    @Test
    fun `Given device has no dataset when export then returns NoneHaveCredentials`() = runTest {
        stubServerSupport(coreSupports = true)
        mockPreferredCredentials(intentSender = null)

        val result = createManager().exportPreferredDataset(serverId = 1)

        assertInstanceOf(ThreadManager.SyncResult.NoneHaveCredentials::class.java, result)
    }

    @Test
    fun `Given device dataset is app-preferred when export then returns OnlyOnServer not imported`() = runTest {
        stubServerSupport(coreSupports = true)
        mockPreferredCredentials(intentSender = mockk())
        val appCredentials: ThreadNetworkCredentials = mockk(relaxed = true)
        every { threadNetworkClient.allCredentials } returns successTask(listOf(appCredentials))
        every { threadNetworkClient.isPreferredCredentials(appCredentials) } returns
            successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_MATCHED)

        val result = assertInstanceOf(
            ThreadManager.SyncResult.OnlyOnServer::class.java,
            createManager().exportPreferredDataset(serverId = 1),
        )
        assertFalse(result.imported)
    }

    @Test
    fun `Given device has non-app-preferred dataset when export then returns OnlyOnDevice with intent`() = runTest {
        stubServerSupport(coreSupports = true)
        val deviceIntent: IntentSender = mockk()
        mockPreferredCredentials(intentSender = deviceIntent)
        every { threadNetworkClient.allCredentials } returns successTask(emptyList())

        val result = assertInstanceOf(
            ThreadManager.SyncResult.OnlyOnDevice::class.java,
            createManager().exportPreferredDataset(serverId = 1),
        )
        assertEquals(deviceIntent, result.exportIntent)
    }

    @Test
    fun `Given LOCAL_NETWORK_NOT_CONNECTED ApiException when export then returns NotConnected`() = runTest {
        stubServerSupport(coreSupports = true)
        val status = mockk<Status>(relaxed = true) {
            every { statusCode } returns ThreadNetworkStatusCodes.LOCAL_NETWORK_NOT_CONNECTED
        }
        every { threadNetworkClient.preferredCredentials } returns failureTask(ApiException(status))

        val result = createManager().exportPreferredDataset(serverId = 1)

        assertInstanceOf(ThreadManager.SyncResult.NotConnected::class.java, result)
    }

    @Test
    fun `Given generic exception when export then exception propagates`() = runTest {
        stubServerSupport(coreSupports = true)
        every { threadNetworkClient.preferredCredentials } returns failureTask(IllegalStateException("boom"))

        try {
            createManager().exportPreferredDataset(serverId = 1)
            fail { "Should have failed" }
        } catch (_: IllegalStateException) {
        }
    }

    @Test
    fun `Given server has a preferred dataset when getPreferredDatasetFromServer then returns it`() = runTest {
        coEvery { serverManager.webSocketRepository(1) } returns webSocketRepository
        val preferred = dataset(datasetId = "preferred-id", preferred = true)
        coEvery { webSocketRepository.getThreadDatasets() } returns listOf(
            dataset(datasetId = "other-id", preferred = false),
            preferred,
        )

        assertEquals(preferred, createManager().getPreferredDatasetFromServer(serverId = 1))
    }

    @Test
    fun `Given server datasets but none preferred when getPreferredDatasetFromServer then returns null`() = runTest {
        coEvery { serverManager.webSocketRepository(1) } returns webSocketRepository
        coEvery { webSocketRepository.getThreadDatasets() } returns listOf(
            dataset(datasetId = "a", preferred = false),
            dataset(datasetId = "b", preferred = false),
        )

        assertNull(createManager().getPreferredDatasetFromServer(serverId = 1))
    }

    @Test
    fun `Given server returns no datasets when getPreferredDatasetFromServer then returns null`() = runTest {
        coEvery { serverManager.webSocketRepository(1) } returns webSocketRepository
        coEvery { webSocketRepository.getThreadDatasets() } returns null

        assertNull(createManager().getPreferredDatasetFromServer(serverId = 1))
    }

    @Nested
    inner class SyncPreferredDatasetTests {

        @Test
        fun `Given app unsupported when sync then returns AppUnsupported`() = runTest {
            val result = createManager(isAutomotive = true).syncPreferredDataset(serverId = 1, scope = this)

            assertInstanceOf(ThreadManager.SyncResult.AppUnsupported::class.java, result)
        }

        @Test
        fun `Given server unsupported when sync then returns ServerUnsupported`() = runTest {
            stubServerSupport(coreSupports = false)

            val result = createManager().syncPreferredDataset(serverId = 1, scope = this)

            assertInstanceOf(ThreadManager.SyncResult.ServerUnsupported::class.java, result)
        }

        @Test
        fun `Given neither device nor server has a dataset when sync then returns NoneHaveCredentials`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            mockPreferredCredentials(intentSender = null)
            coEvery { webSocketRepository.getThreadDatasets() } returns emptyList()

            val result = createManager().syncPreferredDataset(serverId = 1, scope = this)

            assertInstanceOf(ThreadManager.SyncResult.NoneHaveCredentials::class.java, result)
        }

        @Test
        fun `Given only the server has a dataset and import succeeds when sync then returns OnlyOnServer imported`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            mockPreferredCredentials(intentSender = null)
            coEvery { webSocketRepository.getThreadDatasets() } returns
                listOf(dataset(datasetId = "server", preferred = true))
            // No TLV on the server, so the import is a no-op that completes successfully
            coEvery { webSocketRepository.getThreadDatasetTlv(any()) } returns null

            val result = assertInstanceOf(
                ThreadManager.SyncResult.OnlyOnServer::class.java,
                createManager().syncPreferredDataset(serverId = 1, scope = this),
            )
            assertTrue(result.imported)
        }

        @Test
        fun `Given only the server has a dataset and import fails when sync then returns OnlyOnServer not imported`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            mockPreferredCredentials(intentSender = null)
            coEvery { webSocketRepository.getThreadDatasets() } returns
                listOf(dataset(datasetId = "server", preferred = true))
            coEvery { webSocketRepository.getThreadDatasetTlv(any()) } throws RuntimeException("import boom")

            val result = assertInstanceOf(
                ThreadManager.SyncResult.OnlyOnServer::class.java,
                createManager().syncPreferredDataset(serverId = 1, scope = this),
            )
            assertFalse(result.imported)
        }

        @Test
        fun `Given only the device has a dataset when sync then returns OnlyOnDevice with intent`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            val deviceIntent: IntentSender = mockk()
            mockPreferredCredentials(intentSender = deviceIntent)
            coEvery { webSocketRepository.getThreadDatasets() } returns emptyList()

            val result = assertInstanceOf(
                ThreadManager.SyncResult.OnlyOnDevice::class.java,
                createManager().syncPreferredDataset(serverId = 1, scope = this),
            )
            assertEquals(deviceIntent, result.exportIntent)
        }

        @Test
        fun `Given both have datasets and neither is device-preferred when sync then exports from device`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            val deviceIntent: IntentSender = mockk()
            mockPreferredCredentials(intentSender = deviceIntent)
            coEvery { webSocketRepository.getThreadDatasets() } returns
                listOf(dataset(datasetId = "server", preferred = true))
            every { threadNetworkClient.allCredentials } returns successTask(emptyList())
            // No TLV on the server, so the device is found to prefer neither credential
            coEvery { webSocketRepository.getThreadDatasetTlv(any()) } returns null

            val result = assertInstanceOf(
                ThreadManager.SyncResult.AllHaveCredentials::class.java,
                createManager().syncPreferredDataset(serverId = 1, scope = this),
            )
            assertEquals(false, result.matches)
            assertEquals(false, result.fromApp)
            assertNull(result.updated)
            assertEquals(deviceIntent, result.exportIntent)
        }

        @Test
        fun `Given both have datasets and the comparison fails when sync then returns AllHaveCredentials with nulls`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            mockPreferredCredentials(intentSender = mockk())
            coEvery { webSocketRepository.getThreadDatasets() } returns
                listOf(dataset(datasetId = "server", preferred = true))
            coEvery { webSocketRepository.getThreadDatasetTlv(any()) } throws RuntimeException("compare boom")

            val result = assertInstanceOf(
                ThreadManager.SyncResult.AllHaveCredentials::class.java,
                createManager().syncPreferredDataset(serverId = 1, scope = this),
            )
            assertNull(result.matches)
            assertNull(result.fromApp)
            assertNull(result.updated)
            assertNull(result.exportIntent)
        }

        @Test
        fun `Given the device already prefers the server dataset when sync then matches without exporting`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            mockPreferredCredentials(intentSender = mockk())
            coEvery { webSocketRepository.getThreadDatasets() } returns
                listOf(dataset(datasetId = "server", preferred = true))
            // The server TLV maps (statically) to credentials the device reports as its preferred ones
            coEvery { webSocketRepository.getThreadDatasetTlv(any()) } returns mockk {
                every { tlvAsByteArray } returns byteArrayOf(1, 2, 3)
            }
            val serverCredentials: ThreadNetworkCredentials = mockk(relaxed = true)
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } returns serverCredentials
            every { threadNetworkClient.isPreferredCredentials(serverCredentials) } returns
                successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_MATCHED)

            val result = assertInstanceOf(
                ThreadManager.SyncResult.AllHaveCredentials::class.java,
                createManager().syncPreferredDataset(serverId = 1, scope = this),
            )
            assertEquals(true, result.matches)
            assertEquals(true, result.fromApp)
            assertNull(result.updated)
            assertNull(result.exportIntent)
        }

        @Test
        fun `Given the device prefers an app-added dataset when sync then updates the device to the server dataset`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            mockPreferredCredentials(intentSender = mockk())
            coEvery { webSocketRepository.getThreadDatasets() } returns
                listOf(dataset(datasetId = "server", preferred = true))
            // No TLV, so the device does not prefer the server dataset directly...
            coEvery { webSocketRepository.getThreadDatasetTlv(any()) } returns null
            // ...but it does prefer a credential this app added previously
            mockDeviceCredentialPrefersApp()

            val result = assertInstanceOf(
                ThreadManager.SyncResult.AllHaveCredentials::class.java,
                createManager().syncPreferredDataset(serverId = 1, scope = this),
            )
            assertEquals(false, result.matches)
            assertEquals(true, result.fromApp)
            assertEquals(true, result.updated)
            assertNull(result.exportIntent)
        }

        @Test
        fun `Given a foreign-sourced server dataset preferred via an app credential when sync then removes it`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            mockPreferredCredentials(intentSender = mockk())
            // The server's preferred dataset reports it originated from another app (not HA), so HA
            // should stop managing it: remove its own contributed credential without re-importing.
            coEvery { webSocketRepository.getThreadDatasets() } returns
                listOf(dataset(datasetId = "server", preferred = true, source = "Google"))
            // No TLV, so the device does not prefer the server dataset directly...
            coEvery { webSocketRepository.getThreadDatasetTlv(any()) } returns null
            // ...but it does prefer a credential this app added previously, which is what lets HA
            // remove it. A credential added by another app could not be removed here (see the
            // "neither is device-preferred" test, which exports instead of removing).
            mockDeviceCredentialPrefersApp()

            val result = assertInstanceOf(
                ThreadManager.SyncResult.AllHaveCredentials::class.java,
                createManager().syncPreferredDataset(serverId = 1, scope = this),
            )
            assertEquals(false, result.matches)
            assertEquals(true, result.fromApp)
            assertEquals(false, result.updated)
            assertNull(result.exportIntent)
        }

        @Test
        fun `Given another tracked border agent ID when sync imports the server dataset then both IDs stay tracked`() = runTest {
            stubServerSupport(coreSupports = true)
            mockOrphanCleanup()
            mockPreferredCredentials(intentSender = null)
            val serverBorderAgentId = "0123456789abcdef0123456789abcdef"
            coEvery { webSocketRepository.getThreadDatasets() } returns listOf(
                dataset(datasetId = "server", preferred = true).copy(preferredBorderAgentId = serverBorderAgentId),
            )
            // No TLV on the server, so the import is a no-op that completes successfully
            coEvery { webSocketRepository.getThreadDatasetTlv(any()) } returns null
            coEvery { serverManager.integrationRepository(1).getThreadBorderAgentIds() } returns
                listOf("stored-earlier")

            createManager().syncPreferredDataset(serverId = 1, scope = this)

            coVerify {
                serverManager.integrationRepository(1).setThreadBorderAgentIds(
                    listOf("stored-earlier", serverBorderAgentId),
                )
            }
        }

        @Test
        fun `Given a credential that cannot be deleted when sync removes app credentials then its ID stays tracked`() = runTest {
            stubServerSupport(coreSupports = true)
            mockPreferredCredentials(intentSender = mockk())
            coEvery { webSocketRepository.getThreadDatasets() } returns
                listOf(dataset(datasetId = "server", preferred = true, source = "Google"))
            coEvery { webSocketRepository.getThreadDatasetTlv(any()) } returns null
            mockDeviceCredentialPrefersApp()
            val deletableId = "aaaaaaaaaaaaaaaa"
            val stuckId = "bbbbbbbbbbbbbbbb"
            coEvery { serverManager.servers() } returns listOf(mockk(relaxed = true) { every { id } returns 1 })
            coEvery { serverManager.integrationRepository(1).getThreadBorderAgentIds() } returns
                listOf(deletableId, stuckId)
            every { threadNetworkClient.removeCredentials(any()) } returns voidSuccessTask()
            every {
                threadNetworkClient.removeCredentials(match { String(it.id) == stuckId })
            } returns failureTask(IllegalStateException("delete boom"))

            createManager().syncPreferredDataset(serverId = 1, scope = this)

            coVerify { serverManager.integrationRepository(1).setThreadBorderAgentIds(listOf(stuckId)) }
        }
    }

    @Nested
    inner class NetworkNameFromTlvTests {

        @Test
        fun `Given a valid TLV when networkNameFromTlv then returns the embedded network name`() {
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } returns mockk(relaxed = true) {
                every { networkName } returns "MyNetwork"
            }

            assertEquals("MyNetwork", createManager().networkNameFromTlv(byteArrayOf(1, 2, 3)))
        }

        @Test
        fun `Given a malformed TLV when networkNameFromTlv then returns null`() {
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } throws
                IllegalArgumentException("bad TLV")

            assertNull(createManager().networkNameFromTlv(byteArrayOf(1, 2, 3)))
        }
    }

    @Nested
    inner class PredictPreferredOutcomeTests {

        private val prospective: ThreadNetworkCredentials = mockk(relaxed = true)

        private fun mockProspective() {
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } returns prospective
        }

        @Test
        fun `Given a malformed TLV when predict then returns Unknown`() = runTest {
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } throws
                IllegalArgumentException("bad TLV")

            val result = createManager().predictPreferredOutcome(byteArrayOf(1))

            assertInstanceOf(ThreadManager.PreflightOutcome.Unknown::class.java, result)
        }

        @Test
        fun `Given the credential is already preferred when predict then returns AlreadyPreferred`() = runTest {
            mockProspective()
            every { threadNetworkClient.isPreferredCredentials(prospective) } returns
                successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_MATCHED)

            val result = createManager().predictPreferredOutcome(byteArrayOf(1))

            assertInstanceOf(ThreadManager.PreflightOutcome.AlreadyPreferred::class.java, result)
        }

        @Test
        fun `Given the preferred check fails when predict then returns Unknown`() = runTest {
            mockProspective()
            every { threadNetworkClient.isPreferredCredentials(prospective) } returns
                failureTask(IllegalStateException("boom"))

            val result = createManager().predictPreferredOutcome(byteArrayOf(1))

            assertInstanceOf(ThreadManager.PreflightOutcome.Unknown::class.java, result)
        }

        @Test
        fun `Given the app owns a different preferred credential when predict then returns AppCredentialPreferred`() = runTest {
            mockProspective()
            every { threadNetworkClient.isPreferredCredentials(prospective) } returns
                successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_NOT_MATCHED)
            val appCredential: ThreadNetworkCredentials = mockk(relaxed = true) {
                every { networkName } returns "OtherNetwork"
            }
            every { threadNetworkClient.allCredentials } returns successTask(listOf(appCredential))
            every { threadNetworkClient.isPreferredCredentials(appCredential) } returns
                successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_MATCHED)

            val result = assertInstanceOf(
                ThreadManager.PreflightOutcome.AppCredentialPreferred::class.java,
                createManager().predictPreferredOutcome(byteArrayOf(1)),
            )
            assertEquals("OtherNetwork", result.networkName)
        }

        @Test
        fun `Given the device has no preferred credential when predict then returns NoPreferredNetwork without reading app credentials`() = runTest {
            mockProspective()
            every { threadNetworkClient.isPreferredCredentials(prospective) } returns
                successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_NOT_FOUND)

            val result = createManager().predictPreferredOutcome(byteArrayOf(1))

            assertInstanceOf(ThreadManager.PreflightOutcome.NoPreferredNetwork::class.java, result)
            verify(exactly = 0) { threadNetworkClient.allCredentials }
        }

        @Test
        fun `Given the device is not on a local network when predict then returns NotOnLocalNetwork`() = runTest {
            mockProspective()
            val status = mockk<Status>(relaxed = true) {
                every { statusCode } returns ThreadNetworkStatusCodes.LOCAL_NETWORK_NOT_CONNECTED
            }
            every { threadNetworkClient.isPreferredCredentials(prospective) } returns failureTask(ApiException(status))

            val result = createManager().predictPreferredOutcome(byteArrayOf(1))

            assertInstanceOf(ThreadManager.PreflightOutcome.NotOnLocalNetwork::class.java, result)
        }

        @Test
        fun `Given another network is preferred and the app owns no credentials when predict then returns OtherNetworkPreferred`() = runTest {
            mockProspective()
            every { threadNetworkClient.isPreferredCredentials(prospective) } returns
                successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_NOT_MATCHED)
            every { threadNetworkClient.allCredentials } returns successTask(emptyList())

            val result = createManager().predictPreferredOutcome(byteArrayOf(1))

            assertInstanceOf(ThreadManager.PreflightOutcome.OtherNetworkPreferred::class.java, result)
        }

        @Test
        fun `Given the app owns only non-preferred credentials when predict then returns OtherNetworkPreferred`() = runTest {
            mockProspective()
            every { threadNetworkClient.isPreferredCredentials(prospective) } returns
                successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_NOT_MATCHED)
            val appCredential: ThreadNetworkCredentials = mockk(relaxed = true)
            every { threadNetworkClient.allCredentials } returns successTask(listOf(appCredential))
            every { threadNetworkClient.isPreferredCredentials(appCredential) } returns
                successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_NOT_MATCHED)

            val result = createManager().predictPreferredOutcome(byteArrayOf(1))

            assertInstanceOf(ThreadManager.PreflightOutcome.OtherNetworkPreferred::class.java, result)
        }

        @Test
        fun `Given the app credentials cannot be read when predict then returns OtherNetworkPreferred`() = runTest {
            mockProspective()
            every { threadNetworkClient.isPreferredCredentials(prospective) } returns
                successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_NOT_MATCHED)
            every { threadNetworkClient.allCredentials } returns failureTask(IllegalStateException("boom"))

            val result = createManager().predictPreferredOutcome(byteArrayOf(1))

            assertInstanceOf(ThreadManager.PreflightOutcome.OtherNetworkPreferred::class.java, result)
        }
    }

    @Nested
    inner class AddCredentialToDeviceTests {

        private val borderAgentId = "0123456789abcdef0123456789abcdef"
        private val credentials: ThreadNetworkCredentials = mockk(relaxed = true)

        private fun mockAdd(postAddResult: Int?) {
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } returns credentials
            mockOrphanCleanup()
            every { threadNetworkClient.addCredentials(any(), credentials) } returns voidSuccessTask()
            every { threadNetworkClient.isPreferredCredentials(credentials) } returns if (postAddResult != null) {
                successTask(postAddResult)
            } else {
                failureTask(IllegalStateException("boom"))
            }
        }

        @Test
        fun `Given the added credential becomes preferred when add then returns Preferred and tracks the ID`() = runTest {
            mockAdd(postAddResult = IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_MATCHED)
            coEvery { serverManager.integrationRepository(1).getThreadBorderAgentIds() } returns
                listOf("existing-id")

            val result = createManager().addCredentialToDevice(
                serverId = 1,
                tlv = byteArrayOf(1),
                borderAgentId = borderAgentId,
            )

            assertInstanceOf(ThreadManager.AddCredentialResult.Preferred::class.java, result)
            coVerify {
                serverManager.integrationRepository(1).setThreadBorderAgentIds(
                    listOf("existing-id", borderAgentId),
                )
            }
        }

        @Test
        fun `Given the device keeps another preferred credential when add then returns NotPreferred`() = runTest {
            mockAdd(postAddResult = IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_NOT_MATCHED)

            val result = createManager().addCredentialToDevice(
                serverId = 1,
                tlv = byteArrayOf(1),
                borderAgentId = borderAgentId,
            )

            assertInstanceOf(ThreadManager.AddCredentialResult.NotPreferred::class.java, result)
        }

        @Test
        fun `Given the post-add check fails when add then returns PreferredUnknown`() = runTest {
            mockAdd(postAddResult = null)

            val result = createManager().addCredentialToDevice(
                serverId = 1,
                tlv = byteArrayOf(1),
                borderAgentId = borderAgentId,
            )

            assertInstanceOf(ThreadManager.AddCredentialResult.PreferredUnknown::class.java, result)
        }

        @Test
        fun `Given the device refuses the credential when add then the exception propagates`() = runTest {
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } returns credentials
            mockOrphanCleanup()
            every { threadNetworkClient.addCredentials(any(), credentials) } returns
                failureTask(IllegalStateException("add boom"))

            try {
                createManager().addCredentialToDevice(serverId = 1, tlv = byteArrayOf(1), borderAgentId = borderAgentId)
                fail { "Should have failed" }
            } catch (_: IllegalStateException) {
            }
        }

        @ParameterizedTest
        @MethodSource("io.homeassistant.companion.android.thread.ThreadManagerImplTest#knownAddFailures")
        fun `Given the device refuses the credential for a known reason when add then throws AddCredentialException`(
            statusCode: Int,
            expected: ThreadManager.AddCredentialFailure,
        ) = runTest {
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } returns credentials
            mockOrphanCleanup()
            val status = mockk<Status>(relaxed = true) { every { this@mockk.statusCode } returns statusCode }
            every { threadNetworkClient.addCredentials(any(), credentials) } returns failureTask(ApiException(status))

            try {
                createManager().addCredentialToDevice(serverId = 1, tlv = byteArrayOf(1), borderAgentId = borderAgentId)
                fail { "Should have failed" }
            } catch (e: ThreadManager.AddCredentialException) {
                assertEquals(expected, e.failure)
            }
        }

        @Test
        fun `Given the device refuses the credential when add then the ID is tracked and dropped again`() = runTest {
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } returns credentials
            mockOrphanCleanup()
            every { threadNetworkClient.addCredentials(any(), credentials) } returns
                failureTask(IllegalStateException("add boom"))
            val repository: IntegrationRepository = mockk(relaxed = true)
            coEvery { serverManager.integrationRepository(1) } returns repository
            coEvery { repository.getThreadBorderAgentIds() } returnsMany listOf(
                listOf("existing-id"),
                listOf("existing-id"),
                listOf("existing-id", borderAgentId),
            )

            try {
                createManager().addCredentialToDevice(serverId = 1, tlv = byteArrayOf(1), borderAgentId = borderAgentId)
                fail { "Should have failed" }
            } catch (_: IllegalStateException) {
            }

            coVerifyOrder {
                repository.setThreadBorderAgentIds(listOf("existing-id", borderAgentId))
                repository.setThreadBorderAgentIds(listOf("existing-id"))
            }
        }

        @Test
        fun `Given add is cancelled before the device answers when add then the ID stays tracked`() = runTest {
            mockkStatic(ThreadNetworkCredentials::class)
            every { ThreadNetworkCredentials.fromActiveOperationalDataset(any()) } returns credentials
            mockOrphanCleanup()
            every { threadNetworkClient.addCredentials(any(), credentials) } returns pendingTask()
            val repository: IntegrationRepository = mockk(relaxed = true)
            coEvery { serverManager.integrationRepository(1) } returns repository
            coEvery { repository.getThreadBorderAgentIds() } returns listOf("existing-id")
            val manager = createManager()

            val job = launch {
                manager.addCredentialToDevice(serverId = 1, tlv = byteArrayOf(1), borderAgentId = borderAgentId)
            }
            advanceUntilIdle()
            job.cancelAndJoin()

            coVerify(exactly = 1) { repository.setThreadBorderAgentIds(any()) }
            coVerify { repository.setThreadBorderAgentIds(listOf("existing-id", borderAgentId)) }
        }
    }

    private fun <T> pendingTask(): Task<T> = mockk {
        every { addOnSuccessListener(any()) } returns this@mockk
        every { addOnFailureListener(any()) } returns this@mockk
    }

    private fun dataset(datasetId: String, preferred: Boolean, source: String = "HomeAssistant") = ThreadDatasetResponse(
        datasetId = datasetId,
        extendedPanId = "extended-pan-id",
        networkName = "network-$datasetId",
        panId = "pan-id",
        preferred = preferred,
        source = source,
    )

    private fun stubServerSupport(coreSupports: Boolean) {
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.getServer(1) } returns mockServer(isAdmin = true)
        coEvery { serverManager.webSocketRepository(1) } returns webSocketRepository
        coEvery { webSocketRepository.getConfig() } returns mockk(relaxed = true) {
            every { components } returns if (coreSupports) listOf("thread") else listOf("light")
            every { version } returns "2024.1.0"
        }
    }

    private fun mockOrphanCleanup() {
        every { threadNetworkClient.removeCredentials(any()) } returns voidSuccessTask()
    }

    private fun mockDeviceCredentialPrefersApp() {
        val appCredentials: ThreadNetworkCredentials = mockk(relaxed = true)
        every { threadNetworkClient.allCredentials } returns successTask(listOf(appCredentials))
        every { threadNetworkClient.isPreferredCredentials(appCredentials) } returns
            successTask(IsPreferredCredentialsResult.PREFERRED_CREDENTIALS_MATCHED)
    }

    private fun mockPreferredCredentials(intentSender: IntentSender?) {
        val result: IntentSenderResult = mockk(relaxed = true) {
            every { this@mockk.intentSender } returns intentSender
        }
        every { threadNetworkClient.preferredCredentials } returns successTask(result)
    }

    private fun mockServer(isAdmin: Boolean): Server = mockk(relaxed = true) {
        every { user } returns mockk(relaxed = true) {
            every { this@mockk.isAdmin } returns isAdmin
        }
    }

    private fun <T> successTask(result: T): Task<T> = mockk {
        every { addOnSuccessListener(any()) } answers {
            firstArg<OnSuccessListener<T>>().onSuccess(result)
            this@mockk
        }
        every { addOnFailureListener(any()) } returns this@mockk
    }

    private fun voidSuccessTask(): Task<Void> = mockk {
        every { addOnSuccessListener(any()) } answers {
            firstArg<OnSuccessListener<Void>>().onSuccess(null)
            this@mockk
        }
        every { addOnFailureListener(any()) } returns this@mockk
    }

    private fun <T> failureTask(cause: Exception): Task<T> = mockk {
        every { addOnSuccessListener(any()) } returns this@mockk
        every { addOnFailureListener(any()) } answers {
            firstArg<OnFailureListener>().onFailure(cause)
            this@mockk
        }
    }

    companion object {
        @JvmStatic
        fun knownAddFailures(): Stream<Arguments> = Stream.of(
            Arguments.of(
                ThreadNetworkStatusCodes.LOCAL_NETWORK_NOT_CONNECTED,
                ThreadManager.AddCredentialFailure.NotOnLocalNetwork,
            ),
            Arguments.of(
                ThreadNetworkStatusCodes.PERMISSION_DENIED,
                ThreadManager.AddCredentialFailure.OwnedByOtherApp,
            ),
            Arguments.of(
                ThreadNetworkStatusCodes.MAX_STORAGE_SIZE_EXCEEDED,
                ThreadManager.AddCredentialFailure.StorageFull,
            ),
        )
    }
}

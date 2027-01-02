package io.homeassistant.companion.android.nfc

import android.content.Intent
import app.cash.turbine.test
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.HomeAssistantVersion
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

private const val TAG_IDENTIFIER = "51f64799-2f18-4c6f-be65-48abcd5ea683"
private const val TAG_URL = "https://www.home-assistant.io/tag/$TAG_IDENTIFIER"

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class NfcViewModelTest {

    private val serverManager: ServerManager = mockk(relaxed = true) {
        coEvery { getServer(any<Int>()) } returns null
    }

    private val tagIntent: Intent = mockk()

    private fun createViewModel(): NfcViewModel = NfcViewModel(serverManager)

    @BeforeEach
    fun setUp() {
        mockkObject(NFCUtil)
        coEvery { NFCUtil.createNFCMessage(any(), any(), any()) } returns true
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(NFCUtil)
    }

    private fun server(serverId: Int, repository: IntegrationRepository): Server {
        coEvery { serverManager.integrationRepository(serverId) } returns repository
        return mockk(relaxed = true) { every { id } returns serverId }
    }

    @Test
    fun `Given no server when created then state is the default one`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(NfcSetupUiState(), viewModel.uiState.value)
    }

    @ParameterizedTest
    @CsvSource("11, true", "12, false")
    fun `Given a server version when created then device sample is only shown before 2022_12`(
        month: Int,
        showDeviceSample: Boolean,
    ) = runTest {
        coEvery { serverManager.getServer(any<Int>()) } returns mockk(relaxed = true) {
            every { version } returns HomeAssistantVersion(2022, month, 0)
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(showDeviceSample, viewModel.uiState.value.showDeviceSample)
    }

    @Test
    fun `Given a view model when NFC state changes then state reflects it`() = runTest {
        val viewModel = createViewModel()

        viewModel.onNfcStateChanged(NfcState.Unavailable)

        assertEquals(NfcState.Unavailable, viewModel.uiState.value.nfcState)
    }

    @Test
    fun `Given a view model when the tag operation changes then it defaults to read and exposes the last one`() = runTest {
        val viewModel = createViewModel()
        assertEquals(NfcTagOperation.Read, viewModel.tagOperation)

        viewModel.onTagOperationChanged(NfcTagOperation.Write(TAG_IDENTIFIER))
        assertEquals(NfcTagOperation.Write(TAG_IDENTIFIER), viewModel.tagOperation)

        viewModel.onTagOperationChanged(NfcTagOperation.Read)
        assertEquals(NfcTagOperation.Read, viewModel.tagOperation)
    }

    @Test
    fun `Given a view model when writing a new tag then a write with a new identifier is requested each time`() = runTest {
        val viewModel = createViewModel()

        viewModel.writeNewTag()
        viewModel.writeNewTag()

        viewModel.events.test {
            val first = assertInstanceOf(NfcSetupEvent.WriteTag::class.java, awaitItem())
            val second = assertInstanceOf(NfcSetupEvent.WriteTag::class.java, awaitItem())
            assertNotEquals(first.identifier, second.identifier)
            expectNoEvents()
        }
    }

    @Test
    fun `Given a view model when setting an identifier then a write is requested unless blank`() = runTest {
        val viewModel = createViewModel()

        viewModel.setTagIdentifier(" ")
        viewModel.setTagIdentifier(TAG_IDENTIFIER)

        viewModel.events.test {
            assertEquals(NfcSetupEvent.WriteTag(TAG_IDENTIFIER), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given a tag read when collecting events then the tag is shown once`() = runTest {
        val viewModel = createViewModel()

        viewModel.onNfcReadSuccess(TAG_IDENTIFIER)

        viewModel.events.test {
            assertEquals(NfcSetupEvent.ShowTag(TAG_IDENTIFIER), awaitItem())
            expectNoEvents()
        }
        viewModel.events.test { expectNoEvents() }
    }

    @Test
    fun `Given the write screen when a tag is written then the success message precedes showing the tag`() = runTest {
        val viewModel = createViewModel()
        viewModel.onTagOperationChanged(NfcTagOperation.Write(TAG_IDENTIFIER))

        viewModel.events.test {
            viewModel.writeTag(NfcTagOperation.Write(TAG_IDENTIFIER), tagIntent)

            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_success), awaitItem())
            assertEquals(NfcSetupEvent.ShowTag(TAG_IDENTIFIER), awaitItem())
            expectNoEvents()
        }
        coVerify(exactly = 1) { NFCUtil.createNFCMessage(TAG_URL, tagIntent, any()) }
    }

    @Test
    fun `Given the write screen left during a write when the tag is written then only the message is sent`() = runTest {
        val written = CompletableDeferred<Boolean>()
        coEvery { NFCUtil.createNFCMessage(any(), any(), any()) } coAnswers { written.await() }
        val viewModel = createViewModel()
        viewModel.onTagOperationChanged(NfcTagOperation.Write(TAG_IDENTIFIER))

        viewModel.events.test {
            viewModel.writeTag(NfcTagOperation.Write(TAG_IDENTIFIER), tagIntent)
            runCurrent()
            viewModel.onTagOperationChanged(NfcTagOperation.Read)
            written.complete(true)

            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_success), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given nobody collecting events when the tag is written then the outcome is delivered once collected`() = runTest {
        val viewModel = createViewModel()
        viewModel.onTagOperationChanged(NfcTagOperation.WriteForCaller(TAG_IDENTIFIER))

        viewModel.writeTag(NfcTagOperation.WriteForCaller(TAG_IDENTIFIER), tagIntent)
        advanceUntilIdle()

        viewModel.events.test {
            assertEquals(NfcSetupEvent.WriteForCallerCompleted, awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given a write for the caller when the tag is written then only the completion is sent`() = runTest {
        val viewModel = createViewModel()
        viewModel.onTagOperationChanged(NfcTagOperation.WriteForCaller(TAG_IDENTIFIER))

        viewModel.events.test {
            viewModel.writeTag(NfcTagOperation.WriteForCaller(TAG_IDENTIFIER), tagIntent)

            assertEquals(NfcSetupEvent.WriteForCallerCompleted, awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given a write in progress when another tag is discovered or the identifier changes then they are ignored`() = runTest {
        val written = CompletableDeferred<Boolean>()
        coEvery { NFCUtil.createNFCMessage(any(), any(), any()) } coAnswers { written.await() }
        val viewModel = createViewModel()
        viewModel.onTagOperationChanged(NfcTagOperation.Write(TAG_IDENTIFIER))

        viewModel.events.test {
            viewModel.writeTag(NfcTagOperation.Write(TAG_IDENTIFIER), tagIntent)
            runCurrent()

            viewModel.writeTag(NfcTagOperation.Write(TAG_IDENTIFIER), tagIntent)
            viewModel.setTagIdentifier("other")
            written.complete(true)

            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_success), awaitItem())
            assertEquals(NfcSetupEvent.ShowTag(TAG_IDENTIFIER), awaitItem())
            expectNoEvents()
        }
        coVerify(exactly = 1) { NFCUtil.createNFCMessage(any(), any(), any()) }
    }

    @Test
    fun `Given a failed write when another tag is discovered then it is written`() = runTest {
        coEvery { NFCUtil.createNFCMessage(any(), any(), any()) } throws IOException("Tag lost") andThen true
        val viewModel = createViewModel()
        viewModel.onTagOperationChanged(NfcTagOperation.Write(TAG_IDENTIFIER))

        viewModel.events.test {
            viewModel.writeTag(NfcTagOperation.Write(TAG_IDENTIFIER), tagIntent)
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_error), awaitItem())

            viewModel.writeTag(NfcTagOperation.Write(TAG_IDENTIFIER), tagIntent)
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_success), awaitItem())
            assertEquals(NfcSetupEvent.ShowTag(TAG_IDENTIFIER), awaitItem())
        }
    }

    @Test
    fun `Given a failing write or an empty read when collecting events then the matching message is sent`() = runTest {
        coEvery { NFCUtil.createNFCMessage(any(), any(), any()) } throws IOException("NFC tag is read-only")
        val viewModel = createViewModel()

        viewModel.events.test {
            viewModel.writeTag(NfcTagOperation.Write(TAG_IDENTIFIER), tagIntent)
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_error), awaitItem())

            viewModel.onNfcReadEmpty()
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_invalid_tag), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given one server failing out of two when firing the tag event then both are scanned and success is sent`() = runTest {
        val failing: IntegrationRepository = mockk(relaxed = true) {
            coEvery { scanTag(any()) } throws IllegalStateException("offline")
        }
        val working: IntegrationRepository = mockk(relaxed = true)
        coEvery { serverManager.servers() } returns listOf(server(1, failing), server(2, working))
        val viewModel = createViewModel()

        viewModel.events.test {
            viewModel.fireNfcTagEvent(TAG_IDENTIFIER)
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_event_fired_success), awaitItem())
        }
        coVerify(exactly = 1) { failing.scanTag(hashMapOf("tag_id" to TAG_IDENTIFIER)) }
        coVerify(exactly = 1) { working.scanTag(hashMapOf("tag_id" to TAG_IDENTIFIER)) }
    }

    @Test
    fun `Given every server failing when firing the tag event then failure is sent`() = runTest {
        val failing: IntegrationRepository = mockk(relaxed = true) {
            coEvery { scanTag(any()) } throws IllegalStateException("offline")
        }
        coEvery { serverManager.servers() } returns listOf(server(1, failing))
        val viewModel = createViewModel()

        viewModel.events.test {
            viewModel.fireNfcTagEvent(TAG_IDENTIFIER)
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_event_fired_fail), awaitItem())
        }
    }
}

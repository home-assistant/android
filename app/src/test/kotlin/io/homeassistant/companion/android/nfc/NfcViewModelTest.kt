package io.homeassistant.companion.android.nfc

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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

private const val TAG_IDENTIFIER = "51f64799-2f18-4c6f-be65-48abcd5ea683"

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class NfcViewModelTest {

    private val serverManager: ServerManager = mockk(relaxed = true) {
        coEvery { getServer(any<Int>()) } returns null
    }

    private fun server(serverId: Int, repository: IntegrationRepository): Server {
        coEvery { serverManager.integrationRepository(serverId) } returns repository
        return mockk(relaxed = true) { every { id } returns serverId }
    }

    @Test
    fun `Given no server when created then state is the default one`() = runTest {
        val viewModel = NfcViewModel(serverManager)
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

        val viewModel = NfcViewModel(serverManager)
        advanceUntilIdle()

        assertEquals(showDeviceSample, viewModel.uiState.value.showDeviceSample)
    }

    @Test
    fun `Given a view model when NFC state changes then state reflects it`() = runTest {
        val viewModel = NfcViewModel(serverManager)

        viewModel.onNfcStateChanged(NfcState.Unavailable)

        assertEquals(NfcState.Unavailable, viewModel.uiState.value.nfcState)
    }

    @Test
    fun `Given a view model when the tag operation changes then it defaults to read and exposes the last one`() = runTest {
        val viewModel = NfcViewModel(serverManager)
        assertEquals(NfcTagOperation.Read, viewModel.tagOperation)

        viewModel.onTagOperationChanged(NfcTagOperation.Write(TAG_IDENTIFIER))
        assertEquals(NfcTagOperation.Write(TAG_IDENTIFIER), viewModel.tagOperation)

        viewModel.onTagOperationChanged(NfcTagOperation.Read)
        assertEquals(NfcTagOperation.Read, viewModel.tagOperation)
    }

    @Test
    fun `Given a view model when writing a new tag then a write with a new identifier is requested each time`() = runTest {
        val viewModel = NfcViewModel(serverManager)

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
        val viewModel = NfcViewModel(serverManager)

        viewModel.setTagIdentifier(" ")
        viewModel.setTagIdentifier(TAG_IDENTIFIER)

        viewModel.events.test {
            assertEquals(NfcSetupEvent.WriteTag(TAG_IDENTIFIER), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given a tag read when collecting events then the tag is shown once`() = runTest {
        val viewModel = NfcViewModel(serverManager)

        viewModel.onNfcReadSuccess(TAG_IDENTIFIER)

        viewModel.events.test {
            assertEquals(NfcSetupEvent.ShowTag(TAG_IDENTIFIER), awaitItem())
            expectNoEvents()
        }
        viewModel.events.test { expectNoEvents() }
    }

    @Test
    fun `Given a tag written when collecting events then the success message precedes showing the tag`() = runTest {
        val viewModel = NfcViewModel(serverManager)

        viewModel.onNfcWriteSuccess(TAG_IDENTIFIER)

        viewModel.events.test {
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_success), awaitItem())
            assertEquals(NfcSetupEvent.ShowTag(TAG_IDENTIFIER), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given an empty read or a failed write when collecting events then the matching message is sent`() = runTest {
        val viewModel = NfcViewModel(serverManager)

        viewModel.onNfcReadEmpty()
        viewModel.onNfcWriteFailure()

        viewModel.events.test {
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_invalid_tag), awaitItem())
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_error), awaitItem())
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
        val viewModel = NfcViewModel(serverManager)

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
        val viewModel = NfcViewModel(serverManager)

        viewModel.events.test {
            viewModel.fireNfcTagEvent(TAG_IDENTIFIER)
            assertEquals(NfcSetupEvent.ShowMessage(commonR.string.nfc_event_fired_fail), awaitItem())
        }
    }
}

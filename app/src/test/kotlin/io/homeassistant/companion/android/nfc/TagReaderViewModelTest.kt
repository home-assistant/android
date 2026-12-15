package io.homeassistant.companion.android.nfc

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class TagReaderViewModelTest {

    private val serverManager: ServerManager = mockk(relaxed = true)
    private val prefsRepository: PrefsRepository = mockk(relaxed = true)

    private fun createViewModel(savedStateHandle: SavedStateHandle = SavedStateHandle()): TagReaderViewModel = TagReaderViewModel(
        serverManager = serverManager,
        prefsRepository = prefsRepository,
        savedStateHandle = savedStateHandle,
    )

    private fun uri(value: String): Uri = mockk(relaxed = true) {
        every { this@mockk.toString() } returns value
    }

    @Test
    fun `Given an allowed tag and two servers, when onIntentReceived is called twice, then each server is scanned once without a second Scanning`() = runTest {
        val server1: Server = mockk(relaxed = true) { every { id } returns 1 }
        val server2: Server = mockk(relaxed = true) { every { id } returns 2 }
        val repo1: IntegrationRepository = mockk(relaxed = true)
        val repo2: IntegrationRepository = mockk(relaxed = true)
        val url = uri("https://www.home-assistant.io/tag/custom-tag-foo")

        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server1, server2)
        coEvery { serverManager.integrationRepository(1) } returns repo1
        coEvery { serverManager.integrationRepository(2) } returns repo2
        coEvery { prefsRepository.getAllowedTags() } returns setOf("custom-tag-foo")

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = url, isNfcTag = true)
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())

            viewModel.onIntentReceived(url = url, isNfcTag = true)
            advanceUntilIdle()
            expectNoEvents()
        }

        coVerify(exactly = 1) { repo1.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
        coVerify(exactly = 1) { repo2.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
    }

    @Test
    fun `Given a handled intent restored after process death, when onIntentReceived, then state stays Done and no tag is scanned`() = runTest {
        val savedStateHandle = SavedStateHandle(mapOf(KEY_INTENT_HANDLED to true))
        val repo: IntegrationRepository = mockk(relaxed = true)
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.integrationRepository(any()) } returns repo
        coEvery { prefsRepository.getAllowedTags() } returns setOf("custom-tag-foo")

        val viewModel = createViewModel(savedStateHandle)
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Done, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
                isNfcTag = true,
            )
            advanceUntilIdle()
            expectNoEvents()
        }

        coVerify(exactly = 0) { serverManager.servers() }
        coVerify(exactly = 0) { repo.scanTag(any()) }
    }

    @Test
    fun `Given a fresh ViewModel, when onIntentReceived, then the handled flag is saved synchronously`() = runTest {
        val savedStateHandle = SavedStateHandle()
        val viewModel = createViewModel(savedStateHandle)

        viewModel.onIntentReceived(
            url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
            isNfcTag = true,
        )

        assertEquals(true, savedStateHandle.get<Boolean>(KEY_INTENT_HANDLED))
        advanceUntilIdle()
    }

    @Test
    fun `Given a tag awaiting approval, when onIntentReceived a second time, then state stays ApprovingTag and allowed tags are queried once`() = runTest {
        val url = uri("https://www.home-assistant.io/tag/custom-tag-foo")
        coEvery { serverManager.isRegistered() } returns true
        coEvery { prefsRepository.getAllowedTags() } returns emptySet()

        val savedStateHandle = SavedStateHandle()
        val viewModel = createViewModel(savedStateHandle)
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = url, isNfcTag = true)
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())
            assertEquals("custom-tag-foo", savedStateHandle.get<String>(KEY_PENDING_TAG_ID))

            viewModel.onIntentReceived(url = url, isNfcTag = true)
            advanceUntilIdle()
            expectNoEvents()
        }

        coVerify(exactly = 1) { prefsRepository.getAllowedTags() }
    }

    @Test
    fun `Given restored pending approval, when allowing once after the intent is received again, then each server is scanned once`() = runTest {
        val savedStateHandle = SavedStateHandle(mapOf(KEY_INTENT_HANDLED to true, KEY_PENDING_TAG_ID to "custom-tag-foo"))
        val server1: Server = mockk(relaxed = true) { every { id } returns 1 }
        val server2: Server = mockk(relaxed = true) { every { id } returns 2 }
        val repo1: IntegrationRepository = mockk(relaxed = true)
        val repo2: IntegrationRepository = mockk(relaxed = true)
        coEvery { serverManager.servers() } returns listOf(server1, server2)
        coEvery { serverManager.integrationRepository(1) } returns repo1
        coEvery { serverManager.integrationRepository(2) } returns repo2

        val viewModel = createViewModel(savedStateHandle)
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())
            viewModel.onIntentReceived(uri("https://www.home-assistant.io/tag/custom-tag-foo"), true)
            advanceUntilIdle()
            expectNoEvents()
            viewModel.onAllowOnce()
            assertEquals(null, savedStateHandle.get<String>(KEY_PENDING_TAG_ID))
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }
        coVerify(exactly = 0) { prefsRepository.getAllowedTags() }
        coVerify(exactly = 1) { repo1.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
        coVerify(exactly = 1) { repo2.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
    }

    @Test
    fun `Given restored pending approval, when allowing always, then the tag is saved and scanned once`() = runTest {
        val savedStateHandle = SavedStateHandle(mapOf(KEY_INTENT_HANDLED to true, KEY_PENDING_TAG_ID to "custom-tag-foo"))
        val server: Server = mockk(relaxed = true) { every { id } returns 1 }
        val repo: IntegrationRepository = mockk(relaxed = true)
        coEvery { serverManager.servers() } returns listOf(server)
        coEvery { serverManager.integrationRepository(1) } returns repo

        val viewModel = createViewModel(savedStateHandle)
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())
            viewModel.onAllowAlways()
            assertEquals(null, savedStateHandle.get<String>(KEY_PENDING_TAG_ID))
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }
        coVerify(exactly = 1) { prefsRepository.addAllowedTag("custom-tag-foo") }
        coVerify(exactly = 1) { repo.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
    }

    @Test
    fun `Given URL with no tag id and NFC origin, when onIntentReceived, then state becomes nfc Error`() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = uri("https://example.com/not-a-tag"), isNfcTag = true)
            assertEquals(TagReaderUiState.Error(commonR.string.nfc_processing_tag_error), awaitItem())
        }
    }

    @Test
    fun `Given URL with no tag id and QR origin, when onIntentReceived, then state becomes qrcode Error`() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = uri("https://example.com/not-a-tag"), isNfcTag = false)
            assertEquals(TagReaderUiState.Error(commonR.string.qrcode_processing_tag_error), awaitItem())
        }
    }

    @Test
    fun `Given no server registered, when onIntentReceived, then state becomes Error`() = runTest {
        coEvery { serverManager.isRegistered() } returns false

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/5f0ba733-172f-430d-a7f8-e4ad940c88d7"),
                isNfcTag = true,
            )
            assertEquals(TagReaderUiState.Error(commonR.string.nfc_processing_tag_error), awaitItem())
        }
    }

    @Test
    fun `Given tag id not in allowed list, when onIntentReceived, then state becomes ApprovingTag and scanTag is never called`() = runTest {
        val server1: Server = mockk(relaxed = true) { every { id } returns 1 }
        val repo1: IntegrationRepository = mockk(relaxed = true)

        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server1)
        coEvery { serverManager.integrationRepository(1) } returns repo1
        coEvery { prefsRepository.getAllowedTags() } returns emptySet()

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
                isNfcTag = true,
            )
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())
        }

        coVerify(exactly = 0) { repo1.scanTag(any()) }
    }

    @Test
    fun `Given tag id already in allowed list, when onIntentReceived, then approval is skipped and state goes Scanning then Done`() = runTest {
        val server1: Server = mockk(relaxed = true) { every { id } returns 1 }
        val repo1: IntegrationRepository = mockk(relaxed = true)

        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server1)
        coEvery { serverManager.integrationRepository(1) } returns repo1
        coEvery { prefsRepository.getAllowedTags() } returns setOf("custom-tag-foo")

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
                isNfcTag = true,
            )
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }

        coVerify(exactly = 1) { repo1.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
        // The tag was already on the allow list — onIntentReceived must not re-add it.
        coVerify(exactly = 0) { prefsRepository.addAllowedTag(any()) }
    }

    @Test
    fun `Given ApprovingTag and two registered servers, when onAllowOnce, then state goes Scanning then Done and scanTag is called per server`() = runTest {
        val server1: Server = mockk(relaxed = true) { every { id } returns 1 }
        val server2: Server = mockk(relaxed = true) { every { id } returns 2 }
        val repo1: IntegrationRepository = mockk(relaxed = true)
        val repo2: IntegrationRepository = mockk(relaxed = true)

        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server1, server2)
        coEvery { serverManager.integrationRepository(1) } returns repo1
        coEvery { serverManager.integrationRepository(2) } returns repo2

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
                isNfcTag = true,
            )
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())

            viewModel.onAllowOnce()
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }

        coVerify(exactly = 1) { repo1.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
        coVerify(exactly = 1) { repo2.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
        coVerify(exactly = 0) { prefsRepository.addAllowedTag(any()) }
    }

    @Test
    fun `Given ApprovingTag, when onAllowAlways, then tag is persisted and state goes Scanning then Done and scanTag is called`() = runTest {
        val server1: Server = mockk(relaxed = true) { every { id } returns 1 }
        val repo1: IntegrationRepository = mockk(relaxed = true)

        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server1)
        coEvery { serverManager.integrationRepository(1) } returns repo1

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
                isNfcTag = true,
            )
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())

            viewModel.onAllowAlways()
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }

        coVerify(exactly = 1) { prefsRepository.addAllowedTag("custom-tag-foo") }
        coVerify(exactly = 1) { repo1.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
    }

    @Test
    fun `Given Initial state, when onAllowAlways, then state stays Initial and tag is not persisted`() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onAllowAlways()
            expectNoEvents()
        }
        coVerify(exactly = 0) { prefsRepository.addAllowedTag(any()) }
        coVerify(exactly = 0) { serverManager.servers() }
    }

    @Test
    fun `Given two servers and scanTag throws on first, when onAllowOnce, then state still becomes Done and second server is still attempted`() = runTest {
        val server1: Server = mockk(relaxed = true) { every { id } returns 1 }
        val server2: Server = mockk(relaxed = true) { every { id } returns 2 }
        val repo1: IntegrationRepository = mockk()
        val repo2: IntegrationRepository = mockk(relaxed = true)

        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server1, server2)
        coEvery { serverManager.integrationRepository(1) } returns repo1
        coEvery { serverManager.integrationRepository(2) } returns repo2
        coEvery { repo1.scanTag(any()) } throws java.io.IOException("boom")

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
                isNfcTag = true,
            )
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())

            viewModel.onAllowOnce()
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }

        coVerify(exactly = 1) { repo2.scanTag(mapOf("tag_id" to "custom-tag-foo")) }
    }

    @Test
    fun `Given ApprovingTag, when onAllowOnce, then Scanning state lasts at least MIN_SCANNING_DURATION before Done`() = runTest {
        val server1: Server = mockk(relaxed = true) { every { id } returns 1 }
        val repo1: IntegrationRepository = mockk(relaxed = true)

        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server1)
        coEvery { serverManager.integrationRepository(1) } returns repo1

        val testScope = this
        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
                isNfcTag = true,
            )
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())

            val scanningStart = testScope.currentTime
            viewModel.onAllowOnce()
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
            val elapsed = testScope.currentTime - scanningStart

            assertTrue(
                elapsed >= MIN_SCANNING_DURATION.inWholeMilliseconds,
                "Expected Scanning to last at least $MIN_SCANNING_DURATION, lasted ${elapsed}ms",
            )
        }
    }

    @Test
    fun `Given Initial state, when onAllowOnce, then state stays Initial and servers is never queried`() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onAllowOnce()
            expectNoEvents()
        }
        coVerify(exactly = 0) { serverManager.servers() }
    }

    @Test
    fun `Given Error state, when onErrorAcknowledged, then state becomes Done`() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = uri("https://example.com/not-a-tag"), isNfcTag = true)
            assertEquals(TagReaderUiState.Error(commonR.string.nfc_processing_tag_error), awaitItem())

            viewModel.onErrorAcknowledged()
            assertEquals(TagReaderUiState.Done, awaitItem())
        }
    }

    @Test
    fun `Given ApprovingTag state, when onDismissed, then state becomes Done`() = runTest {
        coEvery { serverManager.isRegistered() } returns true

        val savedStateHandle = SavedStateHandle()
        val viewModel = createViewModel(savedStateHandle)
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
                isNfcTag = true,
            )
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())

            viewModel.onDismissed()
            assertEquals(TagReaderUiState.Done, awaitItem())
            assertEquals(null, savedStateHandle.get<String>(KEY_PENDING_TAG_ID))
        }
        coVerify(exactly = 0) { serverManager.servers() }
    }
}

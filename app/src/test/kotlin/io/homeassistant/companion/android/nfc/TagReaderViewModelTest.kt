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
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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

    private fun givenOneServer(allowedTags: Set<String>): IntegrationRepository {
        val server: Server = mockk(relaxed = true) { every { id } returns 1 }
        val repo: IntegrationRepository = mockk(relaxed = true)
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server)
        coEvery { serverManager.integrationRepository(1) } returns repo
        coEvery { prefsRepository.getAllowedTags() } returns allowedTags
        return repo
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
        val savedStateHandle = SavedStateHandle(mapOf(KEY_INTENT_RECEIVED to true))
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

        assertEquals(true, savedStateHandle.get<Boolean>(KEY_INTENT_RECEIVED))
        advanceUntilIdle()
    }

    @Test
    fun `Given a tag awaiting approval, when onIntentReceived a second time, then state stays ApprovingTag and allowed tags are queried once`() = runTest {
        val url = uri("https://www.home-assistant.io/tag/custom-tag-foo")
        coEvery { serverManager.isRegistered() } returns true
        coEvery { prefsRepository.getAllowedTags() } returns emptySet()

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = url, isNfcTag = true)
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())

            viewModel.onIntentReceived(url = url, isNfcTag = true)
            advanceUntilIdle()
            expectNoEvents()
        }

        coVerify(exactly = 1) { prefsRepository.getAllowedTags() }
    }

    @Test
    fun `Given a scan in progress, when onNewIntentReceived with another allowed tag, then both tags are scanned and Done comes last`() = runTest {
        val repo = givenOneServer(allowedTags = setOf("tag-a", "tag-b"))

        val testScope = this
        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            val start = testScope.currentTime
            viewModel.onIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-a"), isNfcTag = true)
            assertEquals(TagReaderUiState.Scanning, awaitItem())

            viewModel.onNewIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-b"), isNfcTag = true)
            // Done is only reached once the second tag is scanned too
            assertEquals(TagReaderUiState.Done, awaitItem())
            assertEquals(MIN_SCANNING_DURATION.inWholeMilliseconds * 2, testScope.currentTime - start)
        }

        coVerifyOrder {
            repo.scanTag(mapOf("tag_id" to "tag-a"))
            repo.scanTag(mapOf("tag_id" to "tag-b"))
        }
    }

    @Test
    fun `Given a handled tag in Done, when onNewIntentReceived, then Done is left synchronously and the new tag is scanned`() = runTest {
        val repo = givenOneServer(allowedTags = setOf("tag-a", "tag-b"))

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-a"), isNfcTag = true)
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())

            viewModel.onNewIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-b"), isNfcTag = true)
            assertEquals(TagReaderUiState.Initial, viewModel.uiState.value)
            assertEquals(TagReaderUiState.Initial, awaitItem())
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }

        coVerify(exactly = 1) { repo.scanTag(mapOf("tag_id" to "tag-b")) }
    }

    @Test
    fun `Given an Error, when onNewIntentReceived with an allowed tag, then the tag is scanned`() = runTest {
        val repo = givenOneServer(allowedTags = setOf("tag-a"))

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = uri("https://example.com/not-a-tag"), isNfcTag = true)
            assertEquals(TagReaderUiState.Error(commonR.string.nfc_processing_tag_error), awaitItem())

            viewModel.onNewIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-a"), isNfcTag = true)
            assertEquals(TagReaderUiState.Initial, awaitItem())
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }

        coVerify(exactly = 1) { repo.scanTag(mapOf("tag_id" to "tag-a")) }
    }

    @Test
    fun `Given a tag awaiting approval, when Allow is tapped while a new allowed tag is being handled, then only the new tag is scanned`() = runTest {
        val repo = givenOneServer(allowedTags = emptySet())
        coEvery { prefsRepository.getAllowedTags() } returns emptySet() coAndThen {
            delay(1.milliseconds)
            setOf("tag-b")
        }

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-a"), isNfcTag = true)
            assertEquals(TagReaderUiState.ApprovingTag("tag-a"), awaitItem())

            viewModel.onNewIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-b"), isNfcTag = true)
            viewModel.onAllowOnce("tag-a")
            viewModel.onAllowAlways("tag-a")
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }

        coVerify(exactly = 1) { repo.scanTag(mapOf("tag_id" to "tag-b")) }
        coVerify(exactly = 0) { repo.scanTag(mapOf("tag_id" to "tag-a")) }
        coVerify(exactly = 0) { prefsRepository.addAllowedTag(any()) }
    }

    @Test
    fun `Given a tag awaiting approval, when Allow is tapped while a new unknown tag is being handled, then the new tag awaits approval and nothing is scanned`() = runTest {
        val repo = givenOneServer(allowedTags = emptySet())
        coEvery { prefsRepository.getAllowedTags() } returns emptySet() coAndThen {
            delay(1.milliseconds)
            emptySet()
        }

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-a"), isNfcTag = true)
            assertEquals(TagReaderUiState.ApprovingTag("tag-a"), awaitItem())

            viewModel.onNewIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-b"), isNfcTag = true)
            viewModel.onAllowOnce("tag-a")
            viewModel.onAllowAlways("tag-a")
            assertEquals(TagReaderUiState.ApprovingTag("tag-b"), awaitItem())
            advanceUntilIdle()
            expectNoEvents()

            // The approval of the new tag is still answerable
            viewModel.onAllowOnce("tag-b")
            assertEquals(TagReaderUiState.Scanning, awaitItem())
            assertEquals(TagReaderUiState.Done, awaitItem())
        }

        coVerify(exactly = 1) { repo.scanTag(mapOf("tag_id" to "tag-b")) }
        coVerify(exactly = 0) { repo.scanTag(mapOf("tag_id" to "tag-a")) }
        coVerify(exactly = 0) { prefsRepository.addAllowedTag(any()) }
    }

    @Test
    fun `Given a new unknown tag awaiting approval, when Allow is tapped for the tag it replaced, then nothing is scanned nor allowed`() = runTest {
        val repo = givenOneServer(allowedTags = emptySet())

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-a"), isNfcTag = true)
            assertEquals(TagReaderUiState.ApprovingTag("tag-a"), awaitItem())

            viewModel.onNewIntentReceived(url = uri("https://www.home-assistant.io/tag/tag-b"), isNfcTag = true)
            assertEquals(TagReaderUiState.ApprovingTag("tag-b"), awaitItem())

            // The sheet may still show the replaced tag when the user taps
            viewModel.onAllowOnce("tag-a")
            viewModel.onAllowAlways("tag-a")
            advanceUntilIdle()
            expectNoEvents()
        }

        coVerify(exactly = 0) { repo.scanTag(any()) }
        coVerify(exactly = 0) { prefsRepository.addAllowedTag(any()) }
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

            viewModel.onAllowOnce("custom-tag-foo")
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

            viewModel.onAllowAlways("custom-tag-foo")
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
            viewModel.onAllowAlways("custom-tag-foo")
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

            viewModel.onAllowOnce("custom-tag-foo")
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
            viewModel.onAllowOnce("custom-tag-foo")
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
            viewModel.onAllowOnce("custom-tag-foo")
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

        val viewModel = createViewModel()
        viewModel.uiState.test {
            assertEquals(TagReaderUiState.Initial, awaitItem())
            viewModel.onIntentReceived(
                url = uri("https://www.home-assistant.io/tag/custom-tag-foo"),
                isNfcTag = true,
            )
            assertEquals(TagReaderUiState.ApprovingTag("custom-tag-foo"), awaitItem())

            viewModel.onDismissed()
            assertEquals(TagReaderUiState.Done, awaitItem())
        }
    }
}

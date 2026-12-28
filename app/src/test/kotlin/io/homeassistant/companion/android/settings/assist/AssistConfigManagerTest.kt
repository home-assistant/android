package io.homeassistant.companion.android.settings.assist

import android.content.Context
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordFiles
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordImportResult
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordModelStore
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.util.customMicroWakeWordModelConfig
import io.homeassistant.companion.android.util.microWakeWordModelConfigs
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class AssistConfigManagerTest {

    private val context: Context = mockk(relaxed = true)
    private val prefsRepository: PrefsRepository = mockk(relaxed = true)
    private val wakeWordListeningUseCase: WakeWordListeningUseCase = mockk(relaxed = true)
    private val customWakeWordModelStore: CustomWakeWordModelStore = mockk(relaxed = true)
    private lateinit var manager: AssistConfigManagerImpl

    @BeforeEach
    fun setUp() {
        mockkObject(MicroWakeWordModelConfig.Companion)

        coEvery { MicroWakeWordModelConfig.loadAvailableModels(any()) } returns microWakeWordModelConfigs
        coEvery { customWakeWordModelStore.getModels() } returns emptyList()

        manager = createManager()
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    private fun createManager() = AssistConfigManagerImpl(context, prefsRepository, wakeWordListeningUseCase, customWakeWordModelStore)

    @Nested
    inner class GetAvailableModelsTest {

        @Test
        fun `Given models available when getAvailableModels then return all models`() = runTest {
            val result = manager.getAvailableModels()

            assertEquals(2, result.size)
            assertEquals("Okay Nabu", result[0].wakeWord)
            assertEquals("Hey Jarvis", result[1].wakeWord)
        }

        @Test
        fun `Given models already loaded when getAvailableModels called twice then load only once`() = runTest {
            manager.getAvailableModels()
            manager.getAvailableModels()

            coVerify(exactly = 1) { MicroWakeWordModelConfig.loadAvailableModels(any()) }
        }

        @Test
        fun `Given custom models imported when getAvailableModels then return bundled models followed by custom models sorted by name`() = runTest {
            val zuluModel = customMicroWakeWordModelConfig.copy(wakeWord = "Zulu")
            coEvery { customWakeWordModelStore.getModels() } returns listOf(zuluModel, customMicroWakeWordModelConfig)

            val result = manager.getAvailableModels()

            assertEquals(
                listOf("Okay Nabu", "Hey Jarvis", "Hey Custom", "Zulu"),
                result.map { it.wakeWord },
            )
        }

        @Test
        fun `Given a custom model selected when getSelectedWakeWordModel then return the custom model`() = runTest {
            coEvery { customWakeWordModelStore.getModels() } returns listOf(customMicroWakeWordModelConfig)
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Hey Custom"

            assertEquals(customMicroWakeWordModelConfig, manager.getSelectedWakeWordModel())
        }
    }

    @Nested
    inner class ImportCustomWakeWordModelTest {

        @Test
        fun `Given picked files when importCustomWakeWordModel then import with the names of all available models`() = runTest {
            val source = CustomWakeWordFiles(configUri = mockk(), modelUri = mockk())
            val expected = CustomWakeWordImportResult.Success(customMicroWakeWordModelConfig)
            coEvery { customWakeWordModelStore.import(source, any()) } returns expected

            val result = manager.importCustomWakeWordModel(source)

            assertEquals(expected, result)
            coVerify { customWakeWordModelStore.import(source, setOf("Okay Nabu", "Hey Jarvis")) }
        }

        @Test
        fun `Given store failure when importCustomWakeWordModel then return the failure without changing the selection`() = runTest {
            coEvery { customWakeWordModelStore.import(any(), any()) } returns CustomWakeWordImportResult.InvalidConfig

            val result = manager.importCustomWakeWordModel(CustomWakeWordFiles(mockk(), mockk()))

            assertEquals(CustomWakeWordImportResult.InvalidConfig, result)
            coVerify(exactly = 0) { prefsRepository.setSelectedWakeWord(any()) }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }
    }

    @Nested
    inner class DeleteCustomWakeWordModelTest {

        @BeforeEach
        fun setUpCustomModel() {
            coEvery { customWakeWordModelStore.getModels() } returns listOf(customMicroWakeWordModelConfig)
            coEvery { customWakeWordModelStore.delete(any()) } answers {
                coEvery { customWakeWordModelStore.getModels() } returns emptyList()
                true
            }
        }

        @Test
        fun `Given the selected custom model and wake word enabled when deleted then select the default model and restart listening`() = runTest {
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Hey Custom"
            coEvery { prefsRepository.isWakeWordEnabled() } returns true

            val deleted = manager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig)

            assertTrue(deleted)
            coVerify { customWakeWordModelStore.delete(customMicroWakeWordModelConfig) }
            coVerify { prefsRepository.setSelectedWakeWord("Okay Nabu") }
            coVerify { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given the selected custom model and wake word disabled when deleted then select the default model without listening`() = runTest {
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Hey Custom"
            coEvery { prefsRepository.isWakeWordEnabled() } returns false

            manager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig)

            coVerify { prefsRepository.setSelectedWakeWord("Okay Nabu") }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given the selected custom model is the only model and wake word enabled when deleted then disable wake word detection`() = runTest {
            coEvery { MicroWakeWordModelConfig.loadAvailableModels(any()) } returns emptyList()
            manager = createManager()
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Hey Custom"
            coEvery { prefsRepository.isWakeWordEnabled() } returns true

            val deleted = manager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig)

            assertTrue(deleted)
            coVerify(exactly = 0) { prefsRepository.setSelectedWakeWord(any()) }
            coVerify { prefsRepository.setWakeWordEnabled(false) }
            coVerify { wakeWordListeningUseCase.stopListening() }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given the selected custom model is the only model and wake word disabled when deleted then do not listen`() = runTest {
            coEvery { MicroWakeWordModelConfig.loadAvailableModels(any()) } returns emptyList()
            manager = createManager()
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Hey Custom"
            coEvery { prefsRepository.isWakeWordEnabled() } returns false

            val deleted = manager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig)

            assertTrue(deleted)
            coVerify(exactly = 0) { prefsRepository.setWakeWordEnabled(any()) }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given a word selected while a deletion falls back to the default model then the new selection is kept`() = runTest {
            var selectedWakeWord: String? = "Hey Custom"
            coEvery { prefsRepository.getSelectedWakeWord() } answers { selectedWakeWord }
            coEvery { prefsRepository.setSelectedWakeWord(any()) } answers { selectedWakeWord = firstArg() }
            coEvery { prefsRepository.isWakeWordEnabled() } returns false
            val fallbackLookup = CompletableDeferred<Unit>()
            coEvery { customWakeWordModelStore.delete(any()) } answers {
                // The deletion is suspended while it looks for the fallback model
                coEvery { customWakeWordModelStore.getModels() } coAnswers {
                    fallbackLookup.await()
                    emptyList()
                }
                true
            }
            val newSelection = microWakeWordModelConfigs[1]

            launch { manager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig) }
            advanceUntilIdle()
            launch { manager.setSelectedWakeWordModel(newSelection) }
            advanceUntilIdle()
            fallbackLookup.complete(Unit)
            advanceUntilIdle()

            assertEquals(newSelection.wakeWord, selectedWakeWord)
        }

        @Test
        fun `Given another model selected when a custom model is deleted then keep the selection`() = runTest {
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Hey Jarvis"
            coEvery { prefsRepository.isWakeWordEnabled() } returns true

            manager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig)

            coVerify { customWakeWordModelStore.delete(customMicroWakeWordModelConfig) }
            coVerify(exactly = 0) { prefsRepository.setSelectedWakeWord(any()) }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given a bundled model when deleteCustomWakeWordModel then nothing is deleted`() = runTest {
            val deleted = manager.deleteCustomWakeWordModel(microWakeWordModelConfigs[0])

            assertFalse(deleted)
            coVerify(exactly = 0) { customWakeWordModelStore.delete(any()) }
            coVerify(exactly = 0) { prefsRepository.setSelectedWakeWord(any()) }
        }

        @Test
        fun `Given the store cannot delete the model when deleteCustomWakeWordModel then keep the selection`() = runTest {
            coEvery { customWakeWordModelStore.delete(any()) } returns false
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Hey Custom"

            val deleted = manager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig)

            assertFalse(deleted)
            coVerify(exactly = 0) { prefsRepository.setSelectedWakeWord(any()) }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }
    }

    @Nested
    inner class IsWakeWordEnabledTest {

        @Test
        fun `Given wake word enabled when isWakeWordEnabled then return true`() = runTest {
            coEvery { prefsRepository.isWakeWordEnabled() } returns true

            val result = manager.isWakeWordEnabled()

            assertTrue(result)
        }

        @Test
        fun `Given wake word disabled when isWakeWordEnabled then return false`() = runTest {
            coEvery { prefsRepository.isWakeWordEnabled() } returns false

            val result = manager.isWakeWordEnabled()

            assertFalse(result)
        }
    }

    @Nested
    inner class ListeningChimeTest {

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `Given chime preference when isListeningChimeEnabled then return stored value`(enabled: Boolean) = runTest {
            coEvery { prefsRepository.isAssistListeningChimeEnabled() } returns enabled

            assertEquals(enabled, manager.isListeningChimeEnabled())
        }

        @Test
        fun `Given false when setListeningChimeEnabled then save preference`() = runTest {
            coEvery { prefsRepository.setAssistListeningChimeEnabled(any()) } just Runs

            manager.setListeningChimeEnabled(false)

            coVerify { prefsRepository.setAssistListeningChimeEnabled(false) }
        }
    }

    @Nested
    inner class SetWakeWordEnabledTest {

        @Test
        fun `Given enabled true when setWakeWordEnabled then save preference and start listening`() = runTest {
            coEvery { prefsRepository.setWakeWordEnabled(any()) } just Runs
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Okay Nabu"

            manager.setWakeWordEnabled(true)

            coVerify { prefsRepository.setWakeWordEnabled(true) }
            coVerify { wakeWordListeningUseCase.startListening() }
            coVerify(exactly = 0) { wakeWordListeningUseCase.stopListening() }
            coVerify(exactly = 0) { prefsRepository.setSelectedWakeWord(any()) }
        }

        @Test
        fun `Given no model selected when enabling then auto-select Okay Nabu`() = runTest {
            coEvery { prefsRepository.setWakeWordEnabled(any()) } just Runs
            coEvery { prefsRepository.getSelectedWakeWord() } returns null
            coEvery { prefsRepository.setSelectedWakeWord(any()) } just Runs

            manager.setWakeWordEnabled(true)

            coVerify { prefsRepository.setSelectedWakeWord("Okay Nabu") }
            coVerify { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given no model selected and Okay Nabu unavailable when enabling then auto-select first available model`() = runTest {
            val modelsWithoutOkayNabu = microWakeWordModelConfigs.filter { it.wakeWord != "Okay Nabu" }
            coEvery { MicroWakeWordModelConfig.loadAvailableModels(any()) } returns modelsWithoutOkayNabu
            manager = createManager()

            coEvery { prefsRepository.setWakeWordEnabled(any()) } just Runs
            coEvery { prefsRepository.getSelectedWakeWord() } returns null
            coEvery { prefsRepository.setSelectedWakeWord(any()) } just Runs

            manager.setWakeWordEnabled(true)

            coVerify { prefsRepository.setSelectedWakeWord("Hey Jarvis") }
            coVerify { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given no model selected and no models available when enabling then does not start listening`() = runTest {
            coEvery { MicroWakeWordModelConfig.loadAvailableModels(any()) } returns emptyList()
            manager = createManager()

            coEvery { prefsRepository.setWakeWordEnabled(any()) } just Runs
            coEvery { prefsRepository.getSelectedWakeWord() } returns null

            var failFastTriggered = false
            FailFast.setHandler { _, _ -> failFastTriggered = true }

            manager.setWakeWordEnabled(true)

            assertTrue(failFastTriggered)
            coVerify(exactly = 0) { prefsRepository.setSelectedWakeWord(any()) }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given enabled false when setWakeWordEnabled then save preference and stop listening`() = runTest {
            coEvery { prefsRepository.setWakeWordEnabled(any()) } just Runs

            manager.setWakeWordEnabled(false)

            coVerify { prefsRepository.setWakeWordEnabled(false) }
            coVerify { wakeWordListeningUseCase.stopListening() }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }
    }

    @Nested
    inner class GetSelectedWakeWordModelTest {

        @Test
        fun `Given wake word selected when getSelectedWakeWordModel then return selected model`() = runTest {
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Okay Nabu"

            val result = manager.getSelectedWakeWordModel()

            assertEquals(microWakeWordModelConfigs[0], result)
        }

        @Test
        fun `Given no wake word selected when getSelectedWakeWordModel then return null`() = runTest {
            coEvery { prefsRepository.getSelectedWakeWord() } returns null

            val result = manager.getSelectedWakeWordModel()

            assertNull(result)
        }

        @Test
        fun `Given unknown wake word selected when getSelectedWakeWordModel then return null`() = runTest {
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Unknown Model"

            val result = manager.getSelectedWakeWordModel()

            assertNull(result)
        }
    }

    @Nested
    inner class SetSelectedWakeWordModelTest {

        @Test
        fun `Given model changed and enabled when setSelectedWakeWordModel then save and restart service`() = runTest {
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Okay Nabu"
            coEvery { prefsRepository.isWakeWordEnabled() } returns true
            coEvery { prefsRepository.setSelectedWakeWord(any()) } just Runs

            manager.setSelectedWakeWordModel(microWakeWordModelConfigs[1])

            coVerify { prefsRepository.setSelectedWakeWord("Hey Jarvis") }
            coVerify { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given model changed but disabled when setSelectedWakeWordModel then save without restart`() = runTest {
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Okay Nabu"
            coEvery { prefsRepository.isWakeWordEnabled() } returns false
            coEvery { prefsRepository.setSelectedWakeWord(any()) } just Runs

            manager.setSelectedWakeWordModel(microWakeWordModelConfigs[1])

            coVerify { prefsRepository.setSelectedWakeWord("Hey Jarvis") }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }

        @Test
        fun `Given same model when setSelectedWakeWordModel then save without restart`() = runTest {
            coEvery { prefsRepository.getSelectedWakeWord() } returns "Okay Nabu"
            coEvery { prefsRepository.isWakeWordEnabled() } returns true
            coEvery { prefsRepository.setSelectedWakeWord(any()) } just Runs

            manager.setSelectedWakeWordModel(microWakeWordModelConfigs[0])

            coVerify { prefsRepository.setSelectedWakeWord("Okay Nabu") }
            coVerify(exactly = 0) { wakeWordListeningUseCase.startListening() }
        }
    }
}

package io.homeassistant.companion.android.settings.assist

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordFiles
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordImportResult
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.homeassistant.companion.android.util.customMicroWakeWordModelConfig
import io.homeassistant.companion.android.util.microWakeWordModelConfigs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class AssistSettingsViewModelTest {

    private val defaultAssistantManager: DefaultAssistantManager = mockk(relaxed = true)
    private val assistConfigManager: AssistConfigManager = mockk(relaxed = true)
    private val wakeWordListeningUseCase = WakeWordListeningUseCase()

    private lateinit var viewModel: AssistSettingsViewModel

    @BeforeEach
    fun setUp() {
        coEvery { assistConfigManager.getAvailableModels() } returns microWakeWordModelConfigs
        coEvery { assistConfigManager.isWakeWordEnabled() } returns false
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]
        every { defaultAssistantManager.isDefaultAssistant() } returns true
    }

    private fun createViewModel(savedStateHandle: SavedStateHandle = SavedStateHandle()): AssistSettingsViewModel {
        return AssistSettingsViewModel(
            defaultAssistantManager = defaultAssistantManager,
            assistConfigManager = assistConfigManager,
            wakeWordListeningUseCase = wakeWordListeningUseCase,
            savedStateHandle = savedStateHandle,
        )
    }

    @Nested
    inner class InitializationTest {

        @Test
        fun `Given default assistant when initialized then load state correctly`() = runTest {
            every { defaultAssistantManager.isDefaultAssistant() } returns true
            coEvery { assistConfigManager.isWakeWordEnabled() } returns true
            coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]

            viewModel = createViewModel()
            runCurrent()

            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertTrue(state.isDefaultAssistant)
            assertTrue(state.isWakeWordEnabled)
            assertEquals(microWakeWordModelConfigs[0], state.selectedWakeWordModel)
            assertEquals(microWakeWordModelConfigs, state.availableModels)
        }

        @Test
        fun `Given not default assistant and wake word enabled when initialized then disable wake word`() = runTest {
            every { defaultAssistantManager.isDefaultAssistant() } returns false
            coEvery { assistConfigManager.isWakeWordEnabled() } returns true

            viewModel = createViewModel()
            runCurrent()

            val state = viewModel.uiState.value
            assertFalse(state.isDefaultAssistant)
            assertFalse(state.isWakeWordEnabled)
            coVerify { assistConfigManager.setWakeWordEnabled(false) }
        }

        @Test
        fun `Given not default assistant and wake word disabled when initialized then keep disabled`() = runTest {
            every { defaultAssistantManager.isDefaultAssistant() } returns false
            coEvery { assistConfigManager.isWakeWordEnabled() } returns false

            viewModel = createViewModel()
            runCurrent()

            val state = viewModel.uiState.value
            assertFalse(state.isDefaultAssistant)
            assertFalse(state.isWakeWordEnabled)
            coVerify(exactly = 0) { assistConfigManager.setWakeWordEnabled(any()) }
        }

        @Test
        fun `Given no selected model when initialized then use first available model`() = runTest {
            coEvery { assistConfigManager.getSelectedWakeWordModel() } returns null

            viewModel = createViewModel()
            runCurrent()

            val state = viewModel.uiState.value
            assertEquals(microWakeWordModelConfigs[0], state.selectedWakeWordModel)
        }

        @Test
        fun `Given no selected model and no available models when initialized then selectedModel is null`() = runTest {
            coEvery { assistConfigManager.getSelectedWakeWordModel() } returns null
            coEvery { assistConfigManager.getAvailableModels() } returns emptyList()

            viewModel = createViewModel()
            runCurrent()

            val state = viewModel.uiState.value
            assertNull(state.selectedWakeWordModel)
        }
    }

    @Nested
    inner class RefreshDefaultAssistantStatusTest {

        @Test
        fun `Given became default assistant when refresh then update state`() = runTest {
            every { defaultAssistantManager.isDefaultAssistant() } returns false
            viewModel = createViewModel()
            runCurrent()

            every { defaultAssistantManager.isDefaultAssistant() } returns true
            viewModel.refreshDefaultAssistantStatus()
            runCurrent()

            assertTrue(viewModel.uiState.value.isDefaultAssistant)
        }

        @Test
        fun `Given no longer default assistant with wake word enabled when refresh then disable wake word`() = runTest {
            every { defaultAssistantManager.isDefaultAssistant() } returns true
            coEvery { assistConfigManager.isWakeWordEnabled() } returns true
            viewModel = createViewModel()
            runCurrent()

            every { defaultAssistantManager.isDefaultAssistant() } returns false
            viewModel.refreshDefaultAssistantStatus()
            runCurrent()

            assertFalse(viewModel.uiState.value.isDefaultAssistant)
            assertFalse(viewModel.uiState.value.isWakeWordEnabled)
            coVerify { assistConfigManager.setWakeWordEnabled(false) }
        }
    }

    @Nested
    inner class GetSetDefaultAssistantIntentTest {

        @Test
        fun `Given intent available when getSetDefaultAssistantIntent then return intent`() = runTest {
            val expectedIntent = mockk<Intent>()
            every { defaultAssistantManager.getSetDefaultAssistantIntent() } returns expectedIntent
            viewModel = createViewModel()
            runCurrent()

            val result = viewModel.getSetDefaultAssistantIntent()

            assertEquals(expectedIntent, result)
            verify { defaultAssistantManager.getSetDefaultAssistantIntent() }
        }
    }

    @Nested
    inner class ListeningChimeTest {

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `Given chime preference when initialized then load it in state`(enabled: Boolean) = runTest {
            coEvery { assistConfigManager.isListeningChimeEnabled() } returns enabled

            viewModel = createViewModel()
            runCurrent()

            assertEquals(enabled, viewModel.uiState.value.isListeningChimeEnabled)
        }

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `Given chime toggled when onToggleListeningChime then save and update state`(enabled: Boolean) = runTest {
            coEvery { assistConfigManager.isListeningChimeEnabled() } returns !enabled
            viewModel = createViewModel()
            runCurrent()

            viewModel.onToggleListeningChime(enabled)
            runCurrent()

            assertEquals(enabled, viewModel.uiState.value.isListeningChimeEnabled)
            coVerify { assistConfigManager.setListeningChimeEnabled(enabled) }
        }
    }

    @Nested
    inner class ToggleWakeWordTest {

        @Test
        fun `Given wake word disabled when toggle enabled then enable and save`() = runTest {
            viewModel = createViewModel()
            runCurrent()

            viewModel.onToggleWakeWord(true)
            runCurrent()

            assertTrue(viewModel.uiState.value.isWakeWordEnabled)
            coVerify { assistConfigManager.setWakeWordEnabled(true) }
        }

        @Test
        fun `Given wake word enabled when toggle disabled then disable and save`() = runTest {
            coEvery { assistConfigManager.isWakeWordEnabled() } returns true
            viewModel = createViewModel()
            runCurrent()

            viewModel.onToggleWakeWord(false)
            runCurrent()

            assertFalse(viewModel.uiState.value.isWakeWordEnabled)
            coVerify { assistConfigManager.setWakeWordEnabled(false) }
        }

        @Test
        fun `Given selected model in state when toggle enabled then keep selected model in state`() = runTest {
            coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[1]
            viewModel = createViewModel()
            runCurrent()

            viewModel.onToggleWakeWord(true)
            runCurrent()

            assertEquals(microWakeWordModelConfigs[1], viewModel.uiState.value.selectedWakeWordModel)
        }

        @Test
        fun `Given no selected model in state when toggle enabled then fallback to getSelectedWakeWordModel`() = runTest {
            coEvery { assistConfigManager.getSelectedWakeWordModel() } returnsMany listOf(null, microWakeWordModelConfigs[1])
            coEvery { assistConfigManager.getAvailableModels() } returns microWakeWordModelConfigs
            viewModel = createViewModel()
            runCurrent()
            // loadState already falls back to firstOrNull, but verify toggle also does
            assertEquals(microWakeWordModelConfigs[0], viewModel.uiState.value.selectedWakeWordModel)

            // Simulate the model being cleared somehow and re-toggle
            viewModel.onToggleWakeWord(true)
            runCurrent()

            assertEquals(microWakeWordModelConfigs[1], viewModel.uiState.value.selectedWakeWordModel)
            assertTrue(viewModel.uiState.value.isWakeWordEnabled)
        }
    }

    @Nested
    inner class SelectWakeWordModelTest {

        @Test
        fun `Given wake word selected when onSelectWakeWordModel then update state and save`() = runTest {
            viewModel = createViewModel()
            runCurrent()

            viewModel.onSelectWakeWordModel(microWakeWordModelConfigs[1])
            runCurrent()

            assertEquals(microWakeWordModelConfigs[1], viewModel.uiState.value.selectedWakeWordModel)
            coVerify { assistConfigManager.setSelectedWakeWordModel(microWakeWordModelConfigs[1]) }
        }
    }

    @Nested
    inner class TestWakeWordTest {

        @Test
        fun `Given not testing when setTestingWakeWord true then update state`() = runTest {
            viewModel = createViewModel()
            runCurrent()

            viewModel.setTestingWakeWord(true)

            assertTrue(viewModel.uiState.value.isTestingWakeWord)
            assertFalse(viewModel.uiState.value.wakeWordDetected)
        }

        @Test
        fun `Given testing when setTestingWakeWord false then update state`() = runTest {
            viewModel = createViewModel()
            runCurrent()

            viewModel.setTestingWakeWord(true)
            viewModel.setTestingWakeWord(false)

            assertFalse(viewModel.uiState.value.isTestingWakeWord)
        }

        @Test
        fun `Given testing when wake word detected then show detected and reset after debounce`() = runTest {
            viewModel = createViewModel()
            runCurrent()

            viewModel.setTestingWakeWord(true)
            wakeWordListeningUseCase.notifyWakeWordDetected()
            runCurrent()

            assertTrue(viewModel.uiState.value.wakeWordDetected)

            advanceTimeBy(WAKE_WORD_TEST_DEBOUNCE + 1.seconds)
            runCurrent()

            assertFalse(viewModel.uiState.value.wakeWordDetected)
        }

        @Test
        fun `Given not testing when wake word detected then ignore detection`() = runTest {
            viewModel = createViewModel()
            runCurrent()

            wakeWordListeningUseCase.notifyWakeWordDetected()
            runCurrent()

            assertFalse(viewModel.uiState.value.wakeWordDetected)
        }
    }

    @Nested
    inner class CustomWakeWordTest {

        private val configUri = mockk<Uri>()
        private val modelUri = mockk<Uri>()
        private val pickedFiles = CustomWakeWordFiles(configUri = configUri, modelUri = modelUri)

        private fun pickFiles() {
            viewModel.onCustomWakeWordConfigFilePicked(configUri)
            viewModel.onCustomWakeWordModelFilePicked(modelUri)
        }

        @Test
        fun `Given the sheet is closed when onOpenAddCustomWakeWord then open an empty sheet`() = runTest {
            viewModel = createViewModel()
            runCurrent()

            viewModel.onOpenAddCustomWakeWord()

            assertEquals(AddCustomWakeWordUiState(), viewModel.uiState.value.addCustomWakeWord)
        }

        @Test
        fun `Given picked files when imported then select it, close the sheet and notify`() = runTest {
            val modelsAfterImport = microWakeWordModelConfigs + customMicroWakeWordModelConfig
            coEvery { assistConfigManager.importCustomWakeWordModel(pickedFiles) } returns
                CustomWakeWordImportResult.Success(customMicroWakeWordModelConfig)
            viewModel = createViewModel()
            runCurrent()
            coEvery { assistConfigManager.getAvailableModels() } returns modelsAfterImport

            viewModel.events.test {
                viewModel.onOpenAddCustomWakeWord()
                pickFiles()
                runCurrent()

                assertEquals(AssistSettingsEvent.CustomWakeWordImported("Hey Custom"), awaitItem())
            }
            coVerify { assistConfigManager.setSelectedWakeWordModel(customMicroWakeWordModelConfig) }
            val state = viewModel.uiState.value
            assertEquals(customMicroWakeWordModelConfig, state.selectedWakeWordModel)
            assertEquals(modelsAfterImport, state.availableModels)
            assertNull(state.addCustomWakeWord)
        }

        @Test
        fun `Given an invalid model when imported then keep the sheet open with the error and keep the selection`() = runTest {
            coEvery { assistConfigManager.importCustomWakeWordModel(any()) } returns
                CustomWakeWordImportResult.IncompatibleModel
            viewModel = createViewModel()
            runCurrent()

            viewModel.events.test {
                viewModel.onOpenAddCustomWakeWord()
                pickFiles()
                runCurrent()

                expectNoEvents()
            }
            coVerify(exactly = 0) { assistConfigManager.setSelectedWakeWordModel(any()) }
            val state = viewModel.uiState.value
            assertEquals(microWakeWordModelConfigs[0], state.selectedWakeWordModel)
            assertEquals(
                AddCustomWakeWordUiState(configFileUri = configUri, error = CustomWakeWordImportResult.IncompatibleModel),
                state.addCustomWakeWord,
            )
        }

        @Test
        fun `Given an error when another json file is picked then the error is cleared`() = runTest {
            coEvery { assistConfigManager.importCustomWakeWordModel(any()) } returns
                CustomWakeWordImportResult.IncompatibleModel
            viewModel = createViewModel()
            runCurrent()
            viewModel.onOpenAddCustomWakeWord()
            pickFiles()
            runCurrent()

            viewModel.onCustomWakeWordConfigFilePicked(mockk())

            assertNull(viewModel.uiState.value.addCustomWakeWord?.error)
        }

        @Test
        fun `Given the json file picked when the tflite file is picked then import both files`() = runTest {
            coEvery { assistConfigManager.importCustomWakeWordModel(any()) } returns
                CustomWakeWordImportResult.Success(customMicroWakeWordModelConfig)
            viewModel = createViewModel()
            runCurrent()
            viewModel.onOpenAddCustomWakeWord()

            viewModel.onCustomWakeWordConfigFilePicked(configUri)
            assertTrue(viewModel.uiState.value.addCustomWakeWord!!.canPickModelFile)
            viewModel.onCustomWakeWordModelFilePicked(modelUri)
            runCurrent()

            coVerify {
                assistConfigManager.importCustomWakeWordModel(pickedFiles)
            }
            assertNull(viewModel.uiState.value.addCustomWakeWord)
        }

        @Test
        fun `Given no json file picked when a tflite file is picked then nothing is imported`() = runTest {
            viewModel = createViewModel()
            runCurrent()
            viewModel.onOpenAddCustomWakeWord()

            assertFalse(viewModel.uiState.value.addCustomWakeWord!!.canPickModelFile)
            viewModel.onCustomWakeWordModelFilePicked(modelUri)
            runCurrent()

            coVerify(exactly = 0) { assistConfigManager.importCustomWakeWordModel(any()) }
        }

        @Test
        fun `Given the pickers were cancelled when files are picked then nothing changes`() = runTest {
            viewModel = createViewModel()
            runCurrent()
            viewModel.onOpenAddCustomWakeWord()

            viewModel.onCustomWakeWordConfigFilePicked(null)
            viewModel.onCustomWakeWordModelFilePicked(null)
            runCurrent()

            assertEquals(AddCustomWakeWordUiState(), viewModel.uiState.value.addCustomWakeWord)
            coVerify(exactly = 0) { assistConfigManager.importCustomWakeWordModel(any()) }
        }

        @Test
        fun `Given a picked json file when the sheet is dismissed and opened again then it starts over`() = runTest {
            viewModel = createViewModel()
            runCurrent()
            viewModel.onOpenAddCustomWakeWord()
            viewModel.onCustomWakeWordConfigFilePicked(configUri)

            viewModel.onDismissAddCustomWakeWord()
            assertNull(viewModel.uiState.value.addCustomWakeWord)
            viewModel.onOpenAddCustomWakeWord()
            viewModel.onCustomWakeWordModelFilePicked(modelUri)
            runCurrent()

            coVerify(exactly = 0) { assistConfigManager.importCustomWakeWordModel(any()) }
        }

        @Test
        fun `Given a picked json file when the app is recreated then the tflite file still completes the import`() = runTest {
            val savedStateHandle = SavedStateHandle()
            viewModel = createViewModel(savedStateHandle)
            runCurrent()
            viewModel.onOpenAddCustomWakeWord()
            viewModel.onCustomWakeWordConfigFilePicked(configUri)

            // Android stops the app while the picker is open, a new view model gets the saved state
            viewModel = createViewModel(savedStateHandle)
            runCurrent()
            assertEquals(
                AddCustomWakeWordUiState(configFileUri = configUri),
                viewModel.uiState.value.addCustomWakeWord,
            )
            viewModel.onCustomWakeWordModelFilePicked(modelUri)
            runCurrent()

            coVerify {
                assistConfigManager.importCustomWakeWordModel(pickedFiles)
            }
        }

        @Test
        fun `Given a closed sheet when the app is recreated then the sheet stays closed`() = runTest {
            val savedStateHandle = SavedStateHandle()
            viewModel = createViewModel(savedStateHandle)
            runCurrent()
            viewModel.onOpenAddCustomWakeWord()
            viewModel.onDismissAddCustomWakeWord()

            viewModel = createViewModel(savedStateHandle)
            runCurrent()

            assertNull(viewModel.uiState.value.addCustomWakeWord)
        }

        @Test
        fun `Given an import running when the sheet is dismissed and opened again then it shows the import`() = runTest {
            val result = CompletableDeferred<CustomWakeWordImportResult>()
            coEvery { assistConfigManager.importCustomWakeWordModel(any()) } coAnswers { result.await() }
            viewModel = createViewModel()
            runCurrent()
            viewModel.onOpenAddCustomWakeWord()
            pickFiles()
            runCurrent()

            viewModel.onDismissAddCustomWakeWord()
            viewModel.onOpenAddCustomWakeWord()
            assertTrue(viewModel.uiState.value.addCustomWakeWord!!.isImporting)
            // The pickers are disabled while the import runs
            pickFiles()
            result.complete(CustomWakeWordImportResult.IncompatibleModel)
            runCurrent()

            coVerify(exactly = 1) { assistConfigManager.importCustomWakeWordModel(any()) }
            assertEquals(
                AddCustomWakeWordUiState(error = CustomWakeWordImportResult.IncompatibleModel),
                viewModel.uiState.value.addCustomWakeWord,
            )
        }

        @Test
        fun `Given an import running when the sheet is dismissed and the import fails then notify the failure`() = runTest {
            val result = CompletableDeferred<CustomWakeWordImportResult>()
            coEvery { assistConfigManager.importCustomWakeWordModel(any()) } coAnswers { result.await() }
            viewModel = createViewModel()
            runCurrent()

            viewModel.events.test {
                viewModel.onOpenAddCustomWakeWord()
                pickFiles()
                runCurrent()
                viewModel.onDismissAddCustomWakeWord()
                result.complete(CustomWakeWordImportResult.IncompatibleModel)
                runCurrent()

                assertEquals(
                    AssistSettingsEvent.CustomWakeWordImportFailed(CustomWakeWordImportResult.IncompatibleModel),
                    awaitItem(),
                )
            }
            assertNull(viewModel.uiState.value.addCustomWakeWord)
        }

        @Test
        fun `Given the selected custom model when onDeleteCustomWakeWord then show the new selection and notify`() = runTest {
            coEvery { assistConfigManager.getSelectedWakeWordModel() } returns customMicroWakeWordModelConfig
            viewModel = createViewModel()
            runCurrent()
            coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]
            coEvery { assistConfigManager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig) } returns true

            viewModel.events.test {
                viewModel.onDeleteCustomWakeWord(customMicroWakeWordModelConfig)
                runCurrent()

                assertEquals(AssistSettingsEvent.CustomWakeWordDeleted("Hey Custom"), awaitItem())
            }
            coVerify { assistConfigManager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig) }
            assertEquals(microWakeWordModelConfigs[0], viewModel.uiState.value.selectedWakeWordModel)
        }

        @Test
        fun `Given the only model deleted when onDeleteCustomWakeWord then show wake word detection disabled`() = runTest {
            coEvery { assistConfigManager.isWakeWordEnabled() } returns true
            coEvery { assistConfigManager.getSelectedWakeWordModel() } returns customMicroWakeWordModelConfig
            viewModel = createViewModel()
            runCurrent()
            assertTrue(viewModel.uiState.value.isWakeWordEnabled)
            coEvery { assistConfigManager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig) } coAnswers {
                coEvery { assistConfigManager.isWakeWordEnabled() } returns false
                coEvery { assistConfigManager.getAvailableModels() } returns emptyList()
                coEvery { assistConfigManager.getSelectedWakeWordModel() } returns null
                true
            }

            viewModel.events.test {
                viewModel.onDeleteCustomWakeWord(customMicroWakeWordModelConfig)
                runCurrent()

                assertEquals(AssistSettingsEvent.CustomWakeWordDeleted("Hey Custom"), awaitItem())
            }
            assertFalse(viewModel.uiState.value.isWakeWordEnabled)
            assertNull(viewModel.uiState.value.selectedWakeWordModel)
        }

        @Test
        fun `Given deleting fails when onDeleteCustomWakeWord then keep the selection and notify the failure`() = runTest {
            coEvery { assistConfigManager.getSelectedWakeWordModel() } returns customMicroWakeWordModelConfig
            coEvery { assistConfigManager.deleteCustomWakeWordModel(customMicroWakeWordModelConfig) } returns false
            viewModel = createViewModel()
            runCurrent()

            viewModel.events.test {
                viewModel.onDeleteCustomWakeWord(customMicroWakeWordModelConfig)
                runCurrent()

                assertEquals(AssistSettingsEvent.CustomWakeWordDeleteFailed("Hey Custom"), awaitItem())
            }
            assertEquals(customMicroWakeWordModelConfig, viewModel.uiState.value.selectedWakeWordModel)
        }

        @Test
        fun `Given a bundled model when onDeleteCustomWakeWord then nothing is deleted`() = runTest {
            viewModel = createViewModel()
            runCurrent()

            viewModel.onDeleteCustomWakeWord(microWakeWordModelConfigs[0])
            runCurrent()

            coVerify(exactly = 0) { assistConfigManager.deleteCustomWakeWordModel(any()) }
        }
    }
}

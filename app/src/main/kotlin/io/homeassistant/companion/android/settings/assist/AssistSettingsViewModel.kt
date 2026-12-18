package io.homeassistant.companion.android.settings.assist

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordImportResult
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * UI state for the Assist settings screen.
 */
data class AssistSettingsUiState(
    val isLoading: Boolean = true,
    val isDefaultAssistant: Boolean = false,
    val isListeningChimeEnabled: Boolean = true,
    val isWakeWordEnabled: Boolean = false,
    val selectedWakeWordModel: MicroWakeWordModelConfig? = null,
    val availableModels: List<MicroWakeWordModelConfig> = emptyList(),
    val isTestingWakeWord: Boolean = false,
    val wakeWordDetected: Boolean = false,
    val isImportingWakeWord: Boolean = false,
)

/**
 * One-shot events of the Assist settings screen, shown as a snackbar.
 */
sealed interface AssistSettingsEvent {
    /** A custom wake word was imported and selected. */
    data class CustomWakeWordImported(val wakeWord: String) : AssistSettingsEvent

    /** A custom wake word could not be imported. */
    data class CustomWakeWordImportFailed(val reason: CustomWakeWordImportResult.Failure) : AssistSettingsEvent

    /** A custom wake word was removed. */
    data class CustomWakeWordDeleted(val wakeWord: String) : AssistSettingsEvent

    /** A custom wake word could not be removed. */
    data class CustomWakeWordDeleteFailed(val wakeWord: String) : AssistSettingsEvent
}

@VisibleForTesting
val WAKE_WORD_TEST_DEBOUNCE = 3.seconds

@HiltViewModel
class AssistSettingsViewModel @Inject internal constructor(
    private val defaultAssistantManager: DefaultAssistantManager,
    private val assistConfigManager: AssistConfigManager,
    private val wakeWordListeningUseCase: WakeWordListeningUseCase,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AssistSettingsUiState())
    val uiState: StateFlow<AssistSettingsUiState> = _uiState.asStateFlow()

    private val _events = Channel<AssistSettingsEvent>(Channel.BUFFERED)

    /** One-shot events to show to the user. */
    val events: Flow<AssistSettingsEvent> = _events.receiveAsFlow()
    private var wakeWordResetJob: Job? = null

    init {
        loadState()
        viewModelScope.launch {
            wakeWordListeningUseCase.detections.collect { onWakeWordDetected() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun loadState() {
        viewModelScope.launch {
            val models = assistConfigManager.getAvailableModels()
            var isEnabled = assistConfigManager.isWakeWordEnabled()
            val selectedModel = assistConfigManager.getSelectedWakeWordModel() ?: models.firstOrNull()
            val isDefaultAssistant = defaultAssistantManager.isDefaultAssistant()
            val isListeningChimeEnabled = assistConfigManager.isListeningChimeEnabled()

            if (!isDefaultAssistant && isEnabled) {
                assistConfigManager.setWakeWordEnabled(false)
                isEnabled = false
            }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    isDefaultAssistant = isDefaultAssistant,
                    isListeningChimeEnabled = isListeningChimeEnabled,
                    isWakeWordEnabled = isEnabled,
                    selectedWakeWordModel = selectedModel,
                    availableModels = models,
                )
            }
        }
    }

    /**
     * Refresh the default assistant status.
     * Call this when returning from system settings.
     */
    fun refreshDefaultAssistantStatus() {
        loadState()
    }

    /**
     * Returns the intent to set the app as the default assistant.
     *
     * Uses RoleManager on Android 10+ with fallback to system settings.
     */
    fun getSetDefaultAssistantIntent(): Intent {
        return defaultAssistantManager.getSetDefaultAssistantIntent()
    }

    /**
     * Toggle wake word detection on or off.
     */
    @SuppressLint("MissingPermission")
    fun onToggleWakeWord(enabled: Boolean) {
        viewModelScope.launch {
            assistConfigManager.setWakeWordEnabled(enabled)
            // setWakeWordEnabled could set a model so we need to get the selected model and update the UI with it
            val model = assistConfigManager.getSelectedWakeWordModel()
            _uiState.update {
                it.copy(isWakeWordEnabled = enabled, selectedWakeWordModel = model)
            }
        }
    }

    /**
     * Toggle the chime played when Assist starts listening without a tap on the screen.
     */
    fun onToggleListeningChime(enabled: Boolean) {
        viewModelScope.launch {
            assistConfigManager.setListeningChimeEnabled(enabled)
            _uiState.update { it.copy(isListeningChimeEnabled = enabled) }
        }
    }

    /**
     * Select a wake word model.
     */
    @SuppressLint("MissingPermission")
    fun onSelectWakeWordModel(model: MicroWakeWordModelConfig) {
        viewModelScope.launch {
            assistConfigManager.setSelectedWakeWordModel(model)
            _uiState.update {
                it.copy(
                    selectedWakeWordModel = model,
                    isTestingWakeWord = false,
                    wakeWordDetected = false,
                )
            }
        }
    }

    /**
     * Import a custom wake word from the files picked by the user and select it.
     *
     * An empty list (the picker was cancelled) is ignored.
     */
    @SuppressLint("MissingPermission")
    fun onImportCustomWakeWord(uris: List<Uri>) {
        if (uris.isEmpty() || _uiState.value.isImportingWakeWord) return
        _uiState.update { it.copy(isImportingWakeWord = true) }
        viewModelScope.launch {
            when (val result = assistConfigManager.importCustomWakeWordModel(uris)) {
                is CustomWakeWordImportResult.Success -> {
                    assistConfigManager.setSelectedWakeWordModel(result.model)
                    val models = assistConfigManager.getAvailableModels()
                    _uiState.update {
                        it.copy(
                            isImportingWakeWord = false,
                            availableModels = models,
                            selectedWakeWordModel = result.model,
                            isTestingWakeWord = false,
                            wakeWordDetected = false,
                        )
                    }
                    _events.send(AssistSettingsEvent.CustomWakeWordImported(result.model.wakeWord))
                }
                is CustomWakeWordImportResult.Failure -> {
                    _uiState.update { it.copy(isImportingWakeWord = false) }
                    _events.send(AssistSettingsEvent.CustomWakeWordImportFailed(result))
                }
            }
        }
    }

    /**
     * Remove a custom wake word. If it was selected, the default wake word is selected instead.
     */
    @SuppressLint("MissingPermission")
    fun onDeleteCustomWakeWord(model: MicroWakeWordModelConfig) {
        if (!model.isCustom) return
        viewModelScope.launch {
            val deleted = assistConfigManager.deleteCustomWakeWordModel(model)
            val models = assistConfigManager.getAvailableModels()
            val selectedModel = assistConfigManager.getSelectedWakeWordModel() ?: models.firstOrNull()
            _uiState.update {
                it.copy(
                    availableModels = models,
                    selectedWakeWordModel = selectedModel,
                    isTestingWakeWord = false,
                    wakeWordDetected = false,
                )
            }
            _events.send(
                if (deleted) {
                    AssistSettingsEvent.CustomWakeWordDeleted(model.wakeWord)
                } else {
                    AssistSettingsEvent.CustomWakeWordDeleteFailed(model.wakeWord)
                },
            )
        }
    }

    /**
     * Shows the detection feedback while test mode is active, and resets it after a debounce period.
     */
    private fun onWakeWordDetected() {
        if (!_uiState.value.isTestingWakeWord) return
        wakeWordResetJob?.cancel()
        _uiState.update { it.copy(wakeWordDetected = true) }
        wakeWordResetJob = viewModelScope.launch {
            delay(WAKE_WORD_TEST_DEBOUNCE)
            _uiState.update { it.copy(wakeWordDetected = false) }
        }
    }

    /**
     * Toggle the test mode UI state.
     *
     * Called by the Fragment when the user starts or stops testing.
     */
    fun setTestingWakeWord(testing: Boolean) {
        wakeWordResetJob?.cancel()
        _uiState.update { it.copy(isTestingWakeWord = testing, wakeWordDetected = false) }
    }
}

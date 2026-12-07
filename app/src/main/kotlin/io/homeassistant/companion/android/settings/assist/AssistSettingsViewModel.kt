package io.homeassistant.companion.android.settings.assist

import android.annotation.SuppressLint
import android.content.Intent
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
)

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

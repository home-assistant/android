package io.homeassistant.companion.android.settings.assist

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import androidx.annotation.RequiresPermission
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordImportResult
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordSource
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
    val addCustomWakeWord: AddCustomWakeWordUiState? = null,
)

/**
 * UI state of the sheet to add a custom wake word.
 *
 * @param link the link to the `.json` configuration typed by the user
 * @param isConfigFilePicked whether the `.json` file was picked, so the `.tflite` file can be picked next
 * @param isImporting whether a model is being imported
 * @param error why the last import failed, if it did
 */
data class AddCustomWakeWordUiState(
    val link: String = "",
    val isConfigFilePicked: Boolean = false,
    val isImporting: Boolean = false,
    val error: CustomWakeWordImportResult.Failure? = null,
) {
    /** Whether the model can be added from [link]. */
    val canAddFromLink: Boolean
        get() = link.isNotBlank() && !isImporting

    /** Whether the `.json` file can be picked. */
    val canPickConfigFile: Boolean
        get() = !isImporting

    /** Whether the `.tflite` file can be picked: only after the `.json` file. */
    val canPickModelFile: Boolean
        get() = isConfigFilePicked && !isImporting
}

/**
 * One-shot events of the Assist settings screen, shown as a snackbar.
 */
sealed interface AssistSettingsEvent {
    /** A custom wake word was imported and selected. */
    data class CustomWakeWordImported(val wakeWord: String) : AssistSettingsEvent

    /** A custom wake word was removed. */
    data class CustomWakeWordDeleted(val wakeWord: String) : AssistSettingsEvent

    /** A custom wake word could not be removed. */
    data class CustomWakeWordDeleteFailed(val wakeWord: String) : AssistSettingsEvent
}

@VisibleForTesting
val WAKE_WORD_TEST_DEBOUNCE = 3.seconds

// One function per user action of the screen, including the add custom wake word sheet
@Suppress("TooManyFunctions")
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

    /** The `.json` file picked in the add custom wake word sheet, waiting for its `.tflite` file. */
    private var pickedConfigUri: Uri? = null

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
     * Open the sheet to add a custom wake word.
     */
    fun onOpenAddCustomWakeWord() {
        pickedConfigUri = null
        _uiState.update { it.copy(addCustomWakeWord = AddCustomWakeWordUiState()) }
    }

    /**
     * Close the sheet to add a custom wake word. An import in progress still completes.
     */
    fun onDismissAddCustomWakeWord() {
        pickedConfigUri = null
        _uiState.update { it.copy(addCustomWakeWord = null) }
    }

    /**
     * Update the link to the `.json` configuration typed by the user.
     */
    fun onCustomWakeWordLinkChange(link: String) {
        updateAddCustomWakeWord { it.copy(link = link, error = null) }
    }

    /**
     * Import the custom wake word from the typed link and select it.
     */
    fun onAddCustomWakeWordFromLink() {
        val sheet = _uiState.value.addCustomWakeWord ?: return
        if (!sheet.canAddFromLink) return
        importCustomWakeWord(CustomWakeWordSource.Link(sheet.link.trim()))
    }

    /**
     * Keep the `.json` file picked by the user, so the `.tflite` file can be picked next.
     *
     * A `null` uri (the picker was cancelled) is ignored.
     */
    fun onCustomWakeWordConfigFilePicked(uri: Uri?) {
        if (uri == null || _uiState.value.addCustomWakeWord?.canPickConfigFile != true) return
        pickedConfigUri = uri
        updateAddCustomWakeWord { it.copy(isConfigFilePicked = true, error = null) }
    }

    /**
     * Import the custom wake word from the picked `.json` file and this `.tflite` file, and select it.
     *
     * A `null` uri (the picker was cancelled) is ignored.
     */
    fun onCustomWakeWordModelFilePicked(uri: Uri?) {
        val configUri = pickedConfigUri
        if (uri == null || configUri == null || _uiState.value.addCustomWakeWord?.canPickModelFile != true) return
        importCustomWakeWord(CustomWakeWordSource.Files(configUri = configUri, modelUri = uri))
    }

    @SuppressLint("MissingPermission")
    private fun importCustomWakeWord(source: CustomWakeWordSource) {
        updateAddCustomWakeWord { it.copy(isImporting = true, error = null) }
        viewModelScope.launch {
            when (val result = assistConfigManager.importCustomWakeWordModel(source)) {
                is CustomWakeWordImportResult.Success -> onCustomWakeWordImported(result.model)
                is CustomWakeWordImportResult.Failure ->
                    updateAddCustomWakeWord { it.copy(isImporting = false, error = result) }
            }
        }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private suspend fun onCustomWakeWordImported(model: MicroWakeWordModelConfig) {
        assistConfigManager.setSelectedWakeWordModel(model)
        val models = assistConfigManager.getAvailableModels()
        pickedConfigUri = null
        _uiState.update {
            it.copy(
                addCustomWakeWord = null,
                availableModels = models,
                selectedWakeWordModel = model,
                isTestingWakeWord = false,
                wakeWordDetected = false,
            )
        }
        _events.send(AssistSettingsEvent.CustomWakeWordImported(model.wakeWord))
    }

    /** Updates the add custom wake word sheet, if it is open. */
    private fun updateAddCustomWakeWord(transform: (AddCustomWakeWordUiState) -> AddCustomWakeWordUiState) {
        _uiState.update { state -> state.copy(addCustomWakeWord = state.addCustomWakeWord?.let(transform)) }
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

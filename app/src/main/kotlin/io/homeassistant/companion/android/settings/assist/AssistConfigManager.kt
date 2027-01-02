package io.homeassistant.companion.android.settings.assist

import android.Manifest
import android.content.Context
import androidx.annotation.RequiresPermission
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordFiles
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordImportResult
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordModelStore
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.common.util.SuspendLazy
import javax.inject.Inject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val DEFAULT_WAKE_WORD = "Okay Nabu"

/**
 * Manager for Assist settings and wake word model information.
 */
interface AssistConfigManager {
    /**
     * Returns a list of all available wake word models: the bundled ones, followed by the ones imported by the user.
     * On unsupported devices, the list contains only the imported models.
     */
    suspend fun getAvailableModels(): List<MicroWakeWordModelConfig>

    /**
     * Returns whether wake word detection is enabled.
     */
    suspend fun isWakeWordEnabled(): Boolean

    /**
     * Sets whether wake word detection is enabled.
     *
     * When enabling, if no wake word model is currently selected, the first available
     * model is automatically set as the default. This also starts or stops the wake
     * word detection service accordingly.
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    suspend fun setWakeWordEnabled(enabled: Boolean)

    /**
     * Returns the currently selected wake word model or null if no model is selected
     * or the previously selected model is no longer available.
     */
    suspend fun getSelectedWakeWordModel(): MicroWakeWordModelConfig?

    /**
     * Sets the selected wake word model.
     *
     * If wake word detection is enabled and the selection changed, restarts the service
     * to apply the new model.
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    suspend fun setSelectedWakeWordModel(model: MicroWakeWordModelConfig)

    /**
     * Imports a custom wake word model: a microWakeWord `.json` configuration and its `.tflite` model,
     * picked on the device. The imported model is not selected automatically.
     */
    suspend fun importCustomWakeWordModel(files: CustomWakeWordFiles): CustomWakeWordImportResult

    /**
     * Deletes a custom wake word model imported by the user.
     *
     * If it was the selected model, the default model is selected instead and, when wake word
     * detection is enabled, the listener is restarted with it. If no other model is available,
     * wake word detection is disabled.
     *
     * @return `true` if the model was deleted, `false` if it is not a custom model or deleting it failed
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    suspend fun deleteCustomWakeWordModel(model: MicroWakeWordModelConfig): Boolean

    /**
     * Returns whether a chime plays when Assist starts listening without the user tapping the screen.
     */
    suspend fun isListeningChimeEnabled(): Boolean

    /**
     * Sets whether a chime plays when Assist starts listening without the user tapping the screen.
     */
    suspend fun setListeningChimeEnabled(enabled: Boolean)
}

class AssistConfigManagerImpl @Inject constructor(
    @ApplicationContext context: Context,
    private val prefsRepository: PrefsRepository,
    private val wakeWordListeningUseCase: WakeWordListeningUseCase,
    private val customWakeWordModelStore: CustomWakeWordModelStore,
) : AssistConfigManager {

    private val bundledModels = SuspendLazy { MicroWakeWordModelConfig.loadAvailableModels(context) }

    /**
     * Serializes the changes to the selected wake word. Otherwise an import that selects its word
     * while a removal falls back to the default model can lose its selection.
     */
    private val selectionMutex = Mutex()

    override suspend fun getAvailableModels(): List<MicroWakeWordModelConfig> {
        return bundledModels.get() + customWakeWordModelStore.getModels().sortedBy { it.wakeWord }
    }

    override suspend fun isWakeWordEnabled(): Boolean = prefsRepository.isWakeWordEnabled()

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override suspend fun setWakeWordEnabled(enabled: Boolean) {
        selectionMutex.withLock { setWakeWordEnabledLocked(enabled) }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private suspend fun setWakeWordEnabledLocked(enabled: Boolean) {
        prefsRepository.setWakeWordEnabled(enabled)
        if (!enabled) {
            wakeWordListeningUseCase.stopListening()
            return
        }

        if (getSelectedWakeWordModel() == null && !selectDefaultModel()) {
            FailFast.fail { "No wake word models available, not starting listener" }
            return
        }
        wakeWordListeningUseCase.startListening()
    }

    override suspend fun getSelectedWakeWordModel(): MicroWakeWordModelConfig? {
        val wakeWordName = prefsRepository.getSelectedWakeWord() ?: return null
        return getAvailableModels().find { it.wakeWord == wakeWordName }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override suspend fun setSelectedWakeWordModel(model: MicroWakeWordModelConfig) {
        selectionMutex.withLock {
            val previousWakeWord = prefsRepository.getSelectedWakeWord()
            prefsRepository.setSelectedWakeWord(model.wakeWord)

            if (model.wakeWord != previousWakeWord && prefsRepository.isWakeWordEnabled()) {
                wakeWordListeningUseCase.startListening()
            }
        }
    }

    override suspend fun importCustomWakeWordModel(files: CustomWakeWordFiles): CustomWakeWordImportResult {
        val existingWakeWords = getAvailableModels().map { it.wakeWord }.toSet()
        return customWakeWordModelStore.import(files, existingWakeWords)
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override suspend fun deleteCustomWakeWordModel(model: MicroWakeWordModelConfig): Boolean = selectionMutex.withLock {
        if (!model.isCustom || !customWakeWordModelStore.delete(model)) return@withLock false

        if (prefsRepository.getSelectedWakeWord() == model.wakeWord) {
            val hasFallbackModel = selectDefaultModel()
            if (prefsRepository.isWakeWordEnabled()) {
                if (hasFallbackModel) {
                    wakeWordListeningUseCase.startListening()
                } else {
                    // Nothing is left to listen for, such as on a device without bundled models
                    setWakeWordEnabledLocked(false)
                }
            }
        }
        true
    }

    /**
     * Selects the default model, or the first available one if the default is missing.
     *
     * @return `false` if no model is available
     */
    private suspend fun selectDefaultModel(): Boolean {
        val available = getAvailableModels()
        val defaultModel = available.find { it.wakeWord == DEFAULT_WAKE_WORD } ?: available.firstOrNull()
        defaultModel?.let { prefsRepository.setSelectedWakeWord(it.wakeWord) }
        return defaultModel != null
    }

    override suspend fun isListeningChimeEnabled(): Boolean = prefsRepository.isAssistListeningChimeEnabled()

    override suspend fun setListeningChimeEnabled(enabled: Boolean) {
        prefsRepository.setAssistListeningChimeEnabled(enabled)
    }
}

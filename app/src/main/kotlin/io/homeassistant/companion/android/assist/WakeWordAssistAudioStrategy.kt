package io.homeassistant.companion.android.assist

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ViewModelScoped
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerFactory
import io.homeassistant.companion.android.common.assist.AssistAudioFocus
import io.homeassistant.companion.android.common.assist.AssistAudioFocusImpl
import io.homeassistant.companion.android.common.assist.AssistAudioStrategy
import io.homeassistant.companion.android.common.util.VoiceAudioRecorder
import io.homeassistant.companion.android.settings.assist.AssistConfigManager
import io.homeassistant.companion.android.settings.assist.DefaultAssistantManager
import javax.inject.Inject
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import timber.log.Timber

/**
 * Audio strategy that uses a shared [VoiceAudioRecorder] for both the Assist pipeline
 * and wake word detection.
 *
 * The same [voiceAudioRecorder] instance is shared with the [WakeWordListener][io.homeassistant.companion.android.assist.wakeword.WakeWordListener]
 * (via the [WakeWordListenerFactory]). [VoiceAudioRecorder.audioData] is a shared flow
 * backed by a single [android.media.AudioRecord], so both the wake word listener and the
 * pipeline can collect concurrently without creating multiple recorder instances.
 *
 * The [wakeWordDetected] flow controls the listener's lifecycle: collecting it starts
 * the listener, and cancelling the collection stops it and releases all resources. The listener
 * takes over from the background wake word service, which is stopped meanwhile.
 *
 * It is scoped to the ViewModel since it holds the listener of a single Assist screen.
 */
@ViewModelScoped
class WakeWordAssistAudioStrategy @Inject constructor(
    @ApplicationContext private val context: Context,
    voiceAudioRecorder: VoiceAudioRecorder,
    wakeWordListenerFactory: WakeWordListenerFactory,
    private val assistConfigManager: AssistConfigManager,
    private val defaultAssistantManager: DefaultAssistantManager,
    private val wakeWordListeningUseCase: WakeWordListeningUseCase,
) : AssistAudioStrategy,
    AssistAudioFocus by AssistAudioFocusImpl(context.getSystemService()) {

    private val detections = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    @Volatile
    private var activeSessionToken: Long? = null

    private val listener by lazy {
        wakeWordListenerFactory.create(
            onWakeWordDetected = { modelConfig ->
                detections.tryEmit(modelConfig.wakeWord)
            },
            onListenerStopped = { wakeWordListeningUseCase.resumeListening(sessionToken = activeSessionToken) },
        )
    }

    override val audioData: Flow<ShortArray> = voiceAudioRecorder.audioData

    /**
     * Cold flow that starts the wake word listener when collected, with the settings at that time:
     * nothing is detected when the wake word is disabled, and the selected model is used. Like the
     * background service, it only listens while the app is the default assistant and can record audio.
     *
     * The listener runs in the scope of the collection, so it stops when the collection is cancelled.
     */
    @SuppressLint("MissingPermission")
    override val wakeWordDetected: Flow<String> = callbackFlow {
        val model = if (canDetectWakeWord()) selectedModel() else null
        if (model == null) {
            awaitClose()
            return@callbackFlow
        }

        // A previous collection can still be stopping: wait for it to report its stop
        // before stopping the background listener
        listener.stop()
        wakeWordListeningUseCase.stopListeningAndWait()
        activeSessionToken = wakeWordListeningUseCase.latestAssistSessionToken.takeIf { it > 0L }
        listener.start(coroutineScope = this, modelConfig = model)

        detections.collect {
            send(it)
        }
    }

    /**
     * @return `true` if wake word functionality is enabled, the app has the assistant role and
     * permission to use the microphone. The setting stays enabled when the assistant role or the
     * permission is lost, so they are checked too.
     */
    private suspend fun canDetectWakeWord(): Boolean = assistConfigManager.isWakeWordEnabled() &&
        defaultAssistantManager.isDefaultAssistant() &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    /** The model selected in the settings, or the first available one if none is selected. */
    private suspend fun selectedModel(): MicroWakeWordModelConfig? {
        val model = assistConfigManager.getSelectedWakeWordModel()
            ?: assistConfigManager.getAvailableModels().firstOrNull()
        if (model == null) Timber.w("No wake word model available, not listening")
        return model
    }
}

package io.homeassistant.companion.android.assist

import android.app.Application
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.ui.AssistMessage
import io.homeassistant.companion.android.assist.ui.AssistUiPipeline
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.assist.AssistAudioStrategy
import io.homeassistant.companion.android.common.assist.AssistChimeUseCase
import io.homeassistant.companion.android.common.assist.AssistEvent
import io.homeassistant.companion.android.common.assist.AssistViewModelBase
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineResponse
import io.homeassistant.companion.android.common.util.AudioUrlPlayer
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber

@VisibleForTesting
internal val CLOSE_INACTIVE = 30.seconds

/**
 * What started the Assist interaction.
 */
sealed interface AssistTrigger {
    /** A screen interaction: the Assist button, a shortcut, a widget, the microphone button, or a pipeline change. */
    data object ScreenUi : AssistTrigger

    /**
     * Android launched the app as the device assistant: a gesture, power or home long-press, headset
     * button. These are Android's triggers, not the app's [WakeWord].
     */
    data object SystemAssistant : AssistTrigger

    /** The app's on-device wake word engine heard [phrase]. */
    data class WakeWord(val phrase: String) : AssistTrigger

    /** The assistant reopened the microphone to continue the conversation, without a new user action. */
    data object ContinueConversation : AssistTrigger
}

@Suppress("LongParameterList")
@HiltViewModel(assistedFactory = AssistViewModel.Factory::class)
class AssistViewModel internal constructor(
    serverManager: ServerManager,
    initialAudioStrategy: AssistAudioStrategy,
    audioUrlPlayer: AudioUrlPlayer,
    private val chimeUseCase: AssistChimeUseCase,
    private val wakeWordListeningUseCase: WakeWordListeningUseCase,
    application: Application,
    audioDispatcher: CoroutineDispatcher,
) : AssistViewModelBase(serverManager, initialAudioStrategy, audioUrlPlayer, application, audioDispatcher) {

    @AssistedInject
    internal constructor(
        serverManager: ServerManager,
        @Assisted initialAudioStrategy: AssistAudioStrategy,
        audioUrlPlayer: AudioUrlPlayer,
        chimeUseCase: AssistChimeUseCase,
        wakeWordListeningUseCase: WakeWordListeningUseCase,
        application: Application,
    ) : this(
        serverManager,
        initialAudioStrategy,
        audioUrlPlayer,
        chimeUseCase,
        wakeWordListeningUseCase,
        application,
        Dispatchers.Default,
    )

    @AssistedFactory
    interface Factory {
        fun create(audioStrategy: AssistAudioStrategy): AssistViewModel
    }

    private var filteredServerId: Int? = null
    private val allPipelines = mutableMapOf<Int, List<AssistPipelineResponse>>()
    private var selectedPipeline: AssistPipelineResponse? = null
    private var wakeWordPhrase: String? = null

    private var recorderAutoStart = true
    private var requestPermission: (() -> Unit)? = null
    private var requestSilently = true

    /** Trigger of the microphone request that is waiting on a permission prompt, used once granted. */
    private var pendingPermissionTrigger: AssistTrigger? = null

    private val startMessage =
        AssistMessage(application.getString(commonR.string.assist_how_can_i_assist), isInput = false)
    private val _conversation = mutableStateListOf(startMessage)

    /**
     * Conversation messages to display. The input placeholder marking an active voice recording is
     * hidden: listening is already conveyed by the microphone button animation.
     */
    val conversation: List<AssistMessage> by derivedStateOf {
        _conversation.filterNot { it.isInput && it.isPlaceholder }
    }

    private val _pipelines = mutableStateListOf<AssistUiPipeline>()
    val pipelines: List<AssistUiPipeline> = _pipelines

    var currentPipeline by mutableStateOf<AssistUiPipeline?>(null)
        private set

    var inputMode by mutableStateOf<AssistInputMode?>(null)
        private set

    var userCanManagePipelines by mutableStateOf(false)
        private set

    var shouldFinish by mutableStateOf(false)
        private set

    /** When true, the UI should not be shown yet (waiting to confirm the pipeline is not a duplicate wake-up). The activity should finish if a duplicate is detected. */
    var pendingWakeWordConfirmation by mutableStateOf(false)
        private set

    /** What opened this session, reused when listening restarts on its own (continued conversation). */
    private var sessionTrigger: AssistTrigger = AssistTrigger.ScreenUi
    private var inactivityTimerJob: Job? = null

    /** Listens for the wake word while the screen is visible. */
    private var wakeWordJob: Job? = null

    /** Whether the screen is hidden: the conversation is kept, but the microphone must not open on its own. */
    private var isHidden = false

    fun onCreate(
        hasPermission: Boolean,
        serverId: Int?,
        pipelineId: String?,
        startListening: Boolean?,
        launchTrigger: AssistTrigger,
    ) {
        viewModelScope.launch {
            val wakeWordPhrase = (launchTrigger as? AssistTrigger.WakeWord)?.phrase
            this@AssistViewModel.hasPermission = hasPermission
            this@AssistViewModel.wakeWordPhrase = wakeWordPhrase
            this@AssistViewModel.sessionTrigger = launchTrigger
            serverId?.let {
                filteredServerId = serverId
                selectedServerId = serverId
            }
            startListening?.let { recorderAutoStart = it }

            if (!serverManager.isRegistered()) {
                inputMode = AssistInputMode.BLOCKED
                _conversation.clear()
                _conversation.add(
                    AssistMessage(app.getString(commonR.string.not_registered), isInput = false),
                )
                return@launch
            }

            if (
                pipelineId == PIPELINE_LAST_USED &&
                recorderAutoStart &&
                hasPermission &&
                hasMicrophone &&
                serverManager.getServer(selectedServerId) != null &&
                serverManager.integrationRepository(selectedServerId).getLastUsedPipelineSttSupport()
            ) {
                // The checks above suspend, the screen can be hidden by now
                if (!isHidden) {
                    // Start microphone recording to prevent missing voice input while doing network checks
                    pendingWakeWordConfirmation = wakeWordPhrase != null
                    onMicrophoneInput(proactive = true, trigger = sessionTrigger)
                }
            }

            val supported = checkSupport()
            if (supported != true) stopRecording()
            if (supported == null) { // Couldn't get config
                inputMode = AssistInputMode.BLOCKED
                _conversation.clear()
                _conversation.add(
                    AssistMessage(app.getString(commonR.string.assist_connnect), isInput = false),
                )
            } else if (!supported) { // Core too old or doesn't include assist pipeline
                inputMode = AssistInputMode.BLOCKED
                _conversation.clear()
                _conversation.add(
                    AssistMessage(
                        app.getString(
                            commonR.string.no_assist_support,
                            "2023.5",
                            app.getString(commonR.string.no_assist_support_assist_pipeline),
                        ),
                        isInput = false,
                    ),
                )
            } else {
                setPipeline(
                    when {
                        pipelineId == PIPELINE_LAST_USED -> serverManager.integrationRepository(
                            selectedServerId,
                        ).getLastUsedPipelineId()

                        pipelineId == PIPELINE_PREFERRED -> null
                        pipelineId?.isNotBlank() == true -> pipelineId
                        else -> null
                    },
                    trigger = sessionTrigger,
                )
            }

            if (serverManager.isRegistered()) {
                loadPipelines()
            }
            userCanManagePipelines = serverManager.getServer()?.user?.isAdmin == true
        }
    }

    /**
     * Update the state of the Assist dialog for a new 'assistant triggered' action
     * @param lockedMatches whether the locked state changed and contents should be cleared
     * @param launchTrigger what triggered the new action, resolved by the activity the same way as
     * the initial launch so a reused session keeps its real trigger (e.g. a wake word)
     */
    fun onNewIntent(lockedMatches: Boolean, launchTrigger: AssistTrigger) {
        if (!lockedMatches && inputMode != AssistInputMode.BLOCKED) {
            _conversation.clear()
            _conversation.add(startMessage)
            // The conversation kept by the server must not cross the lock screen either
            clearPipelineData()
        }
        // The wake word and the system assistant ask to listen, even if the keyboard was used last
        if (inputMode == AssistInputMode.TEXT) inputMode = AssistInputMode.VOICE_INACTIVE
        if (inputMode == AssistInputMode.VOICE_ACTIVE || inputMode == AssistInputMode.VOICE_INACTIVE) {
            sessionTrigger = launchTrigger
            if (launchTrigger is AssistTrigger.WakeWord && inputMode == AssistInputMode.VOICE_INACTIVE) {
                wakeWordPhrase = launchTrigger.phrase
            }
            onMicrophoneInput(trigger = sessionTrigger)
        }
    }

    override fun getInput(): AssistInputMode? = inputMode

    override fun setInput(inputMode: AssistInputMode) {
        this.inputMode = inputMode
        restartInactivityTimer()
    }

    /**
     * Restarts the inactivity timer that closes the Assist dialog after [CLOSE_INACTIVE].
     *
     * The timer only runs when the input mode is [AssistInputMode.VOICE_INACTIVE],
     * TTS audio is not currently playing, and the last conversation message is not a
     * placeholder (assistant finished processing).
     *
     * Disabled for non wake word sessions to avoid auto-closing the dialog while the user
     * is interacting with hands, and while the screen is hidden to keep its conversation.
     */
    private fun restartInactivityTimer() {
        inactivityTimerJob?.cancel()
        if (isHidden || sessionTrigger !is AssistTrigger.WakeWord) return
        fun isInactive(): Boolean {
            val shouldRun = when (inputMode) {
                AssistInputMode.VOICE_INACTIVE -> true
                AssistInputMode.TEXT,
                AssistInputMode.TEXT_ONLY,
                AssistInputMode.VOICE_ACTIVE,
                AssistInputMode.BLOCKED,
                null,
                -> false
            }
            if (!shouldRun || isPlayingAudio) return false

            val lastMessage = _conversation.lastOrNull()
            return !(lastMessage == null || lastMessage.isPlaceholder)
        }

        if (!isInactive()) return

        inactivityTimerJob = viewModelScope.launch {
            delay(CLOSE_INACTIVE)
            if (isInactive()) {
                shouldFinish = true
            } else {
                Timber.d("Inactivity timer expired but Assist is no longer inactive, not finishing")
            }
        }
    }

    private suspend fun checkSupport(): Boolean? {
        if (!serverManager.isRegistered()) return false
        return try {
            if (!serverManager.integrationRepository(
                    selectedServerId,
                ).isHomeAssistantVersionAtLeast(2023, 5, 0)
            ) {
                false
            } else {
                serverManager.webSocketRepository(selectedServerId).getConfig()?.components?.contains("assist_pipeline")
            }
        } catch (e: IllegalStateException) {
            Timber.e(e, "Failed to check support")
            false
        }
    }

    private suspend fun loadPipelines() {
        val serverIds = filteredServerId?.let { listOf(it) } ?: serverManager.servers().map { it.id }
        serverIds.forEach { serverId ->
            viewModelScope.launch {
                val server = serverManager.getServer(serverId)
                val serverPipelines = try {
                    serverManager.webSocketRepository(serverId).getAssistPipelines()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Failed to load assist pipelines")
                    null
                }

                allPipelines[serverId] = serverPipelines?.pipelines ?: emptyList()
                _pipelines.addAll(
                    serverPipelines?.pipelines.orEmpty().map {
                        AssistUiPipeline(
                            serverId = serverId,
                            serverName = server?.friendlyName ?: "",
                            id = it.id,
                            name = it.name,
                        )
                    },
                )
            }
        }
    }

    fun changePipeline(serverId: Int, id: String) = viewModelScope.launch {
        if (serverId == selectedServerId && id == selectedPipeline?.id) return@launch

        stopRecording(sendRecorded = false)
        stopPlayback()

        selectedServerId = serverId
        setPipeline(id, trigger = AssistTrigger.ScreenUi)
    }

    private suspend fun setPipeline(id: String?, trigger: AssistTrigger) {
        selectedPipeline =
            allPipelines[selectedServerId]?.firstOrNull { it.id == id }
                ?: try {
                    serverManager.webSocketRepository(selectedServerId).getAssistPipeline(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Failed to get assist pipeline")
                    null
                }
        selectedPipeline?.let {
            currentPipeline = AssistUiPipeline(
                serverId = selectedServerId,
                serverName = serverManager.getServer(selectedServerId)?.friendlyName ?: "",
                id = it.id,
                name = it.name,
            )
            try {
                serverManager.integrationRepository(selectedServerId).setLastUsedPipeline(it.id, it.sttEngine != null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to set last used pipeline")
            }

            _conversation.clear()
            _conversation.add(startMessage)
            clearPipelineData()
            if (hasMicrophone && it.sttEngine != null) {
                if (recorderAutoStart && (hasPermission || requestSilently)) {
                    inputMode = AssistInputMode.VOICE_INACTIVE
                    if (isHidden) {
                        // The pipeline finished loading after the screen was hidden: nothing will
                        // confirm the wake word, so the screen must not wait for it when shown again
                        pendingWakeWordConfirmation = false
                    } else {
                        onMicrophoneInput(proactive = null, trigger = trigger)
                    }
                } else { // already requested permission once and was denied
                    inputMode = AssistInputMode.TEXT
                }
            } else {
                inputMode = AssistInputMode.TEXT_ONLY
            }
            restartInactivityTimer()
        } ?: run {
            if (!id.isNullOrBlank()) {
                setPipeline(null, trigger) // Try falling back to default pipeline
            } else {
                Timber.w("Server $selectedServerId does not have any pipelines")
                inputMode = AssistInputMode.BLOCKED
                _conversation.clear()
                _conversation.add(
                    AssistMessage(app.getString(commonR.string.assist_error), isInput = false),
                )
            }
        }
    }

    fun onChangeInput() {
        when (inputMode) {
            null, AssistInputMode.BLOCKED, AssistInputMode.TEXT_ONLY -> { /* Do nothing */ }

            AssistInputMode.TEXT -> {
                inputMode = AssistInputMode.VOICE_INACTIVE
                if (hasPermission || requestSilently) {
                    onMicrophoneInput(trigger = AssistTrigger.ScreenUi)
                }
            }

            AssistInputMode.VOICE_INACTIVE -> {
                inputMode = AssistInputMode.TEXT
            }

            AssistInputMode.VOICE_ACTIVE -> {
                stopRecording(sendRecorded = false)
                // Remove placeholder message if present from proactive recording
                if (_conversation.lastOrNull()?.let { it.isPlaceholder && it.isInput } == true) {
                    _conversation.removeAt(_conversation.size - 1)
                }
                inputMode = AssistInputMode.TEXT
            }
        }
        restartInactivityTimer()
    }

    fun onTextInput(input: String) = runAssistPipeline(input)

    /**
     * Start/stop microphone input for Assist, depending on the current state.
     * @param trigger what started listening; anything but [AssistTrigger.ScreenUi] plays the listening
     * chime before capturing audio
     * @param proactive true if proactive, null if not important, false if not
     */
    fun onMicrophoneInput(trigger: AssistTrigger, proactive: Boolean? = false) {
        if (!hasPermission) {
            pendingPermissionTrigger = trigger
            requestPermission?.let { it() }
            return
        }

        if (inputMode == AssistInputMode.VOICE_ACTIVE && proactive == false) {
            stopRecording()
            return
        }

        stopPlayback()

        if (!recorderProactive) {
            audioStrategy.requestFocus()
            setupRecorder(
                onError = {
                    stopRecording()
                    _conversation.add(
                        AssistMessage(app.getString(commonR.string.assist_error), isInput = false, isError = true),
                    )
                },
                beforeRecording = {
                    if (trigger != AssistTrigger.ScreenUi) chimeUseCase.playListeningChimeIfEnabled()
                },
            )
        }
        inputMode = AssistInputMode.VOICE_ACTIVE
        if (proactive == true) _conversation.add(AssistMessage.placeholder(isInput = true))
        if (proactive != true) runAssistPipeline(null)

        restartInactivityTimer()

        recorderProactive = proactive == true
    }

    private fun runAssistPipeline(text: String?) {
        val isVoice = text == null
        stopPlayback()

        val userMessage = text?.let { AssistMessage(it, isInput = true) } ?: AssistMessage.placeholder(isInput = true)
        _conversation.add(userMessage)
        val haMessage = AssistMessage.placeholder(isInput = false)
        if (!isVoice) _conversation.add(haMessage)
        var message = if (isVoice) userMessage else haMessage

        // Capture and clear wake word phrase - it should only be sent once for the initial command
        val wakeWord = wakeWordPhrase.also { wakeWordPhrase = null }

        runAssistPipelineInternal(
            text = text,
            pipeline = selectedPipeline,
            wakeWordPhrase = wakeWord,
        ) { event ->
            when (event) {
                is AssistEvent.Message -> {
                    _conversation.indexOf(message).takeIf { pos -> pos >= 0 }?.let { index ->
                        val isInput = event is AssistEvent.Message.Input
                        val isError = event is AssistEvent.Message.Error
                        _conversation[index] = message.copy(
                            message = event.message.trim(),
                            isInput = isInput,
                            isError = isError,
                        )
                        if (isInput) {
                            _conversation.add(haMessage)
                            message = haMessage
                        }
                        if (isError && inputMode == AssistInputMode.VOICE_ACTIVE) {
                            stopRecording()
                        }
                    }
                    restartInactivityTimer()
                }

                is AssistEvent.MessageChunk -> {
                    val lastMessage = _conversation.last()
                    if (lastMessage == haMessage) {
                        // Remove '...' message and add the chunk received
                        _conversation.removeAt(_conversation.lastIndex)
                        _conversation.add(lastMessage.copy(message = event.chunk))
                    } else {
                        // Replace last message with the updated message with the new chunk append
                        _conversation[_conversation.lastIndex] =
                            lastMessage.copy(message = lastMessage.message + event.chunk)
                    }
                }

                is AssistEvent.PipelineStarted -> { /* handled below */ }

                is AssistEvent.PipelineEnded,
                is AssistEvent.PlaybackFinished,
                -> restartInactivityTimer()

                is AssistEvent.ContinueConversation -> if (!isHidden) {
                    onMicrophoneInput(trigger = AssistTrigger.ContinueConversation)
                }
                is AssistEvent.Dismiss -> shouldFinish = true
            }
            if (!shouldFinish && pendingWakeWordConfirmation) {
                // Any event confirms this is not a duplicate wake-up, so the UI can be shown.
                // Skipped when finishing to avoid a brief UI flash before dismissal.
                pendingWakeWordConfirmation = false
            }
        }
    }

    fun setPermissionInfo(hasPermission: Boolean, callback: () -> Unit) {
        this.hasPermission = hasPermission
        requestPermission = callback
    }

    fun onPermissionResult(granted: Boolean) {
        hasPermission = granted
        val proactive = currentPipeline == null
        // Keep the trigger that requested the microphone (e.g. a screen tap) rather than the session
        // trigger, so the chime only plays for hands-free triggers.
        val trigger = pendingPermissionTrigger ?: sessionTrigger
        pendingPermissionTrigger = null
        if (granted) {
            inputMode = AssistInputMode.VOICE_INACTIVE
            onMicrophoneInput(proactive = proactive, trigger = trigger)
        } else if (requestSilently && !proactive) { // Don't notify the user if they haven't explicitly requested
            inputMode = AssistInputMode.TEXT
        } else if (!requestSilently) {
            _conversation.add(AssistMessage(app.getString(commonR.string.assist_permission), isInput = false))
        }
        restartInactivityTimer()
        if (!proactive) requestSilently = false
    }

    /**
     * Listens for the wake word again, now that the screen is visible.
     */
    fun onStart() {
        isHidden = false
        restartInactivityTimer()
        if (wakeWordJob?.isActive == true) return
        wakeWordJob = viewModelScope.launch {
            audioStrategy.wakeWordDetected.collect { detectedPhrase ->
                if (inputMode != AssistInputMode.VOICE_ACTIVE) {
                    wakeWordPhrase = detectedPhrase
                    onMicrophoneInput(trigger = AssistTrigger.WakeWord(detectedPhrase))
                }
            }
        }
    }

    /**
     * Stops listening while the screen is hidden. The conversation and a running pipeline are kept,
     * so they are still there when the screen is shown again.
     */
    fun onStop() {
        isHidden = true
        wakeWordJob?.cancel()
        // Both can have started again between the screen being paused and stopped
        inactivityTimerJob?.cancel()
        if (inputMode == AssistInputMode.VOICE_ACTIVE) stopRecording()
        // The background listener stops itself when it opens Assist. An Assist that was first
        // opened without a wake word has no listener of its own to resume it once hidden.
        wakeWordListeningUseCase.resumeListening()
    }

    fun onPause() {
        requestPermission = null
        inactivityTimerJob?.cancel()
        stopRecording()
    }

    fun onDestroy() {
        requestPermission = null
        inactivityTimerJob?.cancel()
        stopRecording()
        stopPlayback()
        // This is a safety net: if the listener did not properly start, we still want to resume.
        wakeWordListeningUseCase.resumeListening()
    }
}

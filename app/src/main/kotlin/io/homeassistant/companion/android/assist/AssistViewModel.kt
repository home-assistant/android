package io.homeassistant.companion.android.assist

import android.app.Application
import android.content.Intent
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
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
import javax.inject.Inject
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
@HiltViewModel
class AssistViewModel @VisibleForTesting internal constructor(
    serverManager: ServerManager,
    initialAudioStrategy: AssistAudioStrategy,
    audioUrlPlayer: AudioUrlPlayer,
    private val chimeUseCase: AssistChimeUseCase,
    private val wakeWordListeningUseCase: WakeWordListeningUseCase,
    application: Application,
    audioDispatcher: CoroutineDispatcher,
) : AssistViewModelBase(serverManager, initialAudioStrategy, audioUrlPlayer, application, audioDispatcher) {

    @Inject
    internal constructor(
        serverManager: ServerManager,
        audioStrategy: WakeWordAssistAudioStrategy,
        audioUrlPlayer: AudioUrlPlayer,
        chimeUseCase: AssistChimeUseCase,
        wakeWordListeningUseCase: WakeWordListeningUseCase,
        application: Application,
    ) : this(
        serverManager,
        audioStrategy,
        audioUrlPlayer,
        chimeUseCase,
        wakeWordListeningUseCase,
        application,
        Dispatchers.Default,
    )

    /** Detects the wake word said while the screen is open. */
    private var wakeWordJob: Job? = null

    /** Whether the user left Assist to open a link, which stops listening and speaking until they return. */
    private var isAwayForLink = false

    override val canStartPlayback: Boolean
        get() = !isAwayForLink

    init {
        detectWakeWord()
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

    /**
     * Sets up the session from what launched Assist: its server, pipeline and input.
     *
     * @param serverId server to limit Assist to, or `null` for the pipelines of all servers
     * @param pipelineId pipeline to use, [PIPELINE_LAST_USED] or [PIPELINE_PREFERRED]
     * @param startListening whether to listen once ready, or `null` to keep the default
     */
    fun initialize(
        hasPermission: Boolean,
        serverId: Int?,
        pipelineId: String?,
        startListening: Boolean?,
        launchTrigger: AssistTrigger,
    ) {
        this.hasPermission = hasPermission
        wakeWordPhrase = (launchTrigger as? AssistTrigger.WakeWord)?.phrase
        sessionTrigger = launchTrigger
        serverId?.let {
            filteredServerId = serverId
            selectedServerId = serverId
        }
        startListening?.let { recorderAutoStart = it }

        viewModelScope.launch { setUpSession(pipelineId) }
    }

    private suspend fun setUpSession(pipelineId: String?) {
        if (!serverManager.isRegistered()) {
            blockWith(app.getString(commonR.string.not_registered))
            return
        }

        startProactiveRecording(pipelineId)
        setPipelineIfSupported(pipelineId)

        loadPipelines()
        userCanManagePipelines = serverManager.getServer()?.user?.isAdmin == true
    }

    /** Sets the pipeline asked by the launch, or blocks Assist when the server does not support it. */
    private suspend fun setPipelineIfSupported(pipelineId: String?) {
        val supported = checkSupport()
        if (supported != true) stopRecording()
        when (supported) {
            null -> blockWith(app.getString(commonR.string.assist_connnect))

            false -> blockWith(
                app.getString(
                    commonR.string.no_assist_support,
                    "2023.5",
                    app.getString(commonR.string.no_assist_support_assist_pipeline),
                ),
            )

            true -> setPipeline(resolvePipelineId(pipelineId), trigger = sessionTrigger)
        }
    }

    /** Blocks input and replaces the conversation with [message], when Assist cannot be used. */
    private fun blockWith(message: String) {
        inputMode = AssistInputMode.BLOCKED
        _conversation.clear()
        _conversation.add(AssistMessage(message, isInput = false))
    }

    /**
     * Starts recording before the pipeline is known when the last used one supports it, to prevent
     * missing voice input while doing network checks.
     */
    private suspend fun startProactiveRecording(pipelineId: String?) {
        if (
            pipelineId == PIPELINE_LAST_USED &&
            recorderAutoStart &&
            hasPermission &&
            hasMicrophone &&
            serverManager.getServer(selectedServerId) != null &&
            serverManager.integrationRepository(selectedServerId).getLastUsedPipelineSttSupport()
        ) {
            pendingWakeWordConfirmation = wakeWordPhrase != null
            onMicrophoneInput(proactive = true, trigger = sessionTrigger)
        }
    }

    /** Resolves the pipeline asked by a launch to the ID of a pipeline, `null` for the preferred one. */
    private suspend fun resolvePipelineId(pipelineId: String?): String? = when {
        pipelineId == PIPELINE_LAST_USED -> serverManager.integrationRepository(
            selectedServerId,
        ).getLastUsedPipelineId()

        pipelineId == PIPELINE_PREFERRED -> null
        pipelineId?.isNotBlank() == true -> pipelineId
        else -> null
    }

    /**
     * Update the state of the Assist dialog for a new 'assistant triggered' action
     * @param intent the updated intent
     * @param lockedMatches whether the locked state changed and contents should be cleared
     * @param launchTrigger what triggered the new action, resolved by the activity the same way as
     * the initial launch so a reused session keeps its real trigger (e.g. a wake word)
     */
    fun onNewIntent(intent: Intent, lockedMatches: Boolean, launchTrigger: AssistTrigger) {
        val broughtToFront = intent.flags and Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT != 0
        if (broughtToFront || launchTrigger != AssistTrigger.ScreenUi) {
            if (!lockedMatches && inputMode != AssistInputMode.BLOCKED) {
                _conversation.clear()
                _conversation.add(startMessage)
            }
            if (inputMode == AssistInputMode.VOICE_ACTIVE || inputMode == AssistInputMode.VOICE_INACTIVE) {
                sessionTrigger = launchTrigger
                onMicrophoneInput(trigger = sessionTrigger)
            }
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
     * TTS audio is not currently playing, and the last conversation message is neither a
     * placeholder nor still streaming (assistant finished processing).
     *
     * Disabled for non wake word sessions to avoid auto-closing the dialog while the user
     * is interacting with hands.
     */
    private fun restartInactivityTimer() {
        inactivityTimerJob?.cancel()
        // Reading a link is not inactivity: Assist is still there when the user returns
        if (sessionTrigger !is AssistTrigger.WakeWord || isAwayForLink) return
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
            return !(lastMessage == null || lastMessage.isPlaceholder || lastMessage.isStreaming)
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
                    onMicrophoneInput(proactive = null, trigger = trigger)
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
        // Nothing will fill what a previous run still going was about to answer
        _conversation.removeAll { it.isPlaceholder }
        finishStreaming()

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
                    finishStreaming()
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

                is AssistEvent.MessageChunk -> onResponseChunk(event.chunk, placeholder = haMessage)

                is AssistEvent.PipelineStarted -> { /* handled below */ }

                is AssistEvent.PipelineEnded -> {
                    finishStreaming()
                    restartInactivityTimer()
                }

                is AssistEvent.PlaybackFinished -> restartInactivityTimer()

                is AssistEvent.ContinueConversation -> {
                    if (!isAwayForLink) onMicrophoneInput(trigger = AssistTrigger.ContinueConversation)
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

    /** Adds a streamed [chunk] to the response, which replaces its [placeholder] on the first one. */
    private fun onResponseChunk(chunk: String, placeholder: AssistMessage) {
        val lastMessage = _conversation.last()
        _conversation[_conversation.lastIndex] = if (lastMessage == placeholder) {
            lastMessage.copy(message = chunk, isStreaming = true)
        } else {
            lastMessage.copy(message = lastMessage.message + chunk, isStreaming = true)
        }
    }

    /** Marks the response that was being streamed as received completely. */
    private fun finishStreaming() {
        val index = _conversation.indexOfLast { it.isStreaming }
        if (index >= 0) _conversation[index] = _conversation[index].copy(isStreaming = false)
    }

    private fun detectWakeWord() {
        wakeWordJob?.cancel()
        wakeWordJob = viewModelScope.launch {
            audioStrategy.wakeWordDetected.collect { detectedPhrase ->
                // Ignored while there is nothing to listen with: loading, blocked or text-only
                if (inputMode == AssistInputMode.VOICE_INACTIVE || inputMode == AssistInputMode.TEXT) {
                    wakeWordPhrase = detectedPhrase
                    onMicrophoneInput(trigger = AssistTrigger.WakeWord(detectedPhrase))
                }
            }
        }
    }

    /** The wake word detection only checks the permission when it starts, so a new grant restarts it. */
    private fun updatePermission(granted: Boolean) {
        val isNewGrant = granted && !hasPermission
        hasPermission = granted
        if (isNewGrant) detectWakeWord()
    }

    fun setPermissionInfo(hasPermission: Boolean, callback: () -> Unit) {
        updatePermission(hasPermission)
        requestPermission = callback
    }

    fun onPermissionResult(granted: Boolean) {
        updatePermission(granted)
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

    fun onPause() {
        requestPermission = null
        inactivityTimerJob?.cancel()
        stopRecording()
    }

    /**
     * Stops listening and speaking while the user is away to open a link, so the background wake word
     * listener can listen instead. The conversation stays for when they return.
     */
    fun onLeaveForLink() {
        isAwayForLink = true
        onPause()
        stopPlayback()
        wakeWordJob?.cancel()
        wakeWordListeningUseCase.resumeListening()
    }

    /** Listens for the wake word in Assist again if the user returns from a link, otherwise does nothing. */
    fun onReturnFromLink() {
        if (!isAwayForLink) return
        isAwayForLink = false
        detectWakeWord()
        restartInactivityTimer()
    }

    fun onDestroy() {
        requestPermission = null
        inactivityTimerJob?.cancel()
        stopRecording()
        stopPlayback()
        wakeWordListeningUseCase.resumeListening()
    }
}

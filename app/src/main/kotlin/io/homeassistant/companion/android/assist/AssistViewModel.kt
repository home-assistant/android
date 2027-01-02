package io.homeassistant.companion.android.assist

import android.app.Application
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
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

    /** A wake word was recorded on this device, whatever it declares about its microphone. */
    private var heardWakeWord = false
    private var inactivityTimerJob: Job? = null

    /** Setup of the session, or of the one that replaced it. */
    private var setupJob: Job? = null

    /** Change of pipeline asked from the screen, which only applies to the current session. */
    private var changePipelineJob: Job? = null

    /** Listens for the wake word while the screen is visible. */
    private var wakeWordJob: Job? = null

    /** Resumes the background listener once the listener of a hidden screen has stopped. */
    private var resumeBackgroundListenerJob: Job? = null

    /** Whether a response is being streamed: its last message is not complete yet. */
    private var isResponseStreaming = false

    /** Whether the screen is hidden: the conversation is kept, but the microphone must not open on its own. */
    private var isHidden = false

    /**
     * Sets up the session from what launched Assist: its server, pipeline and input. Does nothing
     * when there is already one, e.g. when the activity is recreated.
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
        if (setupJob != null) return
        this.hasPermission = hasPermission
        startSession(serverId, pipelineId, startListening, launchTrigger)
    }

    /** Sets up a session for what a launch asks, interrupting the setup that is still running. */
    private fun startSession(
        serverId: Int?,
        pipelineId: String?,
        startListening: Boolean?,
        launchTrigger: AssistTrigger,
    ) {
        // Whatever the replaced session was recording or selecting is not for this one
        changePipelineJob?.cancel()
        stopRecording(sendRecorded = false)
        if (launchTrigger is AssistTrigger.WakeWord) heardWakeWord = true
        wakeWordPhrase = (launchTrigger as? AssistTrigger.WakeWord)?.phrase
        sessionTrigger = launchTrigger
        filteredServerId = serverId
        selectedServerId = serverId ?: ServerManager.SERVER_ID_ACTIVE
        recorderAutoStart = startListening ?: true
        // A new launch may ask for the permission again, like when Assist is opened
        requestSilently = true

        val previousSetup = setupJob
        // Only a wake word that opens the screen waits for its confirmation, it is already visible afterwards
        val awaitConfirmation = previousSetup == null && launchTrigger is AssistTrigger.WakeWord
        setupJob = viewModelScope.launch {
            // Its server may not answer, and the new session must not wait for it
            previousSetup?.cancelAndJoin()
            setUpSession(pipelineId, awaitConfirmation)
        }
    }

    private suspend fun setUpSession(pipelineId: String?, awaitConfirmation: Boolean) {
        if (!serverManager.isRegistered()) {
            blockWith(app.getString(commonR.string.not_registered))
            return
        }

        bindToActiveServer()
        startProactiveRecording(pipelineId, awaitConfirmation)
        setPipelineIfSupported(pipelineId)
        if (inputMode != AssistInputMode.VOICE_ACTIVE && inputMode != AssistInputMode.VOICE_INACTIVE) {
            // The setup ended blocked or without voice input: stop the recording started before the
            // checks, and do not wait for a wake word confirmation that will not come
            stopRecording()
            abandonWakeWordLaunch()
        }

        userCanManagePipelines = serverManager.getServer()?.user?.isAdmin == true
        loadPipelines()
    }

    /**
     * Replaces [ServerManager.SERVER_ID_ACTIVE] with the server it currently stands for: the session
     * can outlive a change of the active server, which does not know its pipeline and conversation.
     */
    private suspend fun bindToActiveServer() {
        if (selectedServerId != ServerManager.SERVER_ID_ACTIVE) return
        val activeServerId = serverManager.getServer()?.id ?: return
        selectedServerId = activeServerId
        if (filteredServerId == ServerManager.SERVER_ID_ACTIVE) filteredServerId = activeServerId
    }

    /** Sets the pipeline asked by the launch, or blocks Assist when the server does not support it. */
    private suspend fun setPipelineIfSupported(pipelineId: String?) {
        when (checkSupport()) {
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
     * missing voice input while doing network checks. With [awaitConfirmation], the screen is not shown
     * until the server confirms the wake word.
     */
    private suspend fun startProactiveRecording(pipelineId: String?, awaitConfirmation: Boolean) {
        val asksToListen = pipelineId == PIPELINE_LAST_USED && recorderAutoStart
        val canListen = hasPermission && canRecord()
        if (asksToListen && canListen && lastUsedPipelineSupportsStt()) {
            // The checks above suspend, the screen can be hidden by now
            if (!isHidden) {
                pendingWakeWordConfirmation = awaitConfirmation
                onMicrophoneInput(proactive = true, trigger = sessionTrigger)
            }
        }
    }

    private suspend fun lastUsedPipelineSupportsStt(): Boolean = serverManager.getServer(selectedServerId) != null &&
        serverManager.integrationRepository(selectedServerId).getLastUsedPipelineSttSupport()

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
     * Update the state of the Assist dialog for a new launch while it already exists.
     *
     * The wake word and the system assistant continue the session. A launch from the screen
     * (shortcut, frontend) asks for its own [serverId], [pipelineId] and [startListening], which
     * replace the session. A session that could not be set up has nothing to continue, and is
     * replaced as well.
     *
     * @param clearConversation whether the conversation must be cleared, e.g. the locked state changed
     * @param launchTrigger what triggered the new action, resolved by the activity the same way as
     * the initial launch so a reused session keeps its real trigger (e.g. a wake word)
     */
    fun onNewIntent(
        clearConversation: Boolean,
        serverId: Int?,
        pipelineId: String?,
        startListening: Boolean?,
        launchTrigger: AssistTrigger,
    ) {
        // A hidden screen gets the new intent before it is resumed
        val wasHidden = isHidden
        isHidden = false
        if (launchTrigger == AssistTrigger.ScreenUi || inputMode == AssistInputMode.BLOCKED) {
            replaceSession(serverId, pipelineId, startListening, launchTrigger)
            return
        }
        // The conversation kept by the server must not cross the lock screen either
        if (clearConversation && inputMode != null) resetConversation()
        continueSession(launchTrigger, awaitConfirmation = wasHidden)
    }

    /**
     * Listens in the current session for a hands-free [trigger], if its pipeline supports voice. With
     * [awaitConfirmation], the screen is not shown until the server confirms the wake word.
     */
    private fun continueSession(trigger: AssistTrigger, awaitConfirmation: Boolean = false) {
        if (trigger is AssistTrigger.WakeWord) heardWakeWord = true
        if (inputMode == null) {
            // Still setting up: the setup listens for this trigger once the pipeline is ready
            sessionTrigger = trigger
            wakeWordPhrase = (trigger as? AssistTrigger.WakeWord)?.phrase
            recorderAutoStart = true
            return
        }
        // The wake word and the system assistant ask to listen, even if the keyboard was used last.
        // Without the permission nothing can listen, so the keyboard is kept.
        val canListen = when (inputMode) {
            AssistInputMode.TEXT -> true
            // A microphone may be known by now: one was connected, or the wake word was heard
            AssistInputMode.TEXT_ONLY -> canRecord() && selectedPipeline?.sttEngine != null
            else -> false
        }
        if (canListen && hasPermission) inputMode = AssistInputMode.VOICE_INACTIVE
        if (inputMode == AssistInputMode.VOICE_ACTIVE || inputMode == AssistInputMode.VOICE_INACTIVE) {
            sessionTrigger = trigger
            if (trigger is AssistTrigger.WakeWord && inputMode == AssistInputMode.VOICE_INACTIVE) {
                wakeWordPhrase = trigger.phrase
                pendingWakeWordConfirmation = awaitConfirmation && hasPermission
            }
            onMicrophoneInput(trigger = trigger)
        }
    }

    private fun canRecord(): Boolean = hasMicrophone || heardWakeWord

    /** Listens after the screen itself heard the wake word, unless it is already listening. */
    private fun onWakeWordDetected(phrase: String) {
        val trigger = AssistTrigger.WakeWord(phrase)
        when (inputMode) {
            AssistInputMode.VOICE_ACTIVE -> Unit

            // Nothing to continue, try to set it up again
            AssistInputMode.BLOCKED -> replaceSession(
                serverId = filteredServerId,
                pipelineId = PIPELINE_LAST_USED,
                startListening = true,
                launchTrigger = trigger,
            )

            else -> continueSession(trigger)
        }
    }

    /** Starts over with the server, pipeline and input of a new launch, as if Assist was just opened. */
    private fun replaceSession(
        serverId: Int?,
        pipelineId: String?,
        startListening: Boolean?,
        launchTrigger: AssistTrigger,
    ) {
        stopPlayback()
        abandonWakeWordLaunch()
        inputMode = null
        selectedPipeline = null
        currentPipeline = null
        resetConversation()
        _pipelines.clear()
        allPipelines.clear()
        startSession(serverId, pipelineId, startListening, launchTrigger)
    }

    /** Starts a new conversation, on the screen and with the server. A response still running is dropped. */
    private fun resetConversation() {
        _conversation.clear()
        _conversation.add(startMessage)
        clearPipelineData()
        isResponseStreaming = false
    }

    /**
     * Nothing will confirm or use the wake word of a launch that ends up not listening: the screen
     * must not wait for it, and a later request must not send it.
     */
    private fun abandonWakeWordLaunch() {
        pendingWakeWordConfirmation = false
        wakeWordPhrase = null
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
            if (!shouldRun || isPlayingAudio || isResponseStreaming) return false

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
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            Timber.e(e, "Failed to check support")
            false
        }
    }

    /** Loads the pipelines of the servers of the session, as part of its setup. */
    private suspend fun loadPipelines() = coroutineScope {
        val serverIds = filteredServerId?.let { listOf(it) } ?: serverManager.servers().map { it.id }
        serverIds.forEach { serverId ->
            launch {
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

    /** Continues with the pipeline [id] of the server [serverId], in a new conversation. */
    fun changePipeline(serverId: Int, id: String) {
        if (serverId == selectedServerId && id == selectedPipeline?.id) return

        stopRecording(sendRecorded = false)
        stopPlayback()

        selectedServerId = serverId
        changePipelineJob?.cancel()
        changePipelineJob = viewModelScope.launch { setPipeline(id, trigger = AssistTrigger.ScreenUi) }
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

            resetConversation()
            if (canRecord() && it.sttEngine != null) {
                if (recorderAutoStart && (hasPermission || requestSilently)) {
                    inputMode = AssistInputMode.VOICE_INACTIVE
                    if (isHidden) {
                        // The pipeline finished loading after the screen was hidden
                        abandonWakeWordLaunch()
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
                    // The error must be visible, even if the setup is still running
                    pendingWakeWordConfirmation = false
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
        isResponseStreaming = false
        // Nothing will fill what a previous run still going was about to answer
        _conversation.removeAll { it.isPlaceholder }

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
                    isResponseStreaming = false
                    restartInactivityTimer()
                }

                is AssistEvent.MessageChunk -> onResponseChunk(event.chunk, placeholder = haMessage)

                is AssistEvent.PipelineStarted -> { /* handled below */ }

                is AssistEvent.PipelineEnded -> {
                    isResponseStreaming = false
                    restartInactivityTimer()
                }

                is AssistEvent.PlaybackFinished -> restartInactivityTimer()

                is AssistEvent.ContinueConversation -> if (!isHidden) {
                    onMicrophoneInput(trigger = AssistTrigger.ContinueConversation)
                }
                is AssistEvent.Dismiss -> onDismissed()
            }
            if (!shouldFinish && pendingWakeWordConfirmation) {
                // Any event confirms this is not a duplicate wake-up, so the UI can be shown.
                // Skipped when finishing to avoid a brief UI flash before dismissal.
                pendingWakeWordConfirmation = false
            }
        }
    }

    /** A hidden screen is not in the way: it stays open to keep its conversation, without the dismissed run. */
    private fun onDismissed() {
        if (isHidden) {
            // A placeholder left at the end would prevent the inactivity timer from running
            _conversation.removeAll { it.isPlaceholder }
        } else {
            shouldFinish = true
        }
    }

    /** Adds a streamed [chunk] to the response, which replaces its [placeholder] on the first one. */
    private fun onResponseChunk(chunk: String, placeholder: AssistMessage) {
        isResponseStreaming = true
        val lastMessage = _conversation.last()
        _conversation[_conversation.lastIndex] = if (lastMessage == placeholder) {
            lastMessage.copy(message = chunk)
        } else {
            lastMessage.copy(message = lastMessage.message + chunk)
        }
    }

    private fun detectWakeWord() {
        wakeWordJob?.cancel()
        wakeWordJob = viewModelScope.launch { audioStrategy.wakeWordDetected.collect(::onWakeWordDetected) }
    }

    /** The wake word detection only checks the permission when it starts, so a new grant restarts it. */
    override fun updatePermission(granted: Boolean) {
        val isNewGrant = granted && !hasPermission
        super.updatePermission(granted)
        if (isNewGrant && !isHidden) detectWakeWord()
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

    /**
     * Listens for the wake word again, now that the screen is visible.
     */
    fun onStart() {
        // The listener of this screen takes over again
        resumeBackgroundListenerJob?.cancel()
        if (wakeWordJob?.isActive != true) detectWakeWord()
    }

    /** The user is back on the screen. Not done in [onStart], which comes before a new intent. */
    fun onResume() {
        isHidden = false
        restartInactivityTimer()
    }

    /**
     * Stops listening while the screen is hidden. The conversation and a running pipeline are kept,
     * so they are still there when the screen is shown again.
     */
    fun onStop() {
        isHidden = true
        // Only a new launch waits for a confirmation, not the user coming back
        pendingWakeWordConfirmation = false
        val screenListenerJob = wakeWordJob?.apply { cancel() }
        // Both can have started again between the screen being paused and stopped
        inactivityTimerJob?.cancel()
        // onPause already stopped the recording and may still be sending its audio: stop again only
        // if a follow-up question restarted it since
        if (inputMode == AssistInputMode.VOICE_ACTIVE) stopRecording()
        // The background listener stops itself when it opens Assist. It is resumed once the listener
        // of this screen has stopped, which may not have started, e.g. hidden right after it was opened.
        resumeBackgroundListenerJob = viewModelScope.launch {
            screenListenerJob?.join()
            wakeWordListeningUseCase.resumeListening()
        }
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
        wakeWordListeningUseCase.resumeListening()
    }
}

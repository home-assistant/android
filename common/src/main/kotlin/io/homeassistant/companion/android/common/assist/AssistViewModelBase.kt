package io.homeassistant.companion.android.common.assist

import android.annotation.SuppressLint
import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.annotation.VisibleForTesting
import androidx.annotation.VisibleForTesting.Companion.PROTECTED
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineError
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEventType
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineIntentEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineIntentProgress
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunStart
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineSttEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineTtsEnd
import io.homeassistant.companion.android.common.util.AudioUrlPlayer
import io.homeassistant.companion.android.common.util.PlaybackState
import io.homeassistant.companion.android.common.util.VOICE_SAMPLE_RATE
import io.homeassistant.companion.android.common.util.toAudioBytes
import io.homeassistant.companion.android.util.UrlUtil
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import timber.log.Timber

sealed interface AssistEvent {
    sealed class Message(val message: String) : AssistEvent {
        class Input(message: String) : Message(message)
        class Output(message: String) : Message(message)
        class Error(message: String) : Message(message)
    }

    class MessageChunk(val chunk: String) : AssistEvent
    data object ContinueConversation : AssistEvent

    /** Signals that the pipeline has started processing and the UI can be shown */
    data object PipelineStarted : AssistEvent
    data object PipelineEnded : AssistEvent

    /** Signals that the Assist UI should be dismissed without showing an error */
    data object Dismiss : AssistEvent

    /** Signals that TTS audio playback has finished */
    data object PlaybackFinished : AssistEvent
}

/**
 * Upper bound for the audio sent in a single binary frame (1s at [VOICE_SAMPLE_RATE], 16-bit mono).
 * Queued chunks are batched into one frame up to this size so a slow send never has to be
 * repeated once per 10ms chunk.
 */
@VisibleForTesting
internal const val MAX_AUDIO_FRAME_BYTES = VOICE_SAMPLE_RATE * 2

/** Input devices that can record a voice, unlike e.g. an HDMI input or a TV tuner. */
// The constants are only compared, older devices never report the newer types
@SuppressLint("InlinedApi")
private val MICROPHONE_DEVICE_TYPES = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_MIC,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
)

abstract class AssistViewModelBase(
    protected val serverManager: ServerManager,
    protected val audioStrategy: AssistAudioStrategy,
    private val audioUrlPlayer: AudioUrlPlayer,
    application: Application,
    private val audioDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : AndroidViewModel(application) {

    companion object {
        const val PIPELINE_PREFERRED = "preferred"
        const val PIPELINE_LAST_USED = "last_used"
    }

    enum class AssistInputMode {
        TEXT,
        TEXT_ONLY,
        VOICE_INACTIVE,
        VOICE_ACTIVE,
        BLOCKED,
    }

    protected val app = application

    protected var selectedServerId = ServerManager.SERVER_ID_ACTIVE

    protected var recorderProactive = false

    /**
     * Consumer job forwarding buffered audio to the server. It completes once [producerJob]
     * has finished and every buffered chunk has been sent, so joining it ensures all recorded
     * audio reached the server.
     */
    private var recorderJob: Job? = null

    /**
     * Producer job collecting audio data from [AssistAudioStrategy.audioData] into a channel.
     * Cancelled separately from [recorderJob] to stop collecting while still allowing the
     * consumer to drain buffered data.
     */
    private var producerJob: Job? = null

    /**
     * Signals when the server is ready to receive audio data. Completed with the
     * binary handler ID when [handleSttStart] is called. The consumer coroutine
     * awaits this before forwarding buffered audio to the server.
     */
    private var sttReady: CompletableDeferred<Int>? = null

    /** Sends what is left of a stopped recording, until a new run replaces the one it belongs to. */
    private var finalizeJob: Job? = null

    /**
     * Whether the device can record a voice. Some devices, like TVs, do not declare
     * [PackageManager.FEATURE_MICROPHONE] while they have a microphone, or get one plugged in later.
     */
    protected val hasMicrophone: Boolean
        get() = app.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) ||
            app.getSystemService(AudioManager::class.java)
                ?.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .orEmpty()
                .any { it.type in MICROPHONE_DEVICE_TYPES }
    protected var hasPermission = false

    @VisibleForTesting
    var binaryHandlerId: Int? = null
    private var conversationId: String? = null
    private var continueConversation = AtomicBoolean(false)

    suspend fun isRegistered(): Boolean = serverManager.isRegistered()

    /** Updates whether the microphone permission is granted, e.g. after it changed in the settings. */
    open fun updatePermission(granted: Boolean) {
        hasPermission = granted
    }

    abstract fun getInput(): AssistInputMode?
    abstract fun setInput(inputMode: AssistInputMode)

    /** The latest pipeline run, collecting its events until it ends. */
    private var pipelineRun: Job? = null

    protected fun clearPipelineData() {
        pipelineRun?.cancel()
        binaryHandlerId = null
        conversationId = null
        currentPathBeingPlayed = null
    }

    private var currentPlayAudioJob: Job? = null

    private var currentPathBeingPlayed: String? = null

    /**
     * Timeout advertised by the server for the current pipeline run, used for TTS playback. With
     * streaming TTS the media request stays open until the conversation agent has answered.
     * Null when the server did not advertise one, in which case the player default applies.
     */
    private var pipelineTimeout: Duration? = null

    /** Whether TTS audio is currently being played back. Updated by playback handlers. */
    protected var isPlayingAudio = false

    /**
     * Runs a pipeline in the current conversation. A previous run that is still going is cancelled,
     * along with what is left to send of its recording.
     *
     * @param text input to run an intent pipeline with, or `null` to run a STT pipeline (check if
     * STT is supported _before_ calling this function)
     * @param pipeline information about the pipeline, or `null` to use the server's default
     * @param onEvent callback for events that should be use to update the UI
     */
    protected fun runAssistPipelineInternal(
        text: String?,
        pipeline: AssistPipelineResponse?,
        wakeWordPhrase: String? = null,
        onEvent: (AssistEvent) -> Unit,
    ) {
        val isVoice = text == null
        cancelPreviousRun(isVoice)
        // Not ahead of the pipeline anymore
        recorderProactive = false
        pipelineRun = viewModelScope.launch {
            val flow = try {
                if (isVoice) {
                    serverManager.webSocketRepository(selectedServerId).runAssistPipelineForVoice(
                        sampleRate = VOICE_SAMPLE_RATE,
                        outputTts = pipeline?.ttsEngine?.isNotBlank() == true,
                        pipelineId = pipeline?.id,
                        conversationId = conversationId,
                        wakeWordPhrase = wakeWordPhrase,
                    )
                } else {
                    serverManager.integrationRepository(selectedServerId).getAssistResponse(
                        text = text,
                        pipelineId = pipeline?.id,
                        conversationId = conversationId,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to start assist pipeline")
                null
            }

            flow?.collect { event ->
                when (event.type) {
                    AssistPipelineEventType.RUN_START -> {
                        handleRunStart(
                            event.data as? AssistPipelineRunStart,
                            isVoice,
                            onEvent,
                        )
                        onEvent(AssistEvent.PipelineStarted)
                    }

                    AssistPipelineEventType.STT_START -> handleSttStart()
                    AssistPipelineEventType.STT_END -> handleSttEnd(event.data as? AssistPipelineSttEnd, onEvent)
                    AssistPipelineEventType.INTENT_PROGRESS -> handleIntentProgress(
                        event.data as? AssistPipelineIntentProgress,
                        onEvent,
                    )

                    AssistPipelineEventType.INTENT_END -> handleIntentEnd(
                        event.data as? AssistPipelineIntentEnd,
                        onEvent,
                    )

                    AssistPipelineEventType.TTS_END -> handleTtsEnd(
                        event.data as? AssistPipelineTtsEnd,
                        isVoice,
                        onEvent,
                    )

                    AssistPipelineEventType.RUN_END -> {
                        stopRecording(sendRecorded = false)
                        cancel()
                        onEvent(AssistEvent.PipelineEnded)
                    }

                    AssistPipelineEventType.ERROR -> if (handleError(event.data as? AssistPipelineError, onEvent)) {
                        cancel()
                    }

                    else -> {
                        /*No op*/
                    }
                }
            }
            // A run that ended cancelled this job, so getting here means the pipeline could not be
            // started, or its connection was lost before it ended
            ensureActive()
            stopRecording(sendRecorded = false)
            onEvent(AssistEvent.Message.Output(app.getString(R.string.assist_error)))
        }
    }

    private fun cancelPreviousRun(isNewRunVoice: Boolean) {
        pipelineRun?.cancel()
        // For voice, setupRecorder already replaced the previous recording with the one of the new run
        if (!isNewRunVoice) clearRecorderState()
    }

    private fun handleRunStart(data: AssistPipelineRunStart?, isVoice: Boolean, onEvent: (AssistEvent) -> Unit) {
        data?.conversationId?.let { conversationId = it }
        if (!isVoice) return

        pipelineTimeout = data.mediaTimeout()

        data?.ttsOutput?.let { ttsOutput ->
            val audioPath = ttsOutput.url
            val shouldPlay = currentPathBeingPlayed != audioPath || currentPlayAudioJob?.isActive != true
            if (audioPath.isNotBlank() && shouldPlay) {
                currentPathBeingPlayed = audioPath
                stopPlayback()
                currentPlayAudioJob = viewModelScope.launch {
                    val finalState = try {
                        // Not collecting anymore once played releases the player and its audio focus
                        playAudio(audioPath, pipelineTimeout)
                            .onEach { state -> if (state == PlaybackState.PLAYING) isPlayingAudio = true }
                            .firstOrNull { state -> state == PlaybackState.STOP_PLAYING }
                    } finally {
                        isPlayingAudio = false
                    }
                    if (finalState == null) return@launch
                    onEvent(AssistEvent.PlaybackFinished)
                    notifyContinueConversationIfNeeded(onEvent)
                }
            }
        }

        binaryHandlerId = data?.runnerData?.sttBinaryHandlerId
    }

    private fun handleSttStart() {
        binaryHandlerId?.let { id ->
            sttReady?.complete(id)
        }
    }

    private fun handleSttEnd(data: AssistPipelineSttEnd?, onEvent: (AssistEvent) -> Unit) {
        // The server has finished transcribing: anything still queued is useless to it
        stopRecording(sendRecorded = false)
        data?.sttOutput?.text?.let { text ->
            onEvent(AssistEvent.Message.Input(text))
        }
    }

    private fun handleIntentProgress(data: AssistPipelineIntentProgress?, onEvent: (AssistEvent) -> Unit) {
        data?.chatLogDelta?.content?.let { delta ->
            onEvent(AssistEvent.MessageChunk(delta))
        }
    }

    private fun handleIntentEnd(data: AssistPipelineIntentEnd?, onEvent: (AssistEvent) -> Unit) {
        val intentOutput = data?.intentOutput ?: return
        conversationId = intentOutput.conversationId
        continueConversation.set(intentOutput.continueConversation)
        intentOutput.response.speech?.plain?.get("speech")?.let { speech ->
            onEvent(AssistEvent.Message.Output(speech))
        }
    }

    /*
     * Handles TTS_END events for backward compatibility with servers that don't support
     * streaming TTS in RUN_START. If [currentPathBeingPlayed] is set, audio is already
     * playing from RUN_START and this handler is skipped.
     */
    private fun handleTtsEnd(data: AssistPipelineTtsEnd?, isVoice: Boolean, onEvent: (AssistEvent) -> Unit) {
        if (!isVoice || currentPathBeingPlayed != null) return

        currentPlayAudioJob = viewModelScope.launch {
            val audioPath = data?.ttsOutput?.url
            if (!audioPath.isNullOrBlank()) {
                isPlayingAudio = true
                try {
                    playAudio(audioPath, pipelineTimeout).first { state -> state == PlaybackState.STOP_PLAYING }
                } finally {
                    isPlayingAudio = false
                }
                onEvent(AssistEvent.PlaybackFinished)
            }
            notifyContinueConversationIfNeeded(onEvent)
        }
    }

    /**
     * Return true if we need to cancel the job
     */
    private fun handleError(data: AssistPipelineError?, onEvent: (AssistEvent) -> Unit): Boolean {
        if (data?.isDuplicatedWakeWord == true) {
            Timber.d("Duplicate wake-up detected, dismissing Assist")
            onEvent(AssistEvent.Dismiss)
            stopRecording(sendRecorded = false)
            return true
        }
        val errorMessage = data?.message ?: return false
        onEvent(AssistEvent.Message.Error(errorMessage))
        stopRecording(sendRecorded = false)
        return true
    }

    /**
     * Sets up audio recording and buffering for voice input.
     *
     * Must be called before [runAssistPipelineInternal] for voice pipelines.
     * Audio data is buffered until the server is ready to receive, then all
     * buffered and subsequent audio is forwarded.
     *
     * Collects from [audioStrategy]'s [AssistAudioStrategy.audioData] flow, converts
     * each [ShortArray] chunk to bytes via [toAudioBytes], and sends them to the server.
     * Chunks queued while a send is in progress are batched into the next frame, so
     * throughput adapts to the connection instead of paying one round trip per chunk.
     *
     * @param onError called on the main thread when capturing or sending audio fails. A recording
     * that was stopped or replaced by a new one no longer reports its errors.
     * @param beforeRecording runs before audio capture starts. Stopping the recording cancels it.
     */
    @VisibleForTesting(otherwise = PROTECTED)
    fun setupRecorder(onError: (Throwable) -> Unit, beforeRecording: suspend () -> Unit = {}) {
        Timber.d("Setting up recorder")
        clearRecorderState()
        val sttReadyDeferred = CompletableDeferred<Int>()
        sttReady = sttReadyDeferred
        val serverId = selectedServerId
        val audioChannel = Channel<ByteArray>(Channel.UNLIMITED)
        val reportError: (Throwable) -> Unit = { error ->
            // Ignored once this recording was stopped or replaced by a new one
            viewModelScope.launch { if (sttReady === sttReadyDeferred) onError(error) }
        }

        producerJob = viewModelScope.launch(audioDispatcher) {
            beforeRecording()
            audioStrategy.audioData.catch {
                Timber.e(it, "Error collecting audio data")
                reportError(it)
            }.collect { samples ->
                audioChannel.send(samples.toAudioBytes())
            }
        }.apply {
            invokeOnCompletion {
                audioChannel.close()
            }
        }

        // Consumer: wait for STT to be ready, then forward all buffered and new data
        recorderJob = viewModelScope.launch(audioDispatcher) {
            val handlerId = sttReadyDeferred.await()
            try {
                for (data in audioChannel) {
                    serverManager.webSocketRepository(serverId).sendVoiceData(handlerId, audioChannel.drainInto(data))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Error sending audio data to server")
                reportError(e)
            }
        }
    }

    /**
     * Returns [first] followed by every chunk already queued in this channel, concatenated into
     * one frame of at most [MAX_AUDIO_FRAME_BYTES]. Never suspends.
     */
    private fun ReceiveChannel<ByteArray>.drainInto(first: ByteArray): ByteArray {
        val pending = mutableListOf(first)
        var size = first.size
        while (size < MAX_AUDIO_FRAME_BYTES) {
            val next = tryReceive().getOrNull() ?: break
            pending += next
            size += next.size
        }
        if (pending.size == 1) return first

        val frame = ByteArray(size)
        var offset = 0
        for (chunk in pending) {
            chunk.copyInto(frame, offset)
            offset += chunk.size
        }
        return frame
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun playAudio(path: String, timeout: Duration?): Flow<PlaybackState> {
        return serverManager.connectionStateProvider(selectedServerId).urlFlow().flatMapLatest { urlState ->
            val baseUrl = if (urlState is UrlState.HasUrl) {
                urlState.url
            } else {
                null
            }
            UrlUtil.handle(baseUrl, path)?.let {
                audioUrlPlayer.playAudio(it.toString(), timeout = timeout)
            } ?: emptyFlow()
        }
    }

    /**
     * Timeout advertised by the server for this pipeline run. `run-start` exposes it in seconds
     * in `runner_data.timeout`; the whole pipeline, including the conversation agent, is expected
     * to complete within it.
     */
    private fun AssistPipelineRunStart?.mediaTimeout(): Duration? {
        return this?.runnerData?.timeout?.takeIf { it.isFinite() && it.isPositive() }
    }

    protected fun stopRecording(sendRecorded: Boolean = true) {
        stopAudioCapture()

        // A run that is still starting gives the handler later, what was recorded is kept until then
        val isRunStarting = sttReady != null && pipelineRun?.isActive == true
        if (sendRecorded && (binaryHandlerId != null || isRunStarting)) finalizeRecording() else clearRecorderState()

        updateInputModeAfterRecording()
    }

    private fun stopAudioCapture() {
        audioStrategy.abandonFocus()
        producerJob?.cancel()
        producerJob = null
    }

    /** Sends what is left of the current recording once the server is ready, then its end marker. */
    private fun finalizeRecording() {
        val knownHandlerId = binaryHandlerId
        val serverId = selectedServerId
        val recording = sttReady
        val sendingJob = recorderJob
        finalizeJob?.cancel()
        finalizeJob = viewModelScope.launch {
            sendingJob?.join()
            val handlerId = knownHandlerId ?: recording?.await() ?: return@launch
            try {
                serverManager.webSocketRepository(serverId).sendVoiceData(handlerId, byteArrayOf())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to finalize recording")
            }
            clearRecorderState()
        }
    }

    private fun clearRecorderState() {
        finalizeJob?.cancel()
        finalizeJob = null
        producerJob?.cancel()
        producerJob = null
        recorderJob?.cancel()
        recorderJob = null
        sttReady = null
        binaryHandlerId = null
    }

    private fun updateInputModeAfterRecording() {
        if (getInput() == AssistInputMode.VOICE_ACTIVE) {
            setInput(if (recorderProactive) AssistInputMode.BLOCKED else AssistInputMode.VOICE_INACTIVE)
        }
        recorderProactive = false
    }

    protected fun stopPlayback() {
        currentPlayAudioJob?.cancel()
    }

    /**
     * Checks if the conversation should continue and notifies the UI if so.
     * This is called after audio playback finishes to let the player complete before
     * recording a new entry from the user.
     */
    private fun notifyContinueConversationIfNeeded(onEvent: (AssistEvent) -> Unit) {
        if (continueConversation.getAndSet(false)) {
            onEvent(AssistEvent.ContinueConversation)
        }
    }
}

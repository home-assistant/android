package io.homeassistant.companion.android.assist.wakeword

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.RequiresPermission
import androidx.annotation.VisibleForTesting
import io.homeassistant.companion.android.common.util.VoiceAudioRecorder
import io.homeassistant.companion.android.common.util.VoiceRecordingException
import io.homeassistant.companion.android.microwakeword.MicroWakeWord
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Random
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Number of audio chunks to skip wake word processing after a detection (2s at 10ms/chunk). */
@VisibleForTesting
internal const val POST_DETECTION_COOLDOWN_CHUNKS = 200

/**
 * Warm-up of a new engine: 4s (400 chunks of 160 samples at 16kHz) of low background noise.
 * The microWakeWord feature generator needs 1 to 2s of background audio to prime its denoising
 * filter, so without it a wake word spoken right after the engine starts is often missed.
 */
@VisibleForTesting
internal const val WARM_UP_CHUNKS = 400

/** Samples per warm-up chunk: 10ms at 16kHz. */
@VisibleForTesting
internal const val WARM_UP_CHUNK_SAMPLES = 160

/** Standard deviation of the Gaussian noise, in 16-bit sample units (quiet, far below speech). */
private const val WARM_UP_NOISE_STDDEV = 25.0

/** Wait before recording again after a failure, to give a busy microphone the time to be released. */
@VisibleForTesting
internal val RECORDING_RETRY_DELAY = 1.seconds

/** Fixed seed so the warm-up noise is the same on every start (reproducible, testable). */
private const val WARM_UP_SEED = 42L

/** Why a [WakeWordListener] stopped. */
sealed interface WakeWordListenerStopReason {
    /** The detection was stopped, replaced by a new one, or its scope ended. */
    data object Stopped : WakeWordListenerStopReason

    /** The recording kept failing after one retry. */
    data object RecordingFailed : WakeWordListenerStopReason
}

/** A detection and the stop signal. */
private class Detection(val job: Job, val stopped: CompletableDeferred<Unit>)

/**
 * Listens for wake words using microWakeWord TFLite models.
 *
 * This class handles the complete lifecycle of wake word detection:
 * - Model loading
 * - Audio recording (delegated to [VoiceAudioRecorder])
 * - Wake word detection (via [MicroWakeWord] native engine)
 * - Resource cleanup
 *
 * Audio is obtained by collecting [VoiceAudioRecorder.audioData]. The recorder manages
 * its own [android.media.AudioRecord] lifecycle: collecting starts recording, and
 * cancelling the collection stops recording and releases the device.
 *
 * **Thread Safety:** This class is thread-safe. [start] and [stop] can be called from any thread.
 *
 * @param context Android context for loading assets
 * @param voiceAudioRecorder Provides the audio stream for wake word detection
 * @param onListenerReady Callback invoked when initialization completes and listening begins.
 *        Called on the background dispatcher passed to [start] (defaults to [Dispatchers.Default]).
 * @param onWakeWordDetected Callback invoked when a wake word is detected.
 *        Called on the background dispatcher passed to [start] (defaults to [Dispatchers.Default]).
 * @param onListenerStopped Callback invoked when the listener stops, with the reason why.
 *        Called on the dispatcher of the coroutine scope passed to [start].
 */
@SuppressLint("MissingPermission")
class WakeWordListener(
    context: Context,
    private val voiceAudioRecorder: VoiceAudioRecorder,
    private val onWakeWordDetected: (MicroWakeWordModelConfig) -> Unit,
    private val onListenerReady: (MicroWakeWordModelConfig) -> Unit = {},
    private val onListenerStopped: (WakeWordListenerStopReason) -> Unit = {},
    private val microWakeWordFactory: suspend (
        MicroWakeWordModelConfig,
    ) -> MicroWakeWord = { modelConfig -> createMicroWakeWord(context, modelConfig) },
) {
    private val detectionMutex = Mutex()

    @Volatile
    private var detection: Detection? = null

    /** Whether a detection is running: [start] was called and neither [stop] nor a failure ended it. */
    val isListening: Boolean
        get() = detection?.job?.isActive == true

    /**
     * Start listening for wake words.
     *
     * This method loads the wake word model, and starts processing audio from
     * [voiceAudioRecorder]. If already listening, this suspends until the existing detection
     * is cancelled and has completed before starting the new one (to support model changes).
     *
     * Requires RECORD_AUDIO permission to be granted.
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    suspend fun start(
        coroutineScope: CoroutineScope,
        modelConfig: MicroWakeWordModelConfig,
        coroutineContext: CoroutineContext = Dispatchers.Default,
    ) {
        detectionMutex.withLock {
            stopDetection()
            var stopReason: WakeWordListenerStopReason = WakeWordListenerStopReason.Stopped
            val stopped = CompletableDeferred<Unit>()
            val job = coroutineScope.launch {
                // Run detection on background thread to avoid blocking Main
                withContext(coroutineContext) {
                    microWakeWordFactory(modelConfig).use { microWakeWord ->
                        onListenerReady(modelConfig)
                        try {
                            runDetectionLoop(modelConfig, microWakeWord)
                        } catch (e: VoiceRecordingException) {
                            Timber.e(e, "Failed to record audio for wake word detection after a retry")
                            stopReason = WakeWordListenerStopReason.RecordingFailed
                        }
                    }
                }
            }
            job.invokeOnCompletion { cause ->
                try {
                    // A detection cancelled after its recording failed was stopped on purpose
                    onListenerStopped(
                        if (cause is CancellationException) WakeWordListenerStopReason.Stopped else stopReason,
                    )
                } finally {
                    stopped.complete(Unit)
                }
                if (cause != null && cause !is CancellationException) {
                    Timber.w(cause, "DetectionJob completed with exception")
                } else {
                    Timber.d("DetectionJob completed normally")
                }
            }
            detection = Detection(job, stopped)
        }
    }

    /**
     * Stop listening for wake words.
     *
     * This cancels the detection job and suspends until it has completed: [MicroWakeWord] is
     * closed, the audio collection is cancelled and [onListenerStopped] was invoked when it returns.
     * [VoiceAudioRecorder] releases the microphone on its own once nothing collects its audio
     * anymore, which can be after this returns.
     * If [start] is currently initializing, this suspends on [detectionMutex] until
     * initialization completes, then cancels the job.
     */
    suspend fun stop() {
        detectionMutex.withLock {
            Timber.d("Stopping WakeWordListener")
            stopDetection()
        }
    }

    /** Cancels the current detection, if any, and suspends until its [onListenerStopped] has returned. */
    private suspend fun stopDetection() {
        detection?.run {
            job.cancel()
            stopped.await()
        }
    }

    /**
     * Detects wake words in the recorded audio until cancelled.
     *
     * A recording failure is retried once after [RECORDING_RETRY_DELAY]. Receiving audio again
     * makes the next failure eligible for a retry too.
     *
     * @throws VoiceRecordingException when the recording fails again right after a retry
     */
    private suspend fun runDetectionLoop(modelConfig: MicroWakeWordModelConfig, microWakeWord: MicroWakeWord) {
        var cooldownChunksRemaining = 0
        var canRetry = true

        voiceAudioRecorder.audioData
            .onEach { canRetry = true }
            .retryWhen { cause, _ ->
                val shouldRetry = cause is VoiceRecordingException && canRetry
                if (shouldRetry) {
                    canRetry = false
                    Timber.w(cause, "Failed to record audio for wake word detection, retrying")
                    delay(RECORDING_RETRY_DELAY)
                }
                shouldRetry
            }
            .collect { buffer ->
                if (cooldownChunksRemaining > 0) {
                    cooldownChunksRemaining--
                } else {
                    val detected = processAudioChunk(modelConfig, microWakeWord, buffer)
                    if (detected) {
                        cooldownChunksRemaining = POST_DETECTION_COOLDOWN_CHUNKS
                    }
                }
            }
    }

    /**
     * @return `true` if the wake word was detected in this chunk
     */
    private fun processAudioChunk(
        modelConfig: MicroWakeWordModelConfig,
        microWakeWord: MicroWakeWord,
        buffer: ShortArray,
    ): Boolean {
        val detected = microWakeWord.processAudio(buffer)
        if (!detected) return false

        // Reset microWakeWord state to prevent immediate re-triggering
        microWakeWord.reset()
        onWakeWordDetected(modelConfig)
        return true
    }
}

/**
 * Create a [MicroWakeWord] instance from a model config by loading the model from assets.
 */
private suspend fun createMicroWakeWord(context: Context, modelConfig: MicroWakeWordModelConfig): MicroWakeWord =
    withContext(Dispatchers.IO) {
        Timber.d("Loading wake word model: ${modelConfig.wakeWord} (${modelConfig.modelAssetPath})")
        val modelBuffer = loadModelFile(context, modelConfig.modelAssetPath)
        MicroWakeWord(
            modelBuffer = modelBuffer,
            featureStepSizeMs = modelConfig.micro.featureStepSize,
            probabilityCutoff = modelConfig.micro.probabilityCutoff,
            slidingWindowSize = modelConfig.micro.slidingWindowSize,
        ).warmedUp()
    }

/**
 * A freshly created engine needs a few seconds of audio to settle its front end (noise estimate),
 * during which speech is missed. The listener is recreated every time Assist closes, so feed the
 * engine a few seconds of low-level background noise, faster than real time, before the real audio.
 *
 * Cancellation is checked between chunks. If the warm-up does not complete, the engine is closed
 * because the caller never receives it and could not release its native resources.
 */
@VisibleForTesting
internal suspend fun MicroWakeWord.warmedUp(): MicroWakeWord {
    try {
        warmUp(this)
    } catch (e: Throwable) {
        close()
        throw e
    }
    return this
}

private suspend fun warmUp(microWakeWord: MicroWakeWord) {
    val noise = Random(WARM_UP_SEED)
    val chunk = ShortArray(WARM_UP_CHUNK_SAMPLES)
    repeat(WARM_UP_CHUNKS) {
        currentCoroutineContext().ensureActive()
        for (i in chunk.indices) {
            chunk[i] = (noise.nextGaussian() * WARM_UP_NOISE_STDDEV).toInt().toShort()
        }
        microWakeWord.processAudio(chunk)
    }
}

/**
 * Load a model file from assets into a direct ByteBuffer suitable for JNI.
 */
private fun loadModelFile(context: Context, assetPath: String): ByteBuffer {
    val assetFileDescriptor = context.assets.openFd(assetPath)
    val mappedBuffer = assetFileDescriptor.use { fd ->
        fd.createInputStream().use { inputStream ->
            val fileChannel = inputStream.channel
            fileChannel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
    }
    // Ensure native byte order for direct buffer passed to JNI
    mappedBuffer.order(ByteOrder.nativeOrder())
    return mappedBuffer
}

package io.homeassistant.companion.android.assist.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import androidx.annotation.StringDef
import androidx.annotation.VisibleForTesting
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.graphics.drawable.toBitmap
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import io.homeassistant.companion.android.assist.wakeword.WakeWordListener
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerFactory
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerStopReason
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.util.CHANNEL_ASSIST_LISTENING
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.settings.assist.AssistConfigManager
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** Longest wait for Assist to open after a wake word detection before resuming listening. */
@VisibleForTesting
internal val ASSIST_LAUNCH_TIMEOUT = 5.seconds

/**
 * Voice interaction service used when the app is set as the system's default assistant.
 *
 * When the user sets this app as their default assistant, this service is kept running by the
 * system. It can respond to:
 * - Assistant button presses
 * - Lock screen assistant gestures
 * - Voice commands from Bluetooth devices
 *
 * This service also manages wake word detection via [WakeWordListener]. When listening is enabled,
 * it runs as a foreground service with microphone access to detect configured wake words.
 */
@AndroidEntryPoint
class AssistVoiceInteractionService : VoiceInteractionService() {
    @Inject
    lateinit var assistConfigManager: AssistConfigManager

    @Inject
    lateinit var wakeWordListenerFactory: WakeWordListenerFactory

    @Inject
    lateinit var wakeWordListeningUseCase: WakeWordListeningUseCase

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val wakeWordListener: WakeWordListener by lazy {
        wakeWordListenerFactory.create(
            onWakeWordDetected = ::onWakeWordDetected,
            onListenerReady = ::onListenerReady,
            onListenerStopped = ::onListenerStopped,
        )
    }
    private var isServiceReady = false

    /** One-way latch set once the service has begun tearing down (via [onShutdown] or [onDestroy]). */
    private var isTornDown = false

    /**
     * Whether listening is currently active and expecting a wake word detection (confined to Main).
     * Cleared on [WakeWordCommand.Stop] and once a detection is accepted so a stale callback from
     * a stopped listener cannot launch Assist or arm a watchdog after a stop.
     */
    private var listeningRequested = false

    /** In-flight handoff job that stops the listener and launches Assist after a wake word detection. */
    private var wakeWordLaunchJob: Job? = null

    /** Watchdog that resumes wake word listening if Assist fails to open after a wake word detection. */
    private var assistLaunchWatchdogJob: Job? = null

    /** Monotonic token incremented on Start, Stop, and new detections to discard stale watchdog resumes. */
    private var handoffGeneration = 0L

    /**
     * Monotonic listener generation read synchronously on [onWakeWordDetected]'s background thread
     * and incremented on Main whenever the listener stops or restarts, so a queued detection from
     * a previous listener cannot fire even when `stop()` and `loadWakeWordModel()` do not suspend.
     */
    private val listenerGeneration = AtomicLong(0L)

    /** Watchdog timeout resumes serialized with [WakeWordListeningUseCase.commands] in [onReady]. */
    private val watchdogResumes = MutableSharedFlow<Long>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override fun onReady() {
        super.onReady()
        if (isTornDown) {
            // The system can deliver onReady even after onShutdown/onDestroy while it is winding the
            // service down, so ignore this spurious signal
            Timber.w("Ignoring onReady delivered after shutdown")
            return
        }
        isServiceReady = true
        Timber.d("VoiceInteractionService is ready")
        // Commands and watchdog resumes run one at a time, in the order they were sent, starting with the initial one
        serviceScope.launch {
            val commands = wakeWordListeningUseCase.commands
                .onSubscription {
                    if (assistConfigManager.isWakeWordEnabled()) {
                        Timber.d("Wake word detection is enabled, starting listener")
                        emit(WakeWordCommand.Start)
                    } else {
                        Timber.d("Wake word detection is disabled")
                    }
                }
                .map<WakeWordCommand, ServiceCommand>(ServiceCommand::External)
            val timeouts = watchdogResumes.map(ServiceCommand::WatchdogResume)
            merge(commands, timeouts).collect { command ->
                when (command) {
                    is ServiceCommand.External -> handleCommand(command.command)
                    is ServiceCommand.WatchdogResume -> handleWatchdogResume(command.generation)
                }
            }
        }
    }

    override fun onShutdown() {
        super.onShutdown()
        Timber.d("VoiceInteractionService is shutting down")
        tearDown()
    }

    override fun onDestroy() {
        // onShutdown is not guaranteed to run before onDestroy, so tear down here too to keep a
        // late onReady or command from reaching an already-destroyed instance
        tearDown()
        super.onDestroy()
    }

    private fun tearDown() {
        isTornDown = true
        isServiceReady = false
        // Don't send a stop command as it is handled in a coroutine that may not complete before cancel
        serviceScope.cancel()
        cancelFailureNotification()
    }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_LISTENING -> serviceScope.launch { assistConfigManager.setWakeWordEnabled(false) }
            ACTION_START_LISTENING -> wakeWordListeningUseCase.startListening()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        Timber.d("Launching Assist from keyguard")
        launchAssist()
    }

    private suspend fun handleCommand(command: WakeWordCommand) {
        when (command) {
            WakeWordCommand.Start -> {
                handoffGeneration++
                listenerGeneration.incrementAndGet()
                listeningRequested = false
                cancelPendingAssistLaunch()
                startListening()
            }
            is WakeWordCommand.Stop -> {
                handoffGeneration++
                listenerGeneration.incrementAndGet()
                listeningRequested = false
                cancelPendingAssistLaunch()
                cancelFailureNotification()
                wakeWordListener.stop()
                command.stopped.complete(Unit)
            }
            is WakeWordCommand.Resume -> {
                if (wakeWordLaunchJob?.isActive == true) {
                    // A fresh wake word detection is already stopping the listener to launch Assist;
                    // ignore a stale/duplicate Resume from the previous Assist session.
                    return
                }
                val token = command.sessionToken
                if (token != null) {
                    val latestToken = wakeWordListeningUseCase.latestAssistSessionToken
                    if (assistLaunchWatchdogJob?.isActive == true || token < latestToken) {
                        // Ignore a delayed Resume from a previous Assist session while a newer
                        // wake-word launch is still waiting to open or a newer session has opened.
                        return
                    }
                } else {
                    assistLaunchWatchdogJob?.cancel()
                    assistLaunchWatchdogJob = null
                }
                resumeListening()
            }
        }
    }

    private suspend fun handleWatchdogResume(generation: Long) {
        if (generation != handoffGeneration) return
        resumeListening()
    }

    private fun cancelPendingAssistLaunch() {
        wakeWordLaunchJob?.cancel()
        wakeWordLaunchJob = null
        assistLaunchWatchdogJob?.cancel()
        assistLaunchWatchdogJob = null
    }

    /**
     * Start listening for wake words to trigger the assistant.
     *
     * Loads the currently selected wake word model and begins detection.
     * If already listening, the current listener is stopped and restarted with the
     * currently selected model. Call this method after changing the wake word selection
     * to apply the new model.
     *
     * Requires RECORD_AUDIO permission to be granted.
     */
    private suspend fun startListening() {
        if (!hasRecordAudioPermission()) {
            Timber.w("RECORD_AUDIO permission not granted, cannot start listening")
            return
        }

        restartListener()
    }

    /** Stops the current detection, if any, and starts a new one with the currently selected model. */
    @SuppressLint("MissingPermission")
    private suspend fun restartListener() {
        cancelFailureNotification()
        listeningRequested = false
        listenerGeneration.incrementAndGet()
        wakeWordListener.stop()
        val model = loadWakeWordModel()
        listenerGeneration.incrementAndGet()
        wakeWordListener.start(serviceScope, model)
        listeningRequested = true
    }

    private suspend fun loadWakeWordModel(): MicroWakeWordModelConfig {
        val selectedModel = assistConfigManager.getSelectedWakeWordModel()
        if (selectedModel != null) {
            Timber.d("Using selected wake word model: ${selectedModel.wakeWord}")
            return selectedModel
        }

        // Fall back to first available model if none selected
        val availableModels = assistConfigManager.getAvailableModels()
        check(availableModels.isNotEmpty()) { "No wake word models found in assets" }

        val fallbackModel = availableModels.first()
        Timber.d("No model selected, using fallback: ${fallbackModel.wakeWord}")
        return fallbackModel
    }

    private fun onListenerReady(model: MicroWakeWordModelConfig) {
        serviceScope.launch {
            startForegroundWithNotification(model)
        }
    }

    private fun onListenerStopped(reason: WakeWordListenerStopReason) {
        stopForegroundCompat()
        when (reason) {
            WakeWordListenerStopReason.Stopped -> Unit
            WakeWordListenerStopReason.RecordingFailed -> if (!wakeWordListener.isListening) {
                getSystemService<NotificationManager>()?.notify(FAILURE_NOTIFICATION_ID, createFailureNotification())
            }
        }
    }

    private fun cancelFailureNotification() {
        getSystemService<NotificationManager>()?.cancel(FAILURE_NOTIFICATION_ID)
    }

    /**
     * Resume wake word listening if it is still enabled in settings.
     *
     * Closing the Assist screen asks to resume from several places, so the listener is only
     * restarted when it is not already running instead of once per request.
     */
    private suspend fun resumeListening() {
        val canListen = assistConfigManager.isWakeWordEnabled() && hasRecordAudioPermission()
        if (canListen && !wakeWordListener.isListening) {
            restartListener()
        }
    }

    private fun onWakeWordDetected(model: MicroWakeWordModelConfig) {
        val detectionGeneration = listenerGeneration.get()
        wakeWordListeningUseCase.notifyWakeWordDetected()

        Timber.i("Wake word '${model.wakeWord}' detected, launching Assist")

        // Confine all mutable service state access to Dispatchers.Main (onWakeWordDetected is
        // called from WakeWordListener's background thread).
        serviceScope.launch {
            if (!isServiceReady || !listeningRequested || detectionGeneration != listenerGeneration.get()) {
                Timber.w(
                    "Ignoring wake word detection (ready=$isServiceReady, listeningRequested=$listeningRequested)",
                )
                return@launch
            }
            listeningRequested = false
            val generation = ++handoffGeneration
            cancelPendingAssistLaunch()
            wakeWordLaunchJob = coroutineContext[Job]

            // Stop the listener before launching Assist to release the microphone.
            // Before Android 10 (API 29), only one component can hold an AudioRecord at a time.
            // See https://developer.android.com/media/platform/sharing-audio-input
            wakeWordListener.stop()
            if (!isServiceReady) {
                Timber.w("Cannot launch Assist: VoiceInteractionService is not ready yet")
                return@launch
            }
            startAssistLaunchWatchdog(generation)
            launchAssist(wakeWord = model.wakeWord)
        }
    }

    /**
     * Watches for Assist to confirm it opened after a wake word detection and resumes listening if
     * the launch is blocked or fails to start within [ASSIST_LAUNCH_TIMEOUT].
     */
    private fun startAssistLaunchWatchdog(generation: Long) {
        assistLaunchWatchdogJob?.cancel()
        assistLaunchWatchdogJob = serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val openedToken = withTimeoutOrNull(ASSIST_LAUNCH_TIMEOUT) {
                wakeWordListeningUseCase.assistOpened.first()
            }
            if (openedToken == null) {
                Timber.w("Assist did not open within $ASSIST_LAUNCH_TIMEOUT, resuming wake word listener")
                watchdogResumes.tryEmit(generation)
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun startForegroundWithNotification(model: MicroWakeWordModelConfig) {
        if (SdkVersion.isAtLeast(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)) {
            startForeground(
                LISTENING_NOTIFICATION_ID,
                createListeningNotification(model),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(LISTENING_NOTIFICATION_ID, createListeningNotification(model))
        }
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun launchAssist(wakeWord: String? = null) {
        if (!isServiceReady) {
            Timber.w("Cannot launch Assist: VoiceInteractionService is not ready yet")
            return
        }
        val args = Bundle().apply {
            wakeWord?.let { putString(EXTRA_WAKE_WORD, it) }
        }
        showSession(args, 0)
    }

    private fun createListeningNotification(modelConfig: MicroWakeWordModelConfig): Notification {
        createNotificationChannel()

        return NotificationCompat.Builder(this, CHANNEL_ASSIST_LISTENING)
            .setContentTitle(getString(commonR.string.assist_listening_title))
            .setContentText(getString(commonR.string.assist_listening_wakeword, modelConfig.wakeWord))
            .setSmallIcon(commonR.drawable.ic_stat_ic_notification)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .addAction(
                commonR.drawable.ic_stat_ic_notification,
                getString(commonR.string.assist_stop_listening),
                actionPendingIntent(ACTION_STOP_LISTENING),
            )
            .build()
    }

    /** Notification shown when the listener stopped because the recording kept failing. */
    private fun createFailureNotification(): Notification {
        createNotificationChannel()

        val message = getString(commonR.string.assist_wake_word_failed_message)
        return NotificationCompat.Builder(this, CHANNEL_ASSIST_LISTENING)
            .setContentTitle(getString(commonR.string.assist_wake_word_failed_title))
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setSmallIcon(commonR.drawable.ic_stat_ic_notification)
            .setLargeIcon(AppCompatResources.getDrawable(this, R.drawable.ic_casita_problem)?.toBitmap())
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addAction(
                commonR.drawable.ic_stat_ic_notification,
                getString(commonR.string.assist_wake_word_restart),
                actionPendingIntent(ACTION_START_LISTENING),
            )
            .addAction(
                commonR.drawable.ic_stat_ic_notification,
                getString(commonR.string.assist_wake_word_disable),
                actionPendingIntent(ACTION_STOP_LISTENING),
            )
            .build()
    }

    /** Intent of a notification action, delivered to [onStartCommand]. */
    private fun actionPendingIntent(@NotificationAction action: String): PendingIntent = PendingIntent.getService(
        this,
        0,
        Intent(this, AssistVoiceInteractionService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun createNotificationChannel() {
        if (SdkVersion.isAtLeast(Build.VERSION_CODES.O)) {
            val channel = NotificationChannel(
                CHANNEL_ASSIST_LISTENING,
                getString(commonR.string.assist_listening_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(commonR.string.assist_listening_channel_description)
                setShowBadge(false)
            }

            val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private sealed interface ServiceCommand {
        data class External(val command: WakeWordCommand) : ServiceCommand
        data class WatchdogResume(val generation: Long) : ServiceCommand
    }

    /** Actions a notification of this service can deliver to [onStartCommand]. */
    @Retention(AnnotationRetention.SOURCE)
    @StringDef(ACTION_STOP_LISTENING, ACTION_START_LISTENING)
    private annotation class NotificationAction

    companion object {
        private const val LISTENING_NOTIFICATION_ID = 9001

        @VisibleForTesting
        const val FAILURE_NOTIFICATION_ID = 9002

        @VisibleForTesting
        const val ACTION_STOP_LISTENING = "io.homeassistant.companion.android.STOP_LISTENING"

        @VisibleForTesting
        const val ACTION_START_LISTENING = "io.homeassistant.companion.android.START_LISTENING"

        /** Bundle key for passing the detected wake word phrase to the session. */
        const val EXTRA_WAKE_WORD = "wake_word"

        /**
         * Check if this VoiceInteractionService is currently the active system assistant.
         */
        fun isActiveService(context: Context): Boolean {
            val componentName = ComponentName(
                context,
                AssistVoiceInteractionService::class.java,
            )
            return isActiveService(context, componentName)
        }
    }
}

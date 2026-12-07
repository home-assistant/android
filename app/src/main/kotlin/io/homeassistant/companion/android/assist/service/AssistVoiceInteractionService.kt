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
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import io.homeassistant.companion.android.assist.wakeword.WakeWordListener
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerFactory
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.util.CHANNEL_ASSIST_LISTENING
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.settings.assist.AssistConfigManager
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import timber.log.Timber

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
        // Commands run one at a time, in the order they were sent, starting with the initial one
        serviceScope.launch {
            wakeWordListeningUseCase.commands
                .onSubscription {
                    if (assistConfigManager.isWakeWordEnabled()) {
                        Timber.d("Wake word detection is enabled, starting listener")
                        emit(WakeWordCommand.Start)
                    } else {
                        Timber.d("Wake word detection is disabled")
                    }
                }
                .collect { handleCommand(it) }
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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The stop action of the listening notification
        if (intent?.action == ACTION_STOP_LISTENING) wakeWordListeningUseCase.stopListening()
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        Timber.d("Launching Assist from keyguard")
        launchAssist()
    }

    private suspend fun handleCommand(command: WakeWordCommand) {
        when (command) {
            WakeWordCommand.Start -> startListening()
            WakeWordCommand.Stop -> wakeWordListener.stop()
            WakeWordCommand.Resume -> resumeListening()
        }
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
        wakeWordListener.stop()
        val model = loadWakeWordModel()
        wakeWordListener.start(serviceScope, model)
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

    private fun onListenerStopped() {
        stopForegroundCompat()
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
        wakeWordListeningUseCase.notifyWakeWordDetected()

        Timber.i("Wake word '${model.wakeWord}' detected, launching Assist")

        // Stop the listener before launching Assist to release the microphone.
        // Before Android 10 (API 29), only one component can hold an AudioRecord at a time.
        // See https://developer.android.com/media/platform/sharing-audio-input
        serviceScope.launch {
            wakeWordListener.stop()
            launchAssist(wakeWord = model.wakeWord)
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun startForegroundWithNotification(model: MicroWakeWordModelConfig) {
        if (SdkVersion.isAtLeast(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)) {
            startForeground(
                NOTIFICATION_ID,
                createNotification(model),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, createNotification(model))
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

    private fun createNotification(modelConfig: MicroWakeWordModelConfig): Notification {
        createNotificationChannel()

        val stopIntent = Intent(this, AssistVoiceInteractionService::class.java).apply {
            action = ACTION_STOP_LISTENING
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ASSIST_LISTENING)
            .setContentTitle(getString(commonR.string.assist_listening_title))
            .setContentText(getString(commonR.string.assist_listening_wakeword, modelConfig.wakeWord))
            .setSmallIcon(commonR.drawable.ic_stat_ic_notification)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .addAction(
                commonR.drawable.ic_stat_ic_notification,
                getString(commonR.string.assist_stop_listening),
                stopPendingIntent,
            )
            .build()
    }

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

    companion object {
        private const val NOTIFICATION_ID = 9001

        @VisibleForTesting
        const val ACTION_STOP_LISTENING = "io.homeassistant.companion.android.STOP_LISTENING"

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

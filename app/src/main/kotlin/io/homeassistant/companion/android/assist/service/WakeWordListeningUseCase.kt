package io.homeassistant.companion.android.assist.service

import android.Manifest
import androidx.annotation.RequiresPermission
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Commands that can wait for [AssistVoiceInteractionService] before the oldest one is dropped. */
private const val COMMAND_BUFFER = 16

/** Request for [AssistVoiceInteractionService] to change its wake word listening. */
sealed interface WakeWordCommand {
    /** Listen with the selected model, restarting the listener if it is already running. */
    data object Start : WakeWordCommand

    /** Stop listening. */
    data object Stop : WakeWordCommand

    /** Listen again if wake word detection is still enabled and the listener is not running. */
    data object Resume : WakeWordCommand
}

/**
 * Links [AssistVoiceInteractionService] with the rest of the app without leaving the process.
 *
 * Nothing is replayed: a command sent while the service is not ready is dropped, and so is a
 * detection nobody collects.
 */
@Singleton
class WakeWordListeningUseCase @Inject constructor() {

    private val _commands = MutableSharedFlow<WakeWordCommand>(
        extraBufferCapacity = COMMAND_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Commands for [AssistVoiceInteractionService], in the order they were sent. */
    val commands: SharedFlow<WakeWordCommand> = _commands.asSharedFlow()

    private val _detections = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Emits each time the service detects a wake word. */
    val detections: SharedFlow<Unit> = _detections.asSharedFlow()

    /**
     * Starts listening for wake words. If already listening, the listener is restarted with the
     * currently selected model: call this after changing the wake word selection.
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startListening() {
        _commands.tryEmit(WakeWordCommand.Start)
    }

    /** Stops listening for wake words. */
    fun stopListening() {
        _commands.tryEmit(WakeWordCommand.Stop)
    }

    /** Resumes wake word listening if it is still enabled in settings. */
    fun resumeListening() {
        _commands.tryEmit(WakeWordCommand.Resume)
    }

    /** Tells the collectors of [detections] that a wake word was detected. */
    fun notifyWakeWordDetected() {
        _detections.tryEmit(Unit)
    }
}

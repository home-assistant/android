package io.homeassistant.companion.android.assist.service

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import io.homeassistant.companion.android.assist.AssistActivity
import io.homeassistant.companion.android.common.util.SdkVersion
import timber.log.Timber

/**
 * Handles a single voice interaction session.
 *
 * When the user triggers the assistant (via button, gesture, or voice command),
 * a new session is created. This session launches our existing [AssistActivity]
 * to handle the actual voice interaction.
 *
 * The session provides system-level integration features like:
 * - Showing UI above other apps
 * - Receiving assist context from the current app
 * - Working from the lock screen
 */
class AssistVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private val usesAssistantActivity = SdkVersion.isAtLeast(Build.VERSION_CODES.O)

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        // We hand off to AssistActivity, so the session window the system creates by default is not needed.
        if (usesAssistantActivity) {
            setUiEnabled(false)
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        Timber.d("VoiceInteractionSession onShow, flags: $showFlags")

        val wakeWord = args?.getString(AssistVoiceInteractionService.EXTRA_WAKE_WORD)

        // Launch AssistActivity to handle the interaction
        // We use the activity because it already has all the Assist logic implemented
        val intent = AssistActivity.newInstance(
            context = context,
            wakeWordPhrase = wakeWord,
            fromSystemAssistant = true,
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launchAssistActivity(intent)

        // Finish this session since the activity will handle everything.
        // Post finish() so it runs after the framework's doShow() completes.
        // Calling finish() synchronously inside onShow() invalidates the window token
        // before doShow() can display the session window, causing BadTokenException.
        Handler(Looper.getMainLooper()).post { finish() }
    }

    /**
     * Launches [intent] from the assistant session.
     *
     * [startAssistantActivity] (API 26+) is the API meant for this and, unlike [Context.startActivity],
     * is not treated as a blocked background activity launch from the assistant service process on
     * Android 17. It doesn't exist below API 26, so we fall back to [Context.startActivity] there.
     */
    private fun launchAssistActivity(intent: Intent) {
        if (usesAssistantActivity) {
            startAssistantActivity(intent)
        } else {
            context.startActivity(intent)
        }
    }

    override fun onHandleAssist(state: AssistState) {
        super.onHandleAssist(state)
        Timber.d("onHandleAssist called")
        // This provides context about the current app (screenshots, text, etc.)
    }
}

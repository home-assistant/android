package io.homeassistant.companion.android.assist

import android.Manifest
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.VisibleForTesting
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.BaseActivity
import io.homeassistant.companion.android.assist.ui.AssistSheet
import io.homeassistant.companion.android.common.assist.AssistViewModelBase
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.launch.LaunchActivity
import io.homeassistant.companion.android.launch.intentLaunchWithNavigateTo
import kotlinx.coroutines.launch
import timber.log.Timber

private const val EXTRA_SERVER = "server"
private const val EXTRA_PIPELINE = "pipeline"
private const val EXTRA_START_LISTENING = "start_listening"
private const val EXTRA_FROM_SYSTEM_ASSISTANT = "from_system_assistant"
private const val EXTRA_FROM_FRONTEND = "from_frontend"
private const val EXTRA_FROM_WAKE_WORD_PHRASE = "from_wake_word_phrase"
private val SYSTEM_ASSISTANT_ACTIONS =
    listOf(Intent.ACTION_ASSIST, "android.intent.action.VOICE_ASSIST", Intent.ACTION_VOICE_COMMAND)

@AndroidEntryPoint
class AssistActivity : BaseActivity() {

    private val viewModel: AssistViewModel by viewModels()

    private var contextIsLocked = true

    /** Whether a link from a response is being opened, which keeps the conversation when Assist is stopped. */
    private var isOpeningLink = false

    /** Whether Assist was stopped to open a link, and listens again once it is started. */
    private var isAwayForLink = false

    @VisibleForTesting
    internal val linkHandler = object : UriHandler {
        override fun openUri(uri: String) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()))
                isOpeningLink = true
            } catch (e: ActivityNotFoundException) {
                Timber.w(e, "No app can open a link from an Assist response")
            }
        }
    }

    companion object {
        fun newInstance(
            context: Context,
            serverId: Int = -1,
            pipelineId: String? = null,
            startListening: Boolean = true,
            fromFrontend: Boolean = true,
            wakeWordPhrase: String? = null,
            fromSystemAssistant: Boolean = false,
        ): Intent {
            return Intent(context, AssistActivity::class.java).apply {
                putExtra(EXTRA_SERVER, serverId)
                putExtra(EXTRA_PIPELINE, pipelineId)
                putExtra(EXTRA_START_LISTENING, startListening)
                putExtra(EXTRA_FROM_FRONTEND, fromFrontend)
                putExtra(EXTRA_FROM_WAKE_WORD_PHRASE, wakeWordPhrase)
                putExtra(EXTRA_FROM_SYSTEM_ASSISTANT, fromSystemAssistant)
            }
        }
    }

    private val requestPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { viewModel.onPermissionResult(it) }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updateShowWhenLocked()

        if (savedInstanceState == null) {
            lifecycleScope.launch {
                if (!viewModel.isRegistered()) {
                    startActivity(Intent(this@AssistActivity, LaunchActivity::class.java))
                    finish()
                }
            }

            viewModel.initializeFromIntent()
        }

        val fromFrontend = intent.getBooleanExtra(EXTRA_FROM_FRONTEND, false)

        setContent {
            if (viewModel.shouldFinish) {
                finish()
                return@setContent
            }

            if (viewModel.pendingWakeWordConfirmation) {
                return@setContent
            }

            HATheme {
                CompositionLocalProvider(LocalUriHandler provides linkHandler) {
                    AssistSheet(
                        conversation = viewModel.conversation,
                        pipelines = viewModel.pipelines,
                        inputMode = viewModel.inputMode,
                        fromFrontend = fromFrontend,
                        currentPipeline = viewModel.currentPipeline,
                        onSelectPipeline = viewModel::changePipeline,
                        onManagePipelines =
                        if (fromFrontend && viewModel.userCanManagePipelines) {
                            {
                                startActivity(
                                    intentLaunchWithNavigateTo(
                                        FrontendTarget.Path("config/voice-assistants/assistants"),
                                        ServerManager.SERVER_ID_ACTIVE,
                                    ).apply {
                                        flags += Intent.FLAG_ACTIVITY_NEW_TASK // Delivers data in onNewIntent
                                    },
                                )
                                finish()
                            }
                        } else {
                            null
                        },
                        onChangeInput = viewModel::onChangeInput,
                        onTextInput = viewModel::onTextInput,
                        onMicrophoneInput = { viewModel.onMicrophoneInput(AssistTrigger.ScreenUi) },
                        onHide = { finish() },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (isAwayForLink) {
            isAwayForLink = false
            viewModel.onReturnFromLink()
        }
    }

    override fun onResume() {
        super.onResume()
        // The link opened without stopping Assist, for example in another window
        isOpeningLink = false
        viewModel.setPermissionInfo(hasRecordingPermission()) {
            requestPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onPause() {
        super.onPause()
        viewModel.onPause()
    }

    override fun onStop() {
        super.onStop()
        // Dismissals that bypass the sheet (Home, app switch, recents, screen lock) only stop the
        // activity: without finishing it, its own wake word listener and pipeline keep running
        // invisibly, swallow the next wake word, and the background listener is never resumed.
        // Keep the activity while the microphone permission is still being requested, since that
        // dialog also stops it, and while a link from a response is open, to return to the conversation.
        if (isOpeningLink) {
            isOpeningLink = false
            isAwayForLink = true
            viewModel.onLeaveForLink()
        } else if (!isChangingConfigurations && !isFinishing && hasRecordingPermission()) {
            finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!isChangingConfigurations) viewModel.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        this.intent = intent

        val isLocked = getSystemService<KeyguardManager>()?.isKeyguardLocked ?: false
        viewModel.onNewIntent(intent, contextIsLocked == isLocked, intent.launchTrigger())
        updateShowWhenLocked(isLocked)
    }

    /** Set flags to show dialog when (un)locked, and prevent unlocked dialogs from resuming while locked **/
    private fun updateShowWhenLocked(isLocked: Boolean? = null) {
        val locked = isLocked ?: getSystemService<KeyguardManager>()?.isKeyguardLocked ?: false
        contextIsLocked = locked
        if (locked) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            if (!SdkVersion.isAtLeast(Build.VERSION_CODES.O_MR1)) {
                @Suppress("DEPRECATION")
                window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            } else {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            }
        } else {
            if (!SdkVersion.isAtLeast(Build.VERSION_CODES.O_MR1)) {
                @Suppress("DEPRECATION")
                window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            } else {
                setShowWhenLocked(false)
            }
        }
    }

    /** Sets up the session of a new ViewModel from the intent that launched Assist. */
    private fun AssistViewModel.initializeFromIntent() {
        initialize(
            hasPermission = hasRecordingPermission(),
            serverId = intent.serverId(),
            pipelineId = intent.pipelineId(),
            startListening = intent.startListening(),
            launchTrigger = intent.launchTrigger(),
        )
    }

    private fun Intent.launchTrigger(): AssistTrigger {
        val wakeWordPhrase = getStringExtra(EXTRA_FROM_WAKE_WORD_PHRASE)
        return when {
            wakeWordPhrase != null -> AssistTrigger.WakeWord(wakeWordPhrase)
            isSystemAssistantLaunch() -> AssistTrigger.SystemAssistant
            else -> AssistTrigger.ScreenUi
        }
    }

    private fun hasRecordingPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
}

/**
 * Whether Android launched the app as the device assistant (a gesture, button, headset, or voice
 * command), rather than from a screen interface or the app's own wake word.
 */
internal fun Intent.isSystemAssistantLaunch(): Boolean =
    getBooleanExtra(EXTRA_FROM_SYSTEM_ASSISTANT, false) || action in SYSTEM_ASSISTANT_ACTIONS

private fun Intent.serverId(): Int? = if (hasExtra(EXTRA_SERVER)) {
    getIntExtra(EXTRA_SERVER, ServerManager.SERVER_ID_ACTIVE)
} else {
    null
}

private fun Intent.pipelineId(): String = getStringExtra(EXTRA_PIPELINE) ?: AssistViewModelBase.PIPELINE_LAST_USED

private fun Intent.startListening(): Boolean? = if (hasExtra(EXTRA_START_LISTENING)) {
    getBooleanExtra(EXTRA_START_LISTENING, true)
} else if (action == Intent.ACTION_VOICE_COMMAND) {
    // Always start listening if triggered via the voice command (e.g., from a BT headset).
    true
} else {
    null
}

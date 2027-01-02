package io.homeassistant.companion.android.assist

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.BaseActivity
import io.homeassistant.companion.android.assist.ui.AssistSheet
import io.homeassistant.companion.android.common.assist.AssistViewModelBase
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.BluetoothVoiceRoute
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.launch.LaunchActivity
import io.homeassistant.companion.android.launch.intentLaunchWithNavigateTo
import kotlinx.coroutines.launch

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

    private var pendingBluetoothPermissionContinuation: (() -> Unit)? = null

    private val requestPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { viewModel.onPermissionResult(it) }

    private val requestBluetoothConnectPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        // A denied grant intentionally continues with the existing phone-microphone fallback.
        pendingBluetoothPermissionContinuation?.invoke()
        pendingBluetoothPermissionContinuation = null
    }

    private fun continueAfterBluetoothPermission(intent: Intent, continuation: () -> Unit) {
        if (
            SdkVersion.isAtLeast(Build.VERSION_CODES.S) &&
            intent.isSystemAssistantLaunch() &&
            !hasBluetoothConnectPermission()
        ) {
            pendingBluetoothPermissionContinuation = continuation
            requestBluetoothConnectPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            continuation()
        }
    }


    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updateShowWhenLocked()

        if (savedInstanceState == null) {
            intent.updateBluetoothVoiceRoute()
            lifecycleScope.launch {
                if (!viewModel.isRegistered()) {
                    startActivity(Intent(this@AssistActivity, LaunchActivity::class.java))
                    finish()
                }
            }

            continueAfterBluetoothPermission(intent) { viewModel.initializeFromIntent() }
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

    override fun onResume() {
        super.onResume()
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
        // dialog also stops it.
        if (!isChangingConfigurations && !isFinishing && hasRecordingPermission()) {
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
        intent.updateBluetoothVoiceRoute()

        val isLocked = getSystemService<KeyguardManager>()?.isKeyguardLocked ?: false
        continueAfterBluetoothPermission(intent) {
            viewModel.onNewIntent(intent, contextIsLocked == isLocked, intent.launchTrigger())
        }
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

/** Arms Bluetooth routing only when a hands-free device launched Assist. */
internal fun Intent.updateBluetoothVoiceRoute() {
    // The VoiceInteractionSession forwards Android assistant launches as an explicit intent with
    // EXTRA_FROM_SYSTEM_ASSISTANT; direct headset launches retain ACTION_VOICE_COMMAND.
    if (isSystemAssistantLaunch()) BluetoothVoiceRoute.arm() else BluetoothVoiceRoute.disarm()
}

private fun Context.hasBluetoothConnectPermission(): Boolean {
    return !SdkVersion.isAtLeast(Build.VERSION_CODES.S) ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED
}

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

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
import dagger.hilt.android.lifecycle.withCreationCallback
import io.homeassistant.companion.android.BaseActivity
import io.homeassistant.companion.android.assist.ui.AssistSheet
import io.homeassistant.companion.android.common.assist.AssistViewModelBase
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.launch.LaunchActivity
import io.homeassistant.companion.android.launch.intentLaunchWithNavigateTo
import javax.inject.Inject
import kotlinx.coroutines.launch

private const val EXTRA_FROM_SYSTEM_ASSISTANT = "from_system_assistant"
private val SYSTEM_ASSISTANT_ACTIONS =
    listOf(Intent.ACTION_ASSIST, "android.intent.action.VOICE_ASSIST", Intent.ACTION_VOICE_COMMAND)

@AndroidEntryPoint
class AssistActivity : BaseActivity() {

    @Inject
    lateinit var audioStrategyFactory: AssistAudioStrategyFactory

    private val wakeWordPhrase: String? by lazy {
        intent.getStringExtra(EXTRA_FROM_WAKE_WORD_PHRASE)
    }

    private val viewModel: AssistViewModel by viewModels(
        extrasProducer = {
            defaultViewModelCreationExtras.withCreationCallback<AssistViewModel.Factory> { factory ->
                factory.create(audioStrategyFactory.create(applicationContext, wakeWordPhrase)).apply { initialize() }
            }
        },
    )

    private var contextIsLocked = true

    companion object {
        private const val EXTRA_SERVER = "server"
        private const val EXTRA_PIPELINE = "pipeline"
        private const val EXTRA_START_LISTENING = "start_listening"
        private const val EXTRA_FROM_FRONTEND = "from_frontend"
        private const val EXTRA_FROM_WAKE_WORD_PHRASE = "from_wake_word_phrase"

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

    override fun onStart() {
        super.onStart()
        viewModel.onStart()
    }

    override fun onStop() {
        super.onStop()
        // Dismissals that bypass the sheet (Home, app switch, recents, screen lock) only stop the
        // activity. The conversation is kept for when the user comes back, but the wake word listener
        // of this screen must not keep the microphone while hidden. A configuration change starts the
        // activity again right away, so the listener is kept.
        if (!isChangingConfigurations) viewModel.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        viewModel.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val launchTrigger = intent.launchTrigger()
        // A shortcut or the frontend asks for its own server, pipeline and input: only the wake word
        // and the system assistant continue the conversation that was kept. An Assist that could not
        // be set up has nothing to continue, and gets another chance.
        if (launchTrigger == AssistTrigger.ScreenUi ||
            viewModel.inputMode == AssistViewModelBase.AssistInputMode.BLOCKED
        ) {
            finish()
            startActivity(
                newInstance(
                    context = this,
                    serverId = intent.getIntExtra(EXTRA_SERVER, ServerManager.SERVER_ID_ACTIVE),
                    pipelineId = intent.getStringExtra(EXTRA_PIPELINE),
                    startListening = intent.getBooleanExtra(EXTRA_START_LISTENING, true),
                    fromFrontend = intent.getBooleanExtra(EXTRA_FROM_FRONTEND, false),
                    wakeWordPhrase = intent.getStringExtra(EXTRA_FROM_WAKE_WORD_PHRASE),
                    fromSystemAssistant = intent.isSystemAssistantLaunch(),
                ),
            )
            return
        }
        this.intent = intent

        val isLocked = getSystemService<KeyguardManager>()?.isKeyguardLocked ?: false
        viewModel.onNewIntent(contextIsLocked == isLocked, launchTrigger)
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

    /** Initializes a new ViewModel from the intent that launched Assist. */
    private fun AssistViewModel.initialize() {
        onCreate(
            hasPermission = hasRecordingPermission(),
            serverId = if (intent.hasExtra(EXTRA_SERVER)) {
                intent.getIntExtra(EXTRA_SERVER, ServerManager.SERVER_ID_ACTIVE)
            } else {
                null
            },
            pipelineId = if (intent.hasExtra(EXTRA_PIPELINE)) {
                intent.getStringExtra(EXTRA_PIPELINE) ?: AssistViewModelBase.PIPELINE_LAST_USED
            } else {
                AssistViewModelBase.PIPELINE_LAST_USED
            },
            startListening = if (intent.hasExtra(EXTRA_START_LISTENING)) {
                intent.getBooleanExtra(EXTRA_START_LISTENING, true)
            } else if (intent.action == Intent.ACTION_VOICE_COMMAND) {
                // Always start listening if triggered via the voice command (e.g., from a BT headset).
                true
            } else {
                null
            },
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

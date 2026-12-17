package io.homeassistant.companion.android.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.view.KeyEvent
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.viewModels
import androidx.appcompat.widget.Toolbar
import androidx.core.content.IntentCompat
import androidx.fragment.app.commit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.components.ActivityComponent
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurView
import io.homeassistant.companion.android.BaseActivity
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.applock.AppLockUiState
import io.homeassistant.companion.android.applock.SettingsLock
import io.homeassistant.companion.android.applock.applyAppLockState
import io.homeassistant.companion.android.authenticator.Authenticator
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.settings.assist.AssistSettingsFragment
import io.homeassistant.companion.android.settings.developer.DeveloperSettingsFragment
import io.homeassistant.companion.android.settings.gestures.GesturesFragment
import io.homeassistant.companion.android.settings.mediacontrols.MediaControlsSettingsFragment
import io.homeassistant.companion.android.settings.notification.NotificationHistoryFragment
import io.homeassistant.companion.android.settings.qs.ManageTilesFragment
import io.homeassistant.companion.android.settings.sensor.SensorDetailFragment
import io.homeassistant.companion.android.settings.server.ServerSettingsFragment
import io.homeassistant.companion.android.settings.ssid.SsidFragment
import io.homeassistant.companion.android.settings.websocket.WebsocketSettingFragment
import io.homeassistant.companion.android.util.applySafeDrawingInsets
import io.homeassistant.companion.android.util.setRecentsScreenshotProtection
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import timber.log.Timber

private const val EXTRA_FRAGMENT = "fragment"
private const val LOCK_BLUR_RADIUS = 8f

private sealed interface UnlockPrompt {
    data object Showing : UnlockPrompt
    data object Interrupted : UnlockPrompt
}

@AndroidEntryPoint
class SettingsActivity : BaseActivity() {

    @Inject
    lateinit var serverManager: ServerManager

    private val viewModel: SettingsViewModel by viewModels()
    internal val settingsDialogs = SettingsDialogs { viewModel.appLockState }

    private val authenticator by lazy {
        SettingsAuthenticator(supportFragmentManager, ::settingsActivityAuthenticationResult)
    }

    private val visibleServerId: Int?
        get() {
            val fragment = supportFragmentManager.findFragmentByTag(ServerSettingsFragment.TAG)
            return (fragment as? ServerSettingsFragment)?.getServerId()
        }

    private val resumed: Boolean get() = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    private val canShowPrompt: Boolean get() = resumed && !isFinishing && !supportFragmentManager.isStateSaved
    private val canActivate: Boolean get() = canShowPrompt && hasWindowFocus()

    private val touchGuard = SettingsTouchGuard { super.dispatchTouchEvent(it) }
    private val recovery by lazy {
        UnlockRecovery(findViewById(R.id.root), cancel = ::finishAffinity) {
            authenticator.cancel()
            unlockPrompt = null
            if (canActivate) refreshAppLock()
        }
    }
    private var promptTarget: SettingsLock? = null
    private var lockCheck: Job? = null
    private var unlockPrompt: UnlockPrompt? = null
    private var pendingAuthenticationSuccess = false
    private var externalAuthCallback: ((AuthenticationResult) -> Unit)? = null

    companion object {
        fun newInstance(context: Context, screen: Deeplink? = null): Intent {
            return Intent(context, SettingsActivity::class.java).apply {
                if (screen != null) {
                    putExtra(EXTRA_FRAGMENT, screen)
                }
            }
        }
    }

    @Parcelize
    sealed interface Deeplink : Parcelable {
        data object Developer : Deeplink
        data class HomeNetwork(val serverId: Int) : Deeplink
        data object NotificationHistory : Deeplink

        /** Opens the tile settings, preselecting [tileId] when one is given. */
        data class QSTile(val tileId: String? = null) : Deeplink
        data class Sensor(val sensorId: String) : Deeplink
        data object Websocket : Deeplink
        data object AssistSettings : Deeplink
        data object Gestures : Deeplink
        data object MediaControls : Deeplink
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val entryPoint = EntryPointAccessors.fromActivity(this, SettingsFragmentFactoryEntryPoint::class.java)
        supportFragmentManager.fragmentFactory = entryPoint.getSettingsFragmentFactory()

        // Include dialogs restored by FragmentActivity during super.onCreate.
        supportFragmentManager.registerFragmentLifecycleCallbacks(settingsDialogs, true)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        // Delegate bottom insets to the fragments
        findViewById<View>(R.id.root).applySafeDrawingInsets(applyBottom = false, consumeInsets = false)

        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        observeAppLock()

        if (savedInstanceState == null) {
            val settingsNavigation = IntentCompat.getParcelableExtra(intent, EXTRA_FRAGMENT, Deeplink::class.java)
            lifecycleScope.launch {
                supportFragmentManager.commit {
                    replace(
                        R.id.content,
                        when (settingsNavigation) {
                            Deeplink.Websocket -> if (serverManager.servers().size == 1) {
                                WebsocketSettingFragment::class.java
                            } else {
                                SettingsFragment::class.java
                            }

                            Deeplink.Developer -> DeveloperSettingsFragment::class.java

                            is Deeplink.HomeNetwork -> SsidFragment::class.java

                            Deeplink.NotificationHistory -> NotificationHistoryFragment::class.java

                            is Deeplink.Sensor -> SensorDetailFragment::class.java

                            is Deeplink.QSTile -> ManageTilesFragment::class.java

                            Deeplink.AssistSettings -> AssistSettingsFragment::class.java

                            Deeplink.Gestures -> GesturesFragment::class.java

                            Deeplink.MediaControls -> MediaControlsSettingsFragment::class.java

                            null -> SettingsFragment::class.java
                        },
                        when (settingsNavigation) {
                            is Deeplink.HomeNetwork -> {
                                Bundle().apply { putInt(SsidFragment.EXTRA_SERVER, settingsNavigation.serverId) }
                            }

                            is Deeplink.Sensor -> {
                                SensorDetailFragment.newInstance(settingsNavigation.sensorId).arguments
                            }

                            is Deeplink.QSTile -> {
                                val tileId = settingsNavigation.tileId
                                Bundle().apply { putString("id", tileId) }
                            }

                            Deeplink.Websocket -> {
                                val servers = serverManager.servers()
                                if (servers.size == 1) {
                                    Bundle().apply { putInt(WebsocketSettingFragment.EXTRA_SERVER, servers[0].id) }
                                } else {
                                    null
                                }
                            }

                            else -> {
                                null
                            }
                        },
                    )
                }
            }
        }
    }

    private fun observeAppLock() {
        val content = findViewById<BlurTarget>(R.id.blurTarget)
        val blurView = findViewById<BlurView>(R.id.blurView)
        blurView.setupWith(content)
            .setFrameClearDrawable(window.decorView.background)
            .setBlurRadius(LOCK_BLUR_RADIUS)

        viewModel.updateVisibleServer(visibleServerId)
        supportFragmentManager.addOnBackStackChangedListener {
            if (viewModel.updateVisibleServer(visibleServerId)) {
                lockCheck?.cancel()
                if (resumed && !isFinishing) refreshAppLock()
            }
        }

        lifecycleScope.launch {
            viewModel.requiresAppLockProtection.collect(::setRecentsScreenshotProtection)
        }
        lifecycleScope.launch {
            viewModel.lockSettings.collect { settings ->
                if (viewModel.onLockSettingsChanged(settings)) {
                    lockCheck?.cancel()
                    if (!isFinishing && (resumed || !settings.enabled)) refreshAppLock()
                }
            }
        }
        val focusability = content.descendantFocusability
        lifecycleScope.launch {
            viewModel.appLockState.collect { state ->
                if (state.isCovered) {
                    touchGuard.cancel()
                    findViewById<Toolbar>(R.id.toolbar).dismissPopupMenus()
                } else {
                    recovery.dismiss()
                }
                blurView.setBlurEnabled(state.isCovered)
                // A field added while covered must not start a new input connection.
                content.descendantFocusability =
                    if (state.isCovered) ViewGroup.FOCUS_BLOCK_DESCENDANTS else focusability
                content.applyAppLockState(state)
            }
        }
        lifecycle.addObserver(appLockLifecycle)
    }

    private val appLockLifecycle = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            lockCheck?.cancel()
            viewModel.invalidateStaleLock()
        }

        override fun onPause(owner: LifecycleOwner) {
            lockCheck?.cancel()
            if (authenticator.cancelPending()) {
                externalAuthCallback = null
                unlockPrompt = null
            }
            viewModel.onAppPaused()
        }

        override fun onDestroy(owner: LifecycleOwner) {
            authenticator.cancel()
            touchGuard.clear()
            recovery.dismiss()
        }

        override fun onStop(owner: LifecycleOwner) {
            if (pendingAuthenticationSuccess) {
                pendingAuthenticationSuccess = false
                externalAuthCallback = null
                unlockPrompt = null
            } else if (unlockPrompt != null || externalAuthCallback != null) {
                // A device credential can still succeed on return. A biometric prompt can report cancellation late.
                unlockPrompt = UnlockPrompt.Interrupted
            }
        }

        override fun onResume(owner: LifecycleOwner) {
            // A translucent activity can pause Settings without another onStart on return.
            viewModel.invalidateStaleLock()
            if (pendingAuthenticationSuccess) {
                pendingAuthenticationSuccess = false
                settingsActivityAuthenticationResult(AuthenticationResult.SUCCESS)
            }
            refreshAppLock()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && resumed && !isFinishing) refreshAppLock()
    }

    private fun refreshAppLock() {
        lockCheck?.cancel()
        lockCheck = lifecycleScope.launch {
            viewModel.refreshAppLockState { canActivate }
            if (viewModel.appLockState.value !is AppLockUiState.Locked) {
                // The lock went away under an open prompt or retry dialog. Cancelling either must not close the app,
                // and the dialog would keep the focus this window needs to open its session.
                recovery.dismiss()
                if (unlockPrompt == UnlockPrompt.Showing) {
                    unlockPrompt = null
                    authenticator.cancel()
                }
            }
            if (!canActivate) return@launch
            val locked = viewModel.appLockState.value is AppLockUiState.Locked
            val abandoned = externalAuthCallback != null || !locked
            if (unlockPrompt == UnlockPrompt.Interrupted && abandoned) {
                // A completed check can make an interrupted window prompt unnecessary too.
                externalAuthCallback = null
                unlockPrompt = null
                authenticator.cancel()
            }
            if (locked && unlockPrompt == UnlockPrompt.Interrupted) {
                recovery.show()
            } else if (locked && !promptPending) {
                promptTarget = viewModel.promptTarget
                unlockPrompt = UnlockPrompt.Showing
                authenticator.authenticate(getString(commonR.string.biometric_title))
            }
        }
    }

    private val promptPending: Boolean
        get() = unlockPrompt != null || recovery.showing || externalAuthCallback != null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        // Menu is a system key, but it opens the Settings toolbar's overflow menu.
        viewModel.appLockState.value.isCovered &&
            (!event.isSystem || event.keyCode == KeyEvent.KEYCODE_MENU) ||
            super.dispatchKeyEvent(event)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        touchGuard.dispatch(event, viewModel.appLockState.value.isCovered)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        viewModel.appLockState.value.isCovered || super.dispatchGenericMotionEvent(event)

    private fun settingsActivityAuthenticationResult(result: AuthenticationResult) {
        if (result == AuthenticationResult.FAILED) {
            Timber.d("Authentication attempt not recognized, retry allowed")
            return
        }

        if (result == AuthenticationResult.SUCCESS && (!resumed || isFinishing)) {
            // The screen that confirms a device credential covers the settings on older versions of Android, and its
            // result can arrive before they are resumed again: it is applied then, unless they stop first
            if (isFinishing) {
                unlockPrompt = null
                externalAuthCallback = null
            } else {
                pendingAuthenticationSuccess = true
            }
            return
        }

        val callback = externalAuthCallback
        if (callback != null) {
            externalAuthCallback = null
            unlockPrompt = null
            recovery.dismiss()
            callback(result)
            if (resumed && !isFinishing) refreshAppLock()
        } else {
            unlockPrompt?.let { handleUnlockResult(it, result) }
        }
    }

    private fun handleUnlockResult(prompt: UnlockPrompt, result: AuthenticationResult) {
        unlockPrompt = null
        recovery.dismiss()
        when {
            result == AuthenticationResult.SUCCESS -> {
                lockCheck?.cancel()
                if (!viewModel.onAuthenticated(promptTarget)) refreshAppLock()
            }
            result == AuthenticationResult.CANCELED && (prompt == UnlockPrompt.Interrupted || !resumed) -> {
                // Back from a full-screen PIN challenge also stops this activity. Do not relaunch it.
                if (!isFinishing && viewModel.appLockState.value is AppLockUiState.Locked) recovery.show()
            }
            prompt == UnlockPrompt.Interrupted -> {
                if (canActivate) refreshAppLock()
            }
            result == AuthenticationResult.CANCELED -> finishAffinity()
            viewModel.appLockState.value is AppLockUiState.Locked && !isFinishing -> recovery.show()
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    /** Run a single server preference challenge without also consuming its result as a window unlock. */
    internal fun requestAuthentication(
        title: String,
        onUnavailable: () -> Unit,
        callback: (AuthenticationResult) -> Unit,
    ) {
        when {
            !canShowPrompt || viewModel.appLockState.value.isCovered -> Unit
            promptPending -> Unit
            !Authenticator.canAuthenticate(this) -> onUnavailable()
            else -> {
                promptTarget = null
                externalAuthCallback = callback
                authenticator.authenticate(title)
            }
        }
    }

    /** Used to inject classes before [onCreate] */
    @EntryPoint
    @InstallIn(ActivityComponent::class)
    interface SettingsFragmentFactoryEntryPoint {
        fun getSettingsFragmentFactory(): SettingsFragmentFactory
    }
}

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
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentManager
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
    data object ReplacingExternal : UnlockPrompt
}

@AndroidEntryPoint
class SettingsActivity : BaseActivity() {

    @Inject
    lateinit var serverManager: ServerManager

    private val viewModel: SettingsViewModel by viewModels()

    private val authenticator = Authenticator(this, ::settingsActivityAuthenticationResult)

    private var lockCheck: Job? = null
    private var unlockPrompt: UnlockPrompt? = null
    private var pendingAuthenticationSuccess = false
    private var externalAuthCallback: ((AuthenticationResult) -> Boolean)? = null

    private val appLockLifecycle = object : DefaultLifecycleObserver {
        override fun onPause(owner: LifecycleOwner) {
            lockCheck?.cancel()
            viewModel.onAppPaused()
        }

        override fun onStop(owner: LifecycleOwner) {
            if (pendingAuthenticationSuccess) {
                pendingAuthenticationSuccess = false
                externalAuthCallback = null
                unlockPrompt = null
            } else if (unlockPrompt != null) {
                // A full-screen device credential can still return on resume; a biometric prompt may cancel late.
                unlockPrompt = UnlockPrompt.Interrupted
            }
        }

        override fun onResume(owner: LifecycleOwner) {
            val wasAppUnlock = pendingAuthenticationSuccess && externalAuthCallback == null
            if (pendingAuthenticationSuccess) {
                pendingAuthenticationSuccess = false
                settingsActivityAuthenticationResult(AuthenticationResult.SUCCESS)
            }
            if (!wasAppUnlock || viewModel.appLockState.value.isCovered) {
                refreshAppLock()
            }
        }
    }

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

        viewModel.updateVisibleServer(supportFragmentManager.visibleServerId())
        supportFragmentManager.addOnBackStackChangedListener {
            val changed = viewModel.updateVisibleServer(supportFragmentManager.visibleServerId()) { departedId ->
                viewModel.deactivateIfNotActive(departedId) { serverManager.getServer()?.id != departedId }
            }
            if (changed && isActivityResumed() && !isFinishing) {
                refreshAppLock()
            }
        }

        lifecycleScope.launch {
            viewModel.isAppLockEnabled.collect(::setRecentsScreenshotProtection)
        }
        val focusability = content.descendantFocusability
        lifecycleScope.launch {
            viewModel.appLockState.collect { state ->
                blurView.setBlurEnabled(state.isCovered)
                // Prevent views added while covered from taking focus and opening a text input connection.
                content.descendantFocusability =
                    if (state.isCovered) ViewGroup.FOCUS_BLOCK_DESCENDANTS else focusability
                content.applyAppLockState(state)
            }
        }
        lifecycle.addObserver(appLockLifecycle)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isActivityResumed() && !isFinishing) refreshAppLock()
    }

    private fun refreshAppLock() {
        lockCheck?.cancel()
        lockCheck = lifecycleScope.launch {
            viewModel.refreshAppLockState(::canActivate)
            if (canActivate() && viewModel.appLockState.value is AppLockUiState.Locked) {
                if (unlockPrompt == UnlockPrompt.Interrupted) unlockPrompt = null
                if (unlockPrompt == null) {
                    // If a fragment prompt is still live, AndroidX Biometric cancels it with ERROR before we can re-prompt.
                    val preemptingExternalPrompt = externalAuthCallback != null
                    externalAuthCallback = null
                    unlockPrompt = if (preemptingExternalPrompt) {
                        UnlockPrompt.ReplacingExternal
                    } else {
                        UnlockPrompt.Showing
                    }
                    authenticator.authenticate(getString(commonR.string.biometric_title))
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        // Menu is a system key, but it opens the Settings toolbar's overflow menu.
        viewModel.appLockState.value.isCovered &&
            (!event.isSystem || event.keyCode == KeyEvent.KEYCODE_MENU) ||
            super.dispatchKeyEvent(event)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        viewModel.appLockState.value.isCovered || super.dispatchTouchEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        viewModel.appLockState.value.isCovered || super.dispatchGenericMotionEvent(event)

    private fun settingsActivityAuthenticationResult(result: AuthenticationResult) {
        Timber.d(
            "settingsActivityAuthenticationResult(): prompt=$unlockPrompt, externalAuth=${externalAuthCallback != null}",
        )
        when {
            result == AuthenticationResult.FAILED -> {
                Timber.d("Authentication attempt not recognized, retry allowed")
            }

            result == AuthenticationResult.SUCCESS && (!isActivityResumed() || isFinishing) -> {
                // A full-screen device credential can return between onStart and onResume; apply it on resume
                // unless Settings stops or finishes first.
                if (isFinishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    unlockPrompt = null
                    externalAuthCallback = null
                } else {
                    pendingAuthenticationSuccess = true
                }
            }

            else -> {
                val external = externalAuthCallback
                if (external != null) {
                    externalAuthCallback = null
                    // Terminal results (SUCCESS, CANCELED, ERROR) always end the prompt; ignore legacy return value.
                    if (!external(result)) {
                        Timber.d("External authentication callback ended with $result")
                    }
                } else {
                    val prompt = unlockPrompt ?: UnlockPrompt.Showing.takeIf {
                        viewModel.appLockState.value is AppLockUiState.Locked
                    }
                    if (prompt != null) {
                        unlockPrompt = null
                        handleUnlockResult(prompt, result)
                    }
                }
            }
        }
    }

    private fun handleUnlockResult(prompt: UnlockPrompt, result: AuthenticationResult) {
        when (result) {
            AuthenticationResult.SUCCESS -> {
                Timber.d("Authentication successful, unlocking app")
                lockCheck?.cancel()
                viewModel.onAuthenticated()
            }

            AuthenticationResult.CANCELED -> {
                Timber.d("Authentication canceled by user, closing activity")
                finishAffinity()
            }

            AuthenticationResult.ERROR -> {
                Timber.d("Authentication error, prompt dismissed")
                if (prompt != UnlockPrompt.Showing && canActivate()) {
                    refreshAppLock()
                }
            }

            AuthenticationResult.FAILED -> Unit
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

    /** Shows an authentication prompt for a child fragment if Settings is unlocked and the device can authenticate. */
    fun requestAuthentication(title: String, callback: (AuthenticationResult) -> Boolean): Boolean {
        return if (viewModel.appLockState.value.isCovered || !Authenticator.canAuthenticate(this)) {
            false
        } else {
            externalAuthCallback = callback
            authenticator.authenticate(title)

            true
        }
    }

    /** Used to inject classes before [onCreate] */
    @EntryPoint
    @InstallIn(ActivityComponent::class)
    interface SettingsFragmentFactoryEntryPoint {
        fun getSettingsFragmentFactory(): SettingsFragmentFactory
    }
}

private fun FragmentManager.visibleServerId(): Int? =
    (findFragmentByTag(ServerSettingsFragment.TAG) as? ServerSettingsFragment)?.getServerId()

private fun SettingsActivity.isActivityResumed(): Boolean = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

private fun SettingsActivity.canActivate(): Boolean = isActivityResumed() && hasWindowFocus() && !isFinishing

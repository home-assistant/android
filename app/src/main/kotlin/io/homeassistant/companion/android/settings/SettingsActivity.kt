package io.homeassistant.companion.android.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import timber.log.Timber

private const val EXTRA_FRAGMENT = "fragment"

/** Covers the settings while the app lock is active or being checked. */
private class SettingsBlock(private val blurView: BlurView, private val settings: ViewGroup) {

    /** Whether the settings are out of reach, as they are from the start. */
    var blocked = true
        private set

    init {
        blurView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        // A clickable view takes touches and hover, but would let a mouse wheel scroll the settings below it. A rotary
        // encoder or a joystick is not stopped here: Android sends those to the focused view, where they can at most
        // scroll the covered settings.
        blurView.setOnGenericMotionListener { _, _ -> blocked }
        block(blocked = true)
    }

    /** Covers the settings until the lock is checked, leaving the blur as it is. */
    fun coverUntilChecked() {
        block(blocked = true)
        endTextInput()
    }

    /** Applies the result of a lock check or of an unlock: blurred and out of reach while [locked]. */
    fun update(locked: Boolean) {
        blurView.setBlurEnabled(locked)
        block(blocked = locked)
        if (locked) endTextInput()
    }

    /** Out of reach of touches, and of the accessibility services that only look at what is important to them. */
    private fun block(blocked: Boolean) {
        this.blocked = blocked
        settings.importantForAccessibility = if (blocked) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        // Nothing in the covered settings can take the focus, such as a text field that asks for it when it appears.
        // A view that has the focus keeps it.
        settings.descendantFocusability = if (blocked) {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BEFORE_DESCENDANTS
        }
        blurView.isClickable = blocked
    }

    /**
     * Takes the focus away from a text field: an input method writes into the focused one directly, so what is typed
     * never passes the activity as keys. A Compose text field, which the settings use, ends its input with the focus;
     * the search fields of the toolbar are views, which can stay connected to the input method until the window loses
     * the focus, and change no setting. Any other view keeps the focus.
     */
    private fun endTextInput() {
        // Outside touch mode, clearing the focus hands it to the first view that takes it: none of the covered settings
        settings.findFocus()?.takeIf { it.onCheckIsTextEditor() }?.clearFocus()
    }
}

/** Checks the app lock for both the active and currently visible server. */
private class SettingsAppLock(private val viewModel: SettingsViewModel, private val fragmentManager: FragmentManager) {

    private val visibleServerId: Int?
        get() {
            val fragment = fragmentManager.findFragmentByTag(ServerSettingsFragment.TAG) as? ServerSettingsFragment
            return fragment?.getServerId()
        }

    /** The visible server of the [isEnabled] that started last, which can still be running. */
    private var checkedServerId: Int? = null

    /** The visible server of the last [isEnabled] that ended, and its result, which holds for that server only. */
    private var lastEnabled: Pair<Int?, Boolean>? = null

    /** Whether app lock was off when [isEnabled] last ended, and the same server's settings are still on screen. */
    val knownDisabled: Boolean
        get() = lastEnabled == (visibleServerId to false)

    /** Whether another server's settings came on screen, or left it, since [isEnabled] was last called. */
    val serverChanged: Boolean
        get() = checkedServerId != visibleServerId

    suspend fun isLocked(): Boolean {
        val serverLocked = visibleServerId?.let { viewModel.isAppLocked(it) } ?: false
        return serverLocked || viewModel.isAppLocked(ServerManager.SERVER_ID_ACTIVE)
    }

    suspend fun isEnabled(): Boolean {
        val serverId = visibleServerId
        checkedServerId = serverId
        val serverEnabled = serverId?.let { viewModel.isAppLockEnabled(it) } ?: false
        val enabled = serverEnabled || viewModel.isAppLockEnabled(ServerManager.SERVER_ID_ACTIVE)
        // A cancelled read answers that app lock is off, which must not be remembered
        currentCoroutineContext().ensureActive()
        lastEnabled = serverId to enabled
        return enabled
    }

    fun setActive(active: Boolean) {
        visibleServerId?.let { viewModel.setAppActive(it, active) }
        viewModel.setAppActive(ServerManager.SERVER_ID_ACTIVE, active)
    }
}

@AndroidEntryPoint
class SettingsActivity : BaseActivity() {

    @Inject
    lateinit var serverManager: ServerManager

    private val viewModel: SettingsViewModel by viewModels()

    private lateinit var authenticator: Authenticator
    private lateinit var settingsBlock: SettingsBlock
    private val appLock by lazy { SettingsAppLock(viewModel, supportFragmentManager) }

    private var authenticating = false

    private var lockCheck: Job? = null
    private var resumed = false
    private var pendingAuthenticationSuccess = false
    private var externalAuthCallback: ((AuthenticationResult) -> Boolean)? = null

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

        val blurTarget = findViewById<BlurTarget>(R.id.blurTarget)
        val blurView = findViewById<BlurView>(R.id.blurView)
        blurView.setupWith(blurTarget)
            .setFrameClearDrawable(window.decorView.background)
            .setBlurRadius(8f)
            .setBlurEnabled(false)
        // Covers the settings while the app is locked and until the lock was checked: the blur lets touches through
        settingsBlock = SettingsBlock(blurView, blurTarget)
        // Out of the Recents screenshot as well, until the first check says that app lock is off
        setRecentsScreenshotProtection(true)
        // Another server's settings can come on screen, with an app lock of their own
        supportFragmentManager.addOnBackStackChangedListener {
            if (appLock.serverChanged) {
                // Out of the Recents screenshot again until that lock was checked, on resume if not now
                setRecentsScreenshotProtection(true)
                if (resumed && !isFinishing) refreshAppLock()
            }
        }

        authenticator = Authenticator(this, ::settingsActivityAuthenticationResult)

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

    override fun onStop() {
        if (pendingAuthenticationSuccess) {
            pendingAuthenticationSuccess = false
            externalAuthCallback = null
            authenticating = false
        }
        super.onStop()
    }

    override fun onPause() {
        resumed = false
        lockCheck?.cancel()
        // With app lock off there is nothing to cover: no input is lost on return, and a screen reader keeps its place
        if (!appLock.knownDisabled) settingsBlock.coverUntilChecked()
        appLock.setActive(false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (pendingAuthenticationSuccess) {
            pendingAuthenticationSuccess = false
            settingsActivityAuthenticationResult(AuthenticationResult.SUCCESS)
        }
        refreshAppLock()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && resumed && !isFinishing) refreshAppLock()
    }

    /** Checks the lock again. Until the result the settings stay as they are, covered or not. */
    private fun refreshAppLock() {
        lockCheck?.cancel()
        lockCheck = lifecycleScope.launch {
            val enabled = appLock.isEnabled()
            setRecentsScreenshotProtection(enabled)

            val locked = enabled && appLock.isLocked()
            ensureActive()
            val focused = hasWindowFocus()
            // Without the focus the app is not marked active, so the lock can set in while the settings are on screen:
            // they stay as they are until the focus comes and the lock is checked again
            if (locked || focused || !enabled) settingsBlock.update(locked)
            if (!focused || isFinishing) return@launch

            if (!locked) {
                appLock.setActive(true)
            } else if (!authenticating) {
                authenticating = true
                authenticator.authenticate(getString(commonR.string.biometric_title))
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!settingsBlock.blocked || event.keyCode == KeyEvent.KEYCODE_BACK) {
            return super.dispatchKeyEvent(event)
        }
        // The focus stays where it is, so keys must not reach it. A key that is taken here is not tried as a shortcut
        // either. System keys such as volume and media are left to Android, except Menu, which would open the
        // toolbar's menu.
        return !event.isSystem || event.keyCode == KeyEvent.KEYCODE_MENU
    }

    private fun settingsActivityAuthenticationResult(result: AuthenticationResult) {
        val isExtAuth = (externalAuthCallback != null)
        Timber.d("settingsActivityAuthenticationResult(): authenticating: $authenticating, externalAuth: $isExtAuth")

        if (result == AuthenticationResult.FAILED) {
            Timber.d("Authentication attempt not recognized, retry allowed")
            return
        }

        if (result == AuthenticationResult.SUCCESS && (!resumed || isFinishing)) {
            // The screen that confirms a device credential covers the settings on older versions of Android, and its
            // result can arrive before they are resumed again: it is applied then, unless they stop first
            if (isFinishing) {
                authenticating = false
                externalAuthCallback = null
            } else {
                pendingAuthenticationSuccess = true
            }
            return
        }

        externalAuthCallback?.let {
            if (it(result)) {
                externalAuthCallback = null
            }
        }

        if (authenticating) {
            authenticating = false
            when (result) {
                AuthenticationResult.SUCCESS -> {
                    Timber.d("Authentication successful, unlocking app")
                    lockCheck?.cancel()
                    settingsBlock.update(locked = false)
                    appLock.setActive(true)
                }

                AuthenticationResult.CANCELED -> {
                    Timber.d("Authentication canceled by user, closing activity")
                    finishAffinity()
                }

                AuthenticationResult.ERROR -> Timber.d("Authentication error, prompt dismissed")

                AuthenticationResult.FAILED -> Unit
            }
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

    fun requestAuthentication(title: String, callback: (AuthenticationResult) -> Boolean): Boolean {
        return if (BiometricManager.from(this).canAuthenticate(Authenticator.AUTH_TYPES) !=
            BiometricManager.BIOMETRIC_SUCCESS
        ) {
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

package io.homeassistant.companion.android.calendar

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.BaseActivity
import io.homeassistant.companion.android.authenticator.Authenticator
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.util.setRecentsScreenshotProtection
import java.time.ZoneId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Handles the `ACTION_INSERT` calendar intents other apps send to add an event, letting the user
 * add it to a Home Assistant calendar instead. Reached through the `CalendarInsertIntentActivity`
 * alias, which the user enables in settings.
 *
 * Other apps open this screen directly, so it applies app lock itself: the content stays hidden
 * until the user authenticates.
 */
@AndroidEntryPoint
class CalendarEventActivity : BaseActivity() {

    private val viewModel: CalendarEventViewModel by viewModels()
    private val appLockViewModel: CalendarAppLockViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent.action != Intent.ACTION_INSERT) {
            finish()
            return
        }
        viewModel.onIntentReceived(intent.toCalendarInsertRequest(), ZoneId.systemDefault())
        observeAppLock()

        setContent {
            HATheme {
                val lockState by appLockViewModel.lockState.collectAsStateWithLifecycle()
                if (lockState == CalendarLockState.Unlocked) {
                    CalendarEventScreen(
                        viewModel = viewModel,
                        onEventAdded = ::onEventAdded,
                        onClose = ::finish,
                    )
                } else {
                    Box(Modifier.fillMaxSize().background(LocalHAColorScheme.current.colorSurfaceDefault))
                }
                AppLockEffect(
                    isLocked = lockState == CalendarLockState.Locked,
                    onAuthSucceeded = appLockViewModel::onAuthenticated,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        appLockViewModel.refreshLockState()
    }

    override fun onStop() {
        super.onStop()
        appLockViewModel.onAppPaused()
    }

    /** Checks the lock again whenever the event is sent to another server. */
    private fun observeAppLock() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState
                    .map { it.selectedServerId }
                    .distinctUntilChanged()
                    .collect(appLockViewModel::onServerSelected)
            }
        }
        lifecycleScope.launch {
            appLockViewModel.isAppLockEnabled.collect(::setRecentsScreenshotProtection)
        }
    }

    private fun onEventAdded(calendarName: String) {
        // The screen closes right away, so a Toast is the only feedback that outlives it
        Toast.makeText(this, getString(commonR.string.calendar_event_added, calendarName), Toast.LENGTH_SHORT).show()
        setResult(Activity.RESULT_OK)
        finish()
    }
}

/**
 * Shows the system authentication prompt while [isLocked]. Calls [onAuthSucceeded] once the user
 * authenticates, and closes the screen when the prompt is canceled or fails.
 */
@Composable
private fun AppLockEffect(isLocked: Boolean, onAuthSucceeded: () -> Unit) {
    val activity = LocalActivity.current as? FragmentActivity ?: return
    val biometricTitle = stringResource(commonR.string.biometric_title)
    val authenticator = remember {
        Authenticator(activity) { result ->
            when (result) {
                AuthenticationResult.ERROR, AuthenticationResult.CANCELED -> activity.finish()
                AuthenticationResult.SUCCESS -> onAuthSucceeded()
                AuthenticationResult.FAILED -> Unit
            }
        }
    }

    LaunchedEffect(isLocked) {
        if (isLocked) {
            authenticator.authenticate(biometricTitle)
        }
    }
}

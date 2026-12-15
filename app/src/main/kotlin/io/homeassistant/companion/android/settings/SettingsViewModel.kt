package io.homeassistant.companion.android.settings

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.applock.AppLockUiState
import io.homeassistant.companion.android.common.data.servers.ServerManager
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel shared between [SettingsActivity] and its fragments to drive app lock state.
 *
 * The fire-and-forget [setAppActive] uses [viewModelScope] so the write completes even
 * when the calling Activity/Fragment lifecycle scope is cancelled (e.g. on pause/stop),
 * which is critical to ensure the next launch sees the correct lock state. A write that has
 * started also completes when this ViewModel is cleared, as it is when the settings are closed.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(private val appLockStateManager: AppLockStateManager) : ViewModel() {

    private var activeWrite: Job? = null
    private var visibleServerId: Int? = null

    private val _appLockState = MutableStateFlow<AppLockUiState>(AppLockUiState.Unknown)
    internal val appLockState: StateFlow<AppLockUiState> = _appLockState.asStateFlow()

    // Protect Recents until app lock is known to be off for both the active and visible servers.
    private val _isAppLockEnabled = MutableStateFlow(true)
    internal val isAppLockEnabled: StateFlow<Boolean> = _isAppLockEnabled.asStateFlow()

    /** Returns whether navigating to or from a server's settings requires a new lock check. */
    @MainThread
    internal fun updateVisibleServer(serverId: Int?): Boolean {
        if (visibleServerId == serverId) return false
        visibleServerId = serverId
        _isAppLockEnabled.value = true
        _appLockState.value = AppLockUiState.Unknown
        return true
    }

    /** Checks both servers. Window focus can change during the reads, so query it only when they finish. */
    @MainThread
    internal suspend fun refreshAppLockState(canActivate: () -> Boolean) {
        val serverId = visibleServerId
        val enabled =
            (serverId != null && isAppLockEnabled(serverId)) || isAppLockEnabled(ServerManager.SERVER_ID_ACTIVE)
        // The manager can return false for a cancelled read.
        currentCoroutineContext().ensureActive()
        if (enabled && !isAppLockEnabled.value) _appLockState.value = AppLockUiState.Unknown
        _isAppLockEnabled.value = enabled

        val locked =
            enabled && ((serverId != null && isAppLocked(serverId)) || isAppLocked(ServerManager.SERVER_ID_ACTIVE))
        currentCoroutineContext().ensureActive()
        // Until the window has focus the session can still expire behind another screen.
        when {
            locked -> _appLockState.value = AppLockUiState.Locked
            canActivate() -> onAuthenticated()
            !enabled -> _appLockState.value = AppLockUiState.Unlocked
        }
    }

    /** Keeps the settings covered on return unless both servers have app lock turned off. */
    @MainThread
    internal fun onAppPaused() {
        if (isAppLockEnabled.value && appLockState.value is AppLockUiState.Unlocked) {
            _appLockState.value = AppLockUiState.Unknown
        }
        setServersActive(active = false)
    }

    /** Opens the session after a successful check or authentication. */
    @MainThread
    internal fun onAuthenticated() {
        setServersActive(active = true)
        _appLockState.value = AppLockUiState.Unlocked
    }

    private fun setServersActive(active: Boolean) {
        visibleServerId?.let { setAppActive(it, active) }
        setAppActive(ServerManager.SERVER_ID_ACTIVE, active)
    }

    /** Applies foreground transitions in the order the activity reports them. */
    @MainThread
    fun setAppActive(serverId: Int?, active: Boolean) {
        val previousWrite = activeWrite
        activeWrite = viewModelScope.launch {
            withContext(NonCancellable) {
                previousWrite?.join()
                appLockStateManager.setAppActive(serverId, active)
            }
        }
    }

    /** Reads the lock after the most recent foreground transition has been recorded. */
    @MainThread
    suspend fun isAppLocked(serverId: Int?): Boolean {
        activeWrite?.join()
        return appLockStateManager.isAppLocked(serverId)
    }

    /** Returns the lock preference regardless of whether the session has expired. */
    suspend fun isAppLockEnabled(serverId: Int?): Boolean = appLockStateManager.isAppLockEnabled(serverId)
}

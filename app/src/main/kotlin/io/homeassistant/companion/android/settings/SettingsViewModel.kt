package io.homeassistant.companion.android.settings

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.applock.AppLockUiState
import io.homeassistant.companion.android.common.data.servers.ServerManager
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel shared between [SettingsActivity] and its fragments to drive app lock state.
 *
 * The fire-and-forget [setAppActive] uses [viewModelScope] so the write completes even
 * when the calling Activity/Fragment lifecycle scope is cancelled (e.g. on pause/stop),
 * which is critical to ensure the next launch sees the correct lock state. A started write
 * also finishes if this ViewModel is cleared when Settings closes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SettingsViewModel @Inject constructor(private val appLockStateManager: AppLockStateManager) : ViewModel() {

    private var activeWrite: Job? = null
    private val visibleServerId = MutableStateFlow<Int?>(null)
    private var paused = false
    private var activeRefreshCount = 0
    private var lockSettingRevision = 0

    private val _appLockState = MutableStateFlow<AppLockUiState>(AppLockUiState.Unknown)
    internal val appLockState: StateFlow<AppLockUiState> = _appLockState.asStateFlow()

    // Protect Recents until app lock is known to be off for both the active and visible servers.
    private val _isAppLockEnabled = MutableStateFlow(true)
    internal val isAppLockEnabled: StateFlow<Boolean> = _isAppLockEnabled.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                appLockStateManager.isAppLockEnabledFlow(),
                visibleServerId.flatMapLatest { serverId ->
                    if (serverId == null) flowOf(false) else appLockStateManager.isAppLockEnabledFlow(serverId)
                },
            ) { activeEnabled, visibleEnabled ->
                activeEnabled || visibleEnabled
            }.onEach {
                lockSettingRevision++
            }.distinctUntilChanged().collect { enabled ->
                _isAppLockEnabled.value = enabled
                if (enabled && (paused || activeRefreshCount > 0)) {
                    coverIfUnlocked()
                }
            }
        }
    }

    /**
     * Records the server currently shown in [io.homeassistant.companion.android.settings.server.ServerSettingsFragment]
     * and returns whether the target server changed, requiring a new lock check.
     */
    @MainThread
    internal fun updateVisibleServer(serverId: Int?, onServerDeparted: (Int) -> Unit = {}): Boolean {
        val previous = visibleServerId.value
        if (previous == serverId) return false
        visibleServerId.value = serverId
        if (previous != null) onServerDeparted(previous)
        _isAppLockEnabled.value = true
        _appLockState.value = AppLockUiState.Unknown
        return true
    }

    /**
     * Refreshes [isAppLockEnabled] and [appLockState] for both the active and visible servers.
     * Window focus can change while the reads suspend, so [canActivate] is queried once they complete.
     */
    @MainThread
    internal suspend fun refreshAppLockState(canActivate: () -> Boolean) {
        paused = false
        if (_isAppLockEnabled.value) coverIfUnlocked()
        activeRefreshCount++
        try {
            var enabled = false
            var locked = false
            do {
                val revision = lockSettingRevision
                val targets = listOfNotNull(visibleServerId.value, ServerManager.SERVER_ID_ACTIVE)
                enabled = targets.any { isAppLockEnabled(it) }
                currentCoroutineContext().ensureActive()
                if (revision != lockSettingRevision) continue
                if (enabled) coverIfUnlocked()
                _isAppLockEnabled.value = enabled

                locked = targets.any { isAppLocked(it) }
                currentCoroutineContext().ensureActive()
                if (locked) {
                    enabled = true
                    _isAppLockEnabled.value = true
                }
            } while (revision != lockSettingRevision)

            when {
                locked -> _appLockState.value = AppLockUiState.Locked
                canActivate() -> onAuthenticated()
                !enabled -> _appLockState.value = AppLockUiState.Unlocked
                _appLockState.value is AppLockUiState.Locked -> _appLockState.value = AppLockUiState.Unknown
            }
        } finally {
            activeRefreshCount--
        }
    }

    /** Marks both servers inactive and covers Settings on return unless app lock is known to be off. */
    @MainThread
    internal fun onAppPaused() {
        paused = true
        if (_isAppLockEnabled.value) coverIfUnlocked()
        setServersActive(active = false)
    }

    private fun coverIfUnlocked() {
        if (_appLockState.value is AppLockUiState.Unlocked) {
            _appLockState.value = AppLockUiState.Unknown
        }
    }

    /** Marks both servers active and uncovers Settings after authentication or an unlocked focused check. */
    @MainThread
    internal fun onAuthenticated() {
        paused = false
        setServersActive(active = true)
        _appLockState.value = AppLockUiState.Unlocked
    }

    /** Deactivates a departing secondary server strictly after any pending activation writes complete. */
    @MainThread
    internal fun deactivateIfNotActive(serverId: Int, isSecondary: suspend () -> Boolean) {
        val previousWrite = activeWrite
        activeWrite = viewModelScope.launch {
            withContext(NonCancellable) {
                previousWrite?.join()
                if (isSecondary()) {
                    appLockStateManager.setAppActive(serverId, active = false)
                }
            }
        }
    }

    private fun setServersActive(active: Boolean) {
        visibleServerId.value?.let { setAppActive(it, active) }
        setAppActive(ServerManager.SERVER_ID_ACTIVE, active)
    }

    /** Applies foreground transitions in call order without dropping an in-flight write on clearance. */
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

    /** Returns whether [serverId] is locked after any pending foreground transition finishes. */
    @MainThread
    suspend fun isAppLocked(serverId: Int?): Boolean {
        activeWrite?.join()
        return appLockStateManager.isAppLocked(serverId)
    }

    /** Returns whether app lock is enabled for [serverId]. */
    suspend fun isAppLockEnabled(serverId: Int?): Boolean = appLockStateManager.isAppLockEnabled(serverId)
}

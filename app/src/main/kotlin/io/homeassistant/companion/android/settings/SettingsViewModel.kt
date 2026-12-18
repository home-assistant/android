package io.homeassistant.companion.android.settings

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.applock.AppLockUiState
import io.homeassistant.companion.android.applock.SettingsLock
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

/** Coordinates app lock for Settings and its currently visible server. */
@HiltViewModel
class SettingsViewModel @Inject constructor(private val appLockStateManager: AppLockStateManager) : ViewModel() {
    private val visibleServerId = MutableStateFlow<Int?>(null)
    private var checkedLock: SettingsLock? = null
    private val owner = AppLockStateManager.Owner()
    private var revision: Long? = null
    private var pendingServerId: Int? = null
    private var foregroundServers = emptySet<Int>()

    @OptIn(ExperimentalCoroutinesApi::class)
    internal val lockSettings = visibleServerId.flatMapLatest(appLockStateManager::settingsLockFlow)

    private val _appLockState = MutableStateFlow<AppLockUiState>(AppLockUiState.Unknown)
    internal val appLockState: StateFlow<AppLockUiState> = _appLockState.asStateFlow()

    private val _requiresAppLockProtection = MutableStateFlow(true)
    internal val requiresAppLockProtection: StateFlow<Boolean> = _requiresAppLockProtection.asStateFlow()

    /** Preserve focus when navigating between screens that have already passed the server check. */
    @MainThread
    internal fun updateVisibleServer(serverId: Int?): Boolean {
        if (visibleServerId.value == serverId) return false
        pendingServerId = null
        visibleServerId.value = serverId
        val previous = checkedLock
        val retained = foregroundServers.intersect(setOfNotNull(previous?.activeId, serverId))
        setForegroundServers(retained)
        if (previous == null || serverId != null && serverId !in retained) {
            invalidateLock()
        } else {
            checkedLock = previous.copy(visibleId = serverId, visibleEnabled = false)
            _requiresAppLockProtection.value =
                previous.activeEnabled ||
                serverId != null &&
                serverId != previous.activeId
        }
        return true
    }

    /** Keep focus when protection decreases. An observer alone must never unlock a covered screen. */
    @MainThread
    internal fun onLockSettingsChanged(settings: SettingsLock): Boolean {
        if (settings.visibleId != visibleServerId.value || settings == checkedLock) return false
        if (settings.needsCover(checkedLock, foregroundServers)) invalidateLock()
        return true
    }

    init {
        addCloseable { setForegroundServers(emptySet()) }
    }

    /** Cover a returning window before a changed preference reaches its observer. */
    @MainThread
    internal fun invalidateStaleLock() {
        // A locked window stays locked, so a prompt cancelled meanwhile still offers the retry dialog.
        if (revision == null || revision != appLockStateManager.changes.current) invalidateLock(keepLocked = true)
    }

    private fun invalidateLock(keepLocked: Boolean = false) {
        checkedLock = null
        _requiresAppLockProtection.value = true
        if (!keepLocked || _appLockState.value !is AppLockUiState.Locked) _appLockState.value = AppLockUiState.Unknown
    }

    /**
     * Check the preferences and sessions against the same revision, including changes during a suspended read.
     *
     * Like the rest of the app, a focused Settings window holds a session for its servers even while app lock is off.
     * App lock turned on while Settings are open therefore applies once they have been left for the session timeout.
     */
    @MainThread
    internal suspend fun refreshAppLockState(canActivate: () -> Boolean) {
        while (true) {
            val version = appLockStateManager.changes.awaitStable()
            val settings = appLockStateManager.readSettingsLock(visibleServerId.value)
            currentCoroutineContext().ensureActive()
            if (settings.enabled) {
                _requiresAppLockProtection.value = true
                // A locked window stays locked while it is checked again, see invalidateStaleLock.
                val wasLocked = _appLockState.value is AppLockUiState.Locked
                if (!wasLocked && settings.needsCover(checkedLock, foregroundServers)) {
                    _appLockState.value = AppLockUiState.Unknown
                }
            }
            val locked = settings.enabled && settings.serverIds.any { appLockStateManager.isAppLocked(it) }
            currentCoroutineContext().ensureActive()
            // Check after the focus callback too. A write to an unrelated server need not emit a new policy.
            val activate = !locked && canActivate()
            if (version != appLockStateManager.changes.current) continue
            revision = version
            checkedLock = settings
            _requiresAppLockProtection.value = settings.enabled
            if (!activate) {
                _appLockState.value = _appLockState.value.afterCheck(locked, settings.enabled)
                return
            }
            if (onAuthenticated()) return
        }
    }

    /** Close exactly the sessions this window opened. */
    @MainThread
    internal fun onAppPaused() {
        pendingServerId = null
        if (requiresAppLockProtection.value && appLockState.value is AppLockUiState.Unlocked) {
            _appLockState.value = AppLockUiState.Unknown
        }
        // A lock write whose observer has not run yet must still keep the window out of Recents.
        // It is not covered for that alone: the write can be unrelated, and the observer covers it if needed.
        if (revision != appLockStateManager.changes.current) _requiresAppLockProtection.value = true
        setForegroundServers(emptySet())
    }

    /** Only accept a prompt for the policy and servers it was shown for. */
    @MainThread
    internal fun onAuthenticated(expected: SettingsLock? = checkedLock): Boolean {
        val settings = checkedLock
        if (settings == null || settings != expected || revision != appLockStateManager.changes.current) return false
        setForegroundServers(settings.serverIds + setOfNotNull(pendingServerId))
        _appLockState.value = AppLockUiState.Unlocked
        return true
    }

    internal val promptTarget: SettingsLock? get() = checkedLock

    /** The user just authenticated the server before enabling its switch. */
    @MainThread
    internal fun onLockEnabled(serverId: Int) {
        // A full-screen PIN challenge can outlive the last check, but not the server it was shown for.
        if (serverId != visibleServerId.value) return
        setForegroundServers(foregroundServers + serverId)
        _requiresAppLockProtection.value = true
    }

    /** Include a newly authenticated server even if Settings pauses before its fragment is attached. */
    @MainThread
    internal fun openServerSettings(serverId: Int) {
        // A focus refresh can run before FragmentManager commits the new back stack entry.
        pendingServerId = serverId
        setForegroundServers(foregroundServers + serverId)
    }

    private fun setForegroundServers(servers: Set<Int>) {
        if (foregroundServers == servers) return
        foregroundServers = servers
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            appLockStateManager.setSessions(owner, servers)
        }
    }

    /** Retry a server selection if its lock could have changed during the session check. */
    suspend fun isAppLocked(serverId: Int): Boolean {
        val changes = appLockStateManager.changes
        while (true) {
            val version = changes.awaitStable()
            val locked = appLockStateManager.isAppLocked(serverId)
            currentCoroutineContext().ensureActive()
            if (version == changes.current) return locked
        }
    }
}

private suspend fun AppLockStateManager.readSettingsLock(visible: Int?): SettingsLock {
    val active = activeServerId()
    return SettingsLock(
        activeId = active,
        visibleId = visible,
        activeEnabled = active != null && isAppLockEnabled(active),
        visibleEnabled = visible != null && visible != active && isAppLockEnabled(visible),
    )
}

private fun SettingsLock.needsCover(previous: SettingsLock?, foregroundServers: Set<Int>): Boolean {
    if (previous == null) return true
    val visibleSession = visibleId in foregroundServers
    val activeSwitch = activeId == visibleId && visibleSession
    val activeIncreased = activeEnabled && !previous.activeEnabled && !activeSwitch
    val visibleIncreased = visibleEnabled && !previous.visibleEnabled && !visibleSession
    return activeId != previous.activeId || activeIncreased || visibleIncreased
}

/** The state after a check that cannot open a session yet. */
private fun AppLockUiState.afterCheck(locked: Boolean, enabled: Boolean): AppLockUiState = when {
    locked -> AppLockUiState.Locked
    !enabled -> AppLockUiState.Unlocked
    // No prompt is needed any more, but opening a session waits for the window focus.
    this is AppLockUiState.Locked -> AppLockUiState.Unknown
    else -> this
}

package io.homeassistant.companion.android.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.applock.AppLockStateManager
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Whether the calendar screen may show its content, according to app lock. */
internal sealed interface CalendarLockState {
    /** The lock state is not known yet, the content stays hidden. */
    data object Checking : CalendarLockState

    /** The user has to authenticate before seeing the content. */
    data object Locked : CalendarLockState

    /** The content can be shown. */
    data object Unlocked : CalendarLockState
}

/**
 * Applies app lock to the calendar screen, which other apps can open without going through the
 * main screen. The lock is checked for the active server and for the server receiving the event,
 * as either can have app lock turned on.
 */
@HiltViewModel
internal class CalendarAppLockViewModel @Inject constructor(private val appLockStateManager: AppLockStateManager) :
    ViewModel() {

    private val _lockState = MutableStateFlow<CalendarLockState>(CalendarLockState.Checking)

    /** Whether the content can be shown or authentication is needed first. */
    val lockState: StateFlow<CalendarLockState> = _lockState.asStateFlow()

    private val _isAppLockEnabled = MutableStateFlow(false)

    /** Whether app lock is turned on for one of the servers, so the content must stay out of Recents. */
    val isAppLockEnabled: StateFlow<Boolean> = _isAppLockEnabled.asStateFlow()

    private var serverId: Int? = null

    /** Checks the lock again for [serverId], the server the event is now added to. */
    fun onServerSelected(serverId: Int?) {
        this.serverId = serverId
        refreshLockState()
    }

    /** Checks whether the app is locked, for example when the screen becomes visible again. */
    fun refreshLockState() {
        viewModelScope.launch {
            val servers = serverIds()
            _isAppLockEnabled.value = servers.any { appLockStateManager.isAppLockEnabled(it) }
            _lockState.value = if (servers.any { appLockStateManager.isAppLocked(it) }) {
                CalendarLockState.Locked
            } else {
                CalendarLockState.Unlocked
            }
        }
    }

    /** Marks the app active after a successful authentication and shows the content. */
    fun onAuthenticated() {
        viewModelScope.launch {
            serverIds().forEach { appLockStateManager.setAppActive(serverId = it, active = true) }
            _lockState.value = CalendarLockState.Unlocked
        }
    }

    /** Marks the app inactive, so the lock timeout starts when the screen leaves the foreground. */
    fun onAppPaused() {
        viewModelScope.launch {
            serverIds().forEach { appLockStateManager.setAppActive(serverId = it, active = false) }
        }
    }

    /** The servers to check, where `null` stands for the active server. */
    private fun serverIds(): Set<Int?> = setOf(null, serverId)
}

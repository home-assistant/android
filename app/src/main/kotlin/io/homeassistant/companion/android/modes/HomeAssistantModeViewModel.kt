package io.homeassistant.companion.android.modes

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.modes.HomeAssistantModeManager
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val PENDING_MODE_CHANGE = "pending_mode_change"

/** Keeps the mode setting in sync with Android and remembers changes awaiting Do Not Disturb access. */
@HiltViewModel
internal class HomeAssistantModeViewModel @Inject constructor(
    private val modeManager: HomeAssistantModeManager,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    data class Display(val checked: Boolean, @param:StringRes val summary: Int, val updating: Boolean = false)

    sealed interface Action {
        data object RequestAccess : Action
        data class ShowMessage(@param:StringRes val message: Int) : Action
    }

    private val mutex = Mutex()
    private val _display = MutableStateFlow<Display?>(null)
    val display = _display.asStateFlow()
    val supported = modeManager.isSupported()

    /** Reads Android's current state and applies a pending change once the settings are unlocked again. */
    suspend fun onForegroundUnlocked(): Action? = mutex.withLock {
        if (!supported) return@withLock null
        val pending = savedStateHandle.get<Boolean>(PENDING_MODE_CHANGE)
        val action = if (pending != null && modeManager.hasAccess()) {
            applyChange(pending)
        } else {
            refreshDisplay()
            null
        }
        // Keep the request if the screen left the foreground before the change finished.
        savedStateHandle.remove<Boolean>(PENDING_MODE_CHANGE)
        action
    }

    /** Changes the mode or requests access first. */
    suspend fun onToggle(add: Boolean): Action? = mutex.withLock {
        val current = _display.value ?: return@withLock null
        if (savedStateHandle.contains(PENDING_MODE_CHANGE) || add == current.checked) return@withLock null
        _display.value = current.copy(updating = true)
        try {
            if (modeManager.hasAccess()) {
                applyChange(add)
            } else {
                savedStateHandle[PENDING_MODE_CHANGE] = add
                Action.RequestAccess
            }
        } finally {
            _display.value = _display.value?.copy(updating = false)
        }
    }

    /** Drops a pending change when Android's access screen could not be opened. */
    fun onAccessScreenUnavailable() {
        savedStateHandle.remove<Boolean>(PENDING_MODE_CHANGE)
    }

    private suspend fun applyChange(add: Boolean): Action? {
        val changed = if (add) modeManager.add() else modeManager.remove()
        refreshDisplay()
        if (changed) return null
        val message = if (add) {
            commonR.string.home_assistant_mode_add_failed
        } else {
            commonR.string.home_assistant_mode_remove_failed
        }
        return Action.ShowMessage(message)
    }

    private suspend fun refreshDisplay() {
        val state = modeManager.getState()
        val hasAccess = state != null || modeManager.hasAccess()
        _display.value = Display(
            checked = state?.added == true,
            summary = if (hasAccess) {
                commonR.string.home_assistant_mode_summary
            } else {
                commonR.string.home_assistant_mode_summary_no_access
            },
        )
    }
}

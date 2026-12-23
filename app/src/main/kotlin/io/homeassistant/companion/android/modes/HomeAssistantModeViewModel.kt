package io.homeassistant.companion.android.modes

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.modes.HomeAssistantModeManager
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val PENDING_MODE_CHANGE = "pending_mode_change"

/** Keeps the mode setting in sync with Android and remembers changes awaiting Do Not Disturb access. */
@HiltViewModel
internal class HomeAssistantModeViewModel @Inject constructor(
    private val modeManager: HomeAssistantModeManager,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    /** What the screen shows. */
    sealed interface UiState {
        /** The state of the mode is not read yet. */
        data object Loading : UiState

        /**
         * The switch of the mode.
         *
         * @property checked whether the mode is in Android's Modes
         * @property summary the text below the switch
         * @property updating whether a change is being made, during which the switch is unavailable
         */
        data class Content(val checked: Boolean, @param:StringRes val summary: Int, val updating: Boolean = false) :
            UiState
    }

    /**
     * What the screen has to do once, after a change or a read.
     *
     * Returned to the caller instead of sent as an event, so that no action waits for a screen that comes later: the
     * screen that asked acts on it only while it is in the foreground, and drops it otherwise.
     */
    sealed interface Action {
        /** Open Android's screen to grant Do Not Disturb access. */
        data object RequestAccess : Action

        /** Show [message] to the user. */
        data class ShowMessage(@param:StringRes val message: Int) : Action
    }

    private val mutex = Mutex()
    private val _uiState = MutableStateFlow<UiState>(UiState.Loading)

    /** What the screen shows: [UiState.Loading] until [onForegroundUnlocked] read the mode for the first time. */
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    /** Whether this device has the mode at all, see [HomeAssistantModeManager.isSupported]. */
    val supported = modeManager.isSupported()

    /** Reads Android's current state and applies a pending change once the settings are unlocked again. */
    suspend fun onForegroundUnlocked(): Action? = mutex.withLock {
        if (!supported) return@withLock null
        val pending = savedStateHandle.get<Boolean>(PENDING_MODE_CHANGE)
        if (pending != null && modeManager.hasAccess()) {
            // Android finishes a change it has started. So the request is used up before the change starts, and the
            // change is not cancelled: a screen that leaves meanwhile must not make it a second time on return.
            withContext(NonCancellable) {
                savedStateHandle.remove<Boolean>(PENDING_MODE_CHANGE)
                _uiState.update { (it as? UiState.Content)?.copy(updating = true) ?: it }
                applyChange(pending)
            }
        } else {
            // The user came back without granting the access. Not reached, so the request is kept, if the screen
            // left the foreground before the access was read.
            savedStateHandle.remove<Boolean>(PENDING_MODE_CHANGE)
            refreshDisplay()
            null
        }
    }

    /** Changes the mode or requests access first. */
    suspend fun onToggle(add: Boolean): Action? = mutex.withLock {
        val current = _uiState.value as? UiState.Content ?: return@withLock null
        if (savedStateHandle.contains(PENDING_MODE_CHANGE) || add == current.checked) return@withLock null
        _uiState.value = current.copy(updating = true)
        try {
            if (modeManager.hasAccess()) {
                applyChange(add)
            } else {
                savedStateHandle[PENDING_MODE_CHANGE] = add
                Action.RequestAccess
            }
        } finally {
            _uiState.update { (it as? UiState.Content)?.copy(updating = false) ?: it }
        }
    }

    /** Drops a pending change when Android's access screen could not be opened. */
    fun onAccessScreenUnavailable() {
        savedStateHandle.remove<Boolean>(PENDING_MODE_CHANGE)
    }

    private suspend fun applyChange(add: Boolean): Action? {
        val changed = if (add) modeManager.add() else modeManager.remove()
        val state = refreshDisplay(confirmedAdded = if (changed) add else null)
        // What Android says about the mode afterwards decides, for example when it was removed there at the same
        // moment. The result of the change only counts if that cannot be read.
        val done = if (state != null) state.added == add else changed
        if (done) return null
        val message = if (add) {
            commonR.string.home_assistant_mode_add_failed
        } else {
            commonR.string.home_assistant_mode_remove_failed
        }
        return Action.ShowMessage(message)
    }

    /** @return the state the switch now shows, `null` if it could not be read */
    private suspend fun refreshDisplay(confirmedAdded: Boolean? = null): HomeAssistantModeManager.State? {
        val state = modeManager.getState()
        val hasAccess = state != null || modeManager.hasAccess()
        // A failed read does not mean the mode disappeared. Keep the last confirmed value while access remains.
        val added = state?.added ?: confirmedAdded ?: (uiState.value as? UiState.Content)?.checked
        _uiState.value = UiState.Content(
            checked = hasAccess && added == true,
            summary = if (hasAccess) {
                commonR.string.home_assistant_mode_summary
            } else {
                commonR.string.home_assistant_mode_summary_no_access
            },
        )
        return state
    }
}

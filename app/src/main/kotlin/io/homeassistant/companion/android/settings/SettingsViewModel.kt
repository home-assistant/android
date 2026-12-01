package io.homeassistant.companion.android.settings

import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.applock.AppLockStateManager
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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

    suspend fun isAppLockEnabled(serverId: Int?): Boolean = appLockStateManager.isAppLockEnabled(serverId)
}

package io.homeassistant.companion.android.reauthentication

import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import androidx.work.WorkManager
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.util.ResyncRegistrationWorker.Companion.enqueueResyncRegistration
import io.homeassistant.companion.android.reauthentication.navigation.ReauthenticationRoute
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

internal sealed interface ReauthenticationNavigationEvent {
    /** The server has a new session and can be used again. */
    data object Reauthenticated : ReauthenticationNavigationEvent

    /** Logging in again failed, [messageRes] tells the user why. The login page is shown again. */
    data class Error(@param:StringRes val messageRes: Int) : ReauthenticationNavigationEvent
}

/** Logs in again to an existing server once the user went through the authentication flow. */
@HiltViewModel
internal class ReauthenticationViewModel @VisibleForTesting constructor(
    private val serverId: Int,
    private val reauthenticateServer: ReauthenticateServerUseCase,
    private val workManager: WorkManager,
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        reauthenticateServer: ReauthenticateServerUseCase,
        workManager: WorkManager,
    ) : this(
        savedStateHandle.toRoute<ReauthenticationRoute>().serverId,
        reauthenticateServer,
        workManager,
    )

    private val _navigationEventsFlow = Channel<ReauthenticationNavigationEvent>(Channel.BUFFERED)
    val navigationEventsFlow = _navigationEventsFlow.receiveAsFlow()

    private val _isReauthenticatingFlow = MutableStateFlow(false)

    /** Whether the authorization code is being exchanged for a session. */
    val isReauthenticatingFlow: StateFlow<Boolean> = _isReauthenticatingFlow.asStateFlow()

    /**
     * Called when the user completed the authentication flow.
     *
     * @param url The URL the authorization code was issued by
     * @param authCode The code returned by Home Assistant
     */
    fun onAuthenticated(url: String, authCode: String) {
        if (_isReauthenticatingFlow.value) return
        _isReauthenticatingFlow.value = true
        viewModelScope.launch {
            val event = when (reauthenticateServer(serverId, url, authCode)) {
                ReauthenticationResult.Success -> ReauthenticationNavigationEvent.Reauthenticated

                ReauthenticationResult.DifferentUser ->
                    ReauthenticationNavigationEvent.Error(commonR.string.reauthentication_different_user)

                ReauthenticationResult.Failed ->
                    ReauthenticationNavigationEvent.Error(commonR.string.reauthentication_failed)
            }
            when (event) {
                // The registration can have been removed along with the session
                ReauthenticationNavigationEvent.Reauthenticated -> workManager.enqueueResyncRegistration()

                // Brings the login page back so the user can try again
                is ReauthenticationNavigationEvent.Error -> _isReauthenticatingFlow.value = false
            }
            _navigationEventsFlow.send(event)
        }
    }
}

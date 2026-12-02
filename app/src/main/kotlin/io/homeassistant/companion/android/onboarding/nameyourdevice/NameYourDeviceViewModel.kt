package io.homeassistant.companion.android.onboarding.nameyourdevice

import android.os.Build
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.authentication.ServerRegistrationRepository
import io.homeassistant.companion.android.common.data.integration.DeviceRegistration
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.AppVersion
import io.homeassistant.companion.android.common.util.MessagingTokenProvider
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.TemporaryServer
import io.homeassistant.companion.android.onboarding.nameyourdevice.navigation.NameYourDeviceRoute
import io.homeassistant.companion.android.util.hasSameOrigin
import io.homeassistant.companion.android.util.isPubliclyAccessible
import java.net.URL
import javax.inject.Inject
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException
import timber.log.Timber

internal sealed interface NameYourDeviceNavigationEvent {

    /**
     * Represents the navigation event that is triggered when the device name is saved.
     *
     * @param serverId The ID of the server for which the device name was saved.
     * @param hasPlainTextAccess Boolean that defines if the server has a plain text URL.
     * @param isPubliclyAccessible Boolean that defines if the server is publicly accessible.
     */
    data class DeviceNameSaved(val serverId: Int, val hasPlainTextAccess: Boolean, val isPubliclyAccessible: Boolean) :
        NameYourDeviceNavigationEvent

    data class Error(@StringRes val messageRes: Int) : NameYourDeviceNavigationEvent
}

/**
 * ViewModel for the Name Your Device screen during phone/tablet onboarding.
 *
 * **Note:** This ViewModel is NOT used during Wear OS onboarding. The Wear onboarding flow
 * uses the screen without this view model since it handles device naming differently, as it returns the result
 * directly to the phone app via [io.homeassistant.companion.android.onboarding.WearOnboardApp.Output].
 */
@HiltViewModel
internal class NameYourDeviceViewModel @VisibleForTesting constructor(
    private val route: NameYourDeviceRoute,
    private val serverManager: ServerManager,
    private val serverRegistrationRepository: ServerRegistrationRepository,
    private val appVersion: AppVersion,
    private val messagingTokenProvider: MessagingTokenProvider,
    defaultName: String = Build.MODEL,
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        serverManager: ServerManager,
        serverRegistrationRepository: ServerRegistrationRepository,
        appVersion: AppVersion,
        messagingTokenProvider: MessagingTokenProvider,
    ) : this(
        savedStateHandle.toRoute<NameYourDeviceRoute>(),
        serverManager,
        serverRegistrationRepository,
        appVersion,
        messagingTokenProvider,
    )

    private val _navigationEventsFlow = Channel<NameYourDeviceNavigationEvent>(Channel.BUFFERED)
    val navigationEventsFlow = _navigationEventsFlow.receiveAsFlow()

    private val _deviceNameFlow = MutableStateFlow(defaultName)
    val deviceNameFlow = _deviceNameFlow.asStateFlow()

    private val _isValidNameFlow = MutableStateFlow(isValidName(deviceNameFlow.value))
    val isValidNameFlow = _isValidNameFlow.asStateFlow()
    private val _isSavingFlow = MutableStateFlow(false)
    val isSavingFlow = _isSavingFlow.asStateFlow()
    val isSaveClickableFlow = combine(isSavingFlow, isValidNameFlow) { isSaving, isValidName ->
        !isSaving && isValidName
    }

    private var userEditedDeviceName = false
    private var matchedRestoredServer: Server? = null

    init {
        viewModelScope.launch {
            val restoredServer = serverManager.findRestorableServer(route.url)
            matchedRestoredServer = restoredServer
            val restoredName = restoredServer?.deviceName?.takeIf { it.isNotBlank() }
            if (restoredName != null && !userEditedDeviceName) {
                _deviceNameFlow.value = restoredName
                validateName(restoredName)
            }
        }
    }

    fun onDeviceNameChange(name: String) {
        userEditedDeviceName = true
        _deviceNameFlow.update { name }
        validateName(name)
    }

    fun onSaveClick() {
        viewModelScope.launch {
            try {
                _isSavingFlow.emit(true)
                val url = route.url
                val hasPlainTextAccess = url.startsWith("http://")
                val serverId = addServer(hasPlainTextAccess = hasPlainTextAccess)

                _navigationEventsFlow.send(
                    NameYourDeviceNavigationEvent.DeviceNameSaved(
                        serverId,
                        hasPlainTextAccess = hasPlainTextAccess,
                        isPubliclyAccessible = runCatching { URL(url).isPubliclyAccessible() }.getOrDefault(false),
                    ),
                )
            } catch (e: Exception) {
                Timber.e(e, "Error while adding server")
                val messageRes = when (e) {
                    is HttpException if e.code() == 404 -> commonR.string.error_with_registration
                    is SSLHandshakeException -> commonR.string.webview_error_FAILED_SSL_HANDSHAKE
                    is SSLException -> commonR.string.webview_error_SSL_INVALID
                    else -> commonR.string.webview_error
                }
                _navigationEventsFlow.send(NameYourDeviceNavigationEvent.Error(messageRes))
            } finally {
                _isSavingFlow.emit(false)
            }
        }
    }

    private fun validateName(name: String) {
        _isValidNameFlow.update { isValidName(name) }
    }

    private fun isValidName(name: String): Boolean {
        return name.isNotEmpty()
    }

    private suspend fun addServer(hasPlainTextAccess: Boolean): Int {
        var serverId: Int? = null
        var restoredServer: Server? = null
        try {
            val temporaryServer = checkNotNull(
                serverRegistrationRepository.registerAuthorizationCode(
                    url = route.url,
                    allowInsecureConnection = if (!hasPlainTextAccess) false else null,
                    authorizationCode = route.authCode,
                ),
            ) { "Registration failed" }

            restoredServer = matchedRestoredServer ?: serverManager.findRestorableServer(route.url)
            serverId = persistServerForRegistration(restoredServer, temporaryServer)

            serverManager.integrationRepository(serverId).registerDevice(
                DeviceRegistration(
                    appVersion,
                    deviceNameFlow.value,
                    messagingTokenProvider(),
                ),
            )

            if (restoredServer != null) {
                mergeRestoredConnection(
                    serverId = serverId,
                    restoredConnection = restoredServer.connection,
                    temporaryServer = temporaryServer,
                    hasPlainTextAccess = hasPlainTextAccess,
                )
            }

            serverManager.activateServer(serverId)
            return serverId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Fatal errors: if one of these calls fail, the app cannot proceed.
            // Show an error, clean up the session and require new registration.
            if (serverId != null) {
                revertFailedRegistration(serverId, restoredServer)
            }
            throw e
        }
    }

    private suspend fun persistServerForRegistration(restoredServer: Server?, temporaryServer: TemporaryServer): Int {
        if (restoredServer == null) {
            return serverManager.addServer(temporaryServer)
        }
        // Temporarily bind to the authenticated URL so registerDevice() reaches the exact
        // endpoint that just completed OAuth, then merge preserved connection settings back.
        serverManager.updateServer(
            restoredServer.copy(
                connection = ServerConnectionInfo(
                    externalUrl = temporaryServer.externalUrl,
                    allowInsecureConnection = temporaryServer.allowInsecureConnection,
                ),
                session = temporaryServer.session,
            ),
        )
        return restoredServer.id
    }

    private suspend fun revertFailedRegistration(serverId: Int, restoredServer: Server?) {
        Timber.e("Error while adding server and registering device. Reverting")
        runCatching { serverManager.authenticationRepository(serverId).revokeSession() }
            .onFailure { Timber.e(it, "Failed to revoke session") }
        if (restoredServer != null) {
            runCatching { serverManager.updateServer(restoredServer) }
                .onFailure { Timber.e(it, "Failed to revert restored server") }
        } else {
            runCatching { serverManager.removeServer(serverId) }
                .onFailure { Timber.e(it, "Failed to remove temporary server") }
        }
    }

    private suspend fun mergeRestoredConnection(
        serverId: Int,
        restoredConnection: ServerConnectionInfo,
        temporaryServer: TemporaryServer,
        hasPlainTextAccess: Boolean,
    ) {
        val registeredServer = serverManager.getServer(serverId) ?: return
        val authenticatedHttpUrl = temporaryServer.externalUrl.toHttpUrlOrNull()
        val matchedExternal = authenticatedHttpUrl != null &&
            restoredConnection.externalUrl.toHttpUrlOrNull()?.let { authenticatedHttpUrl.hasSameOrigin(it) } == true
        val matchedInternal = authenticatedHttpUrl != null &&
            restoredConnection.internalUrl?.toHttpUrlOrNull()?.let { authenticatedHttpUrl.hasSameOrigin(it) } == true

        val mergedConnection = registeredServer.connection.copy(
            externalUrl = if (matchedExternal) temporaryServer.externalUrl else restoredConnection.externalUrl,
            internalUrl = if (matchedInternal) temporaryServer.externalUrl else restoredConnection.internalUrl,
            useCloud = if (registeredServer.connection.cloudUrl != null && restoredConnection.cloudUrl != null) {
                restoredConnection.useCloud
            } else {
                registeredServer.connection.useCloud
            },
            internalSsids = restoredConnection.internalSsids,
            internalEthernet = restoredConnection.internalEthernet,
            internalVpn = restoredConnection.internalVpn,
            prioritizeInternal = restoredConnection.prioritizeInternal,
            allowInsecureConnection = if (!hasPlainTextAccess) {
                restoredConnection.allowInsecureConnection ?: false
            } else {
                null
            },
        )
        serverManager.updateServer(registeredServer.copy(connection = mergedConnection))
    }
}

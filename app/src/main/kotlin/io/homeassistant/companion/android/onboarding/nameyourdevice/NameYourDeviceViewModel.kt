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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
     * @param isRestored Boolean that defines if an existing preserved server configuration was restored.
     */
    data class DeviceNameSaved(
        val serverId: Int,
        val hasPlainTextAccess: Boolean,
        val isPubliclyAccessible: Boolean,
        val isRestored: Boolean = false,
    ) : NameYourDeviceNavigationEvent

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

    private data class SavedServerResult(val serverId: Int, val isRestored: Boolean)

    private var userEditedDeviceName = false

    init {
        viewModelScope.launch {
            val restoredName = serverManager.findRestorableServer(route.url)
                ?.deviceName
                ?.takeIf { it.isNotBlank() }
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
                val saved = addServer(hasPlainTextAccess = hasPlainTextAccess)

                _navigationEventsFlow.send(
                    NameYourDeviceNavigationEvent.DeviceNameSaved(
                        serverId = saved.serverId,
                        hasPlainTextAccess = hasPlainTextAccess,
                        isPubliclyAccessible = runCatching { URL(url).isPubliclyAccessible() }.getOrDefault(false),
                        isRestored = saved.isRestored,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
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

    private suspend fun addServer(hasPlainTextAccess: Boolean): SavedServerResult {
        var tempServerId: Int? = null
        var committed = false
        try {
            val temporaryServer = checkNotNull(
                serverRegistrationRepository.registerAuthorizationCode(
                    url = route.url,
                    allowInsecureConnection = if (!hasPlainTextAccess) false else null,
                    authorizationCode = route.authCode,
                ),
            ) { "Registration failed" }

            // Stage registration on a fresh row so any preserved server stays untouched until
            // device registration succeeds and server identity is verified.
            val stagedServerId = serverManager.addServer(temporaryServer)
            tempServerId = stagedServerId

            serverManager.integrationRepository(stagedServerId).registerDevice(
                DeviceRegistration(
                    appVersion,
                    deviceNameFlow.value,
                    messagingTokenProvider(),
                ),
            )

            return withContext(NonCancellable) {
                val finalized = commitOrReuseRestoredServer(
                    stagedServerId = stagedServerId,
                    temporaryServer = temporaryServer,
                    hasPlainTextAccess = hasPlainTextAccess,
                )
                serverManager.activateServer(finalized.serverId)
                committed = true
                finalized
            }
        } catch (e: CancellationException) {
            if (tempServerId != null && !committed) {
                withContext(NonCancellable) {
                    revertStagedRegistration(tempServerId)
                }
            }
            throw e
        } catch (e: Exception) {
            // Fatal errors: if one of these calls fail, the app cannot proceed.
            // Show an error, clean up the session and require new registration.
            if (tempServerId != null && !committed) {
                withContext(NonCancellable) {
                    revertStagedRegistration(tempServerId)
                }
            }
            throw e
        }
    }

    private suspend fun commitOrReuseRestoredServer(
        stagedServerId: Int,
        temporaryServer: TemporaryServer,
        hasPlainTextAccess: Boolean,
    ): SavedServerResult {
        val registeredServer = serverManager.getServer(stagedServerId)
        val verifiedRestoredServer = registeredServer?.let {
            serverManager.findVerifiedRestorableServer(
                url = route.url,
                userId = it.user.id,
                cloudUrl = it.connection.cloudUrl,
            )
        }
        return if (registeredServer != null && verifiedRestoredServer != null) {
            val mergedConnection = mergeRestoredConnection(
                registeredConnection = registeredServer.connection,
                restoredConnection = verifiedRestoredServer.connection,
                temporaryServer = temporaryServer,
                hasPlainTextAccess = hasPlainTextAccess,
            )
            serverManager.updateServer(
                registeredServer.copy(
                    id = verifiedRestoredServer.id,
                    nameOverride = verifiedRestoredServer.nameOverride,
                    listOrder = verifiedRestoredServer.listOrder,
                    connection = mergedConnection,
                ),
            )
            serverManager.removeServer(stagedServerId)
            SavedServerResult(serverId = verifiedRestoredServer.id, isRestored = true)
        } else {
            SavedServerResult(serverId = stagedServerId, isRestored = false)
        }
    }

    private suspend fun revertStagedRegistration(serverId: Int) {
        Timber.e("Error while adding server and registering device. Reverting")
        runCatching { serverManager.authenticationRepository(serverId).revokeSession() }
            .onFailure { Timber.e(it, "Failed to revoke session") }
        runCatching { serverManager.removeServer(serverId) }
            .onFailure { Timber.e(it, "Failed to remove temporary server") }
    }

    private fun mergeRestoredConnection(
        registeredConnection: ServerConnectionInfo,
        restoredConnection: ServerConnectionInfo,
        temporaryServer: TemporaryServer,
        hasPlainTextAccess: Boolean,
    ): ServerConnectionInfo {
        val authenticatedHttpUrl = temporaryServer.externalUrl.toHttpUrlOrNull()
        val matchedExternal = authenticatedHttpUrl != null &&
            restoredConnection.externalUrl.toHttpUrlOrNull()?.let { authenticatedHttpUrl.hasSameOrigin(it) } == true
        val matchedInternal = authenticatedHttpUrl != null &&
            restoredConnection.internalUrl?.toHttpUrlOrNull()?.let { authenticatedHttpUrl.hasSameOrigin(it) } == true

        return registeredConnection.copy(
            externalUrl = if (matchedExternal) temporaryServer.externalUrl else restoredConnection.externalUrl,
            internalUrl = if (matchedInternal) temporaryServer.externalUrl else restoredConnection.internalUrl,
            useCloud = if (registeredConnection.cloudUrl != null && restoredConnection.cloudUrl != null) {
                restoredConnection.useCloud
            } else {
                registeredConnection.useCloud
            },
            internalSsids = restoredConnection.internalSsids,
            internalEthernet = restoredConnection.internalEthernet,
            internalVpn = restoredConnection.internalVpn,
            prioritizeInternal = restoredConnection.prioritizeInternal,
            allowInsecureConnection = restoredConnection.allowInsecureConnection
                ?: if (!hasPlainTextAccess) false else null,
        )
    }
}

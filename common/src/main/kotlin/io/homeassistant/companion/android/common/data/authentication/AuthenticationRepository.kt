package io.homeassistant.companion.android.common.data.authentication

import io.homeassistant.companion.android.common.data.LocalStorage
import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationRepositoryImpl
import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.di.SuspendProvider
import io.homeassistant.companion.android.di.qualifiers.NamedInstallId
import io.homeassistant.companion.android.di.qualifiers.NamedSessionStorage
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.Flow

interface AuthenticationRepository {

    suspend fun retrieveExternalAuthentication(forceRefresh: Boolean): String

    suspend fun retrieveAccessToken(): String

    suspend fun revokeSession()

    suspend fun deletePreferences()

    suspend fun getSessionState(): SessionState

    suspend fun buildBearerToken(): String

    suspend fun setLockEnabled(enabled: Boolean)
    suspend fun setLockHomeBypassEnabled(enabled: Boolean)
    suspend fun isLockEnabledRaw(): Boolean
    suspend fun isLockHomeBypassEnabled(): Boolean
    suspend fun isLockEnabled(): Boolean

    /**
     * Emits whether app lock is enabled for this server, re-emitting whenever the setting changes
     * and emitting the current value immediately on collection.
     */
    fun lockEnabledRawFlow(): Flow<Boolean>
}

internal class AuthenticationRepositoryFactory @Inject constructor(
    private val authenticationServiceProvider: SuspendProvider<AuthenticationService>,
    // Use a Provider to avoid a dependency circle since serverManager needs the factory
    private val serverManagerProvider: Provider<ServerManager>,
    @NamedSessionStorage private val localStorage: LocalStorage,
    @NamedInstallId private val installIdProvider: SuspendProvider<String>,
    private val appLockChanges: AppLockChanges,
) {
    suspend fun create(serverId: Int): AuthenticationRepositoryImpl {
        return AuthenticationRepositoryImpl(
            authenticationService = authenticationServiceProvider(),
            serverManager = serverManagerProvider.get(),
            serverId = serverId,
            localStorage = localStorage,
            installId = installIdProvider(),
            appLockChanges = appLockChanges,
        )
    }
}

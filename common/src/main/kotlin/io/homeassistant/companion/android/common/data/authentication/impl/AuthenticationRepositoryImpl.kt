package io.homeassistant.companion.android.common.data.authentication.impl

import androidx.annotation.GuardedBy
import io.homeassistant.companion.android.common.data.LocalStorage
import io.homeassistant.companion.android.common.data.authentication.AppLockChanges
import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.authentication.AuthorizationException
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService.Companion.SEGMENT_AUTH_TOKEN
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.firstUrlOrNull
import io.homeassistant.companion.android.common.util.MapAnySerializer
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.database.server.Server
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber

class AuthenticationRepositoryImpl internal constructor(
    private val authenticationService: AuthenticationService,
    private val serverManager: ServerManager,
    private val serverId: Int,
    private val localStorage: LocalStorage,
    private val installId: String,
    private val appLockChanges: AppLockChanges,
) : AuthenticationRepository {

    companion object {
        private const val PREF_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val PREF_BIOMETRIC_HOME_BYPASS_ENABLED = "biometric_home_bypass_enabled"
    }

    /**
     * Serializes everything that uses or changes the refresh token, so it is never sent twice by
     * concurrent callers and never revoked while a refresh is in flight.
     */
    private val sessionMutex = Mutex()

    private suspend fun server(): Server {
        return checkNotNull(serverManager.getServer(serverId)) { "No server found for id $serverId" }
    }

    private suspend fun connectionStateProvider() = serverManager.connectionStateProvider(serverId)

    override suspend fun retrieveExternalAuthentication(forceRefresh: Boolean): String {
        ensureValidSession(forceRefresh)
        val server = server()
        return kotlinJsonMapper.encodeToString(
            MapAnySerializer,
            mapOf(
                "access_token" to server.session.accessToken,
                "expires_in" to server.session.expiresIn(),
            ),
        )
    }

    override suspend fun retrieveAccessToken(): String {
        ensureValidSession(false)
        return server().session.accessToken ?: throw AuthorizationException()
    }

    override suspend fun revokeSession() = sessionMutex.withLock { revokeCurrentSession() }

    @GuardedBy("sessionMutex")
    private suspend fun revokeCurrentSession() {
        val server = server()
        val url = connectionStateProvider().urlFlow().firstUrlOrNull {
            "No URL available to revoke session"
        }?.toHttpUrlOrNull()
        val refreshToken = server.session.refreshToken
        if (refreshToken == null || !server.session.isComplete() || url == null) {
            Timber.e("Unable to revoke session.")
            return
        }
        if (server.version?.isAtLeast(2022, 9, 0) == true) {
            authenticationService.revokeToken(
                url.newBuilder().addPathSegments("auth/revoke").build(),
                refreshToken,
            )
        } else {
            authenticationService.revokeTokenLegacy(
                url.newBuilder().addPathSegments(SEGMENT_AUTH_TOKEN).build(),
                refreshToken,
                AuthenticationService.REVOKE_ACTION,
            )
        }
        serverManager.updateServer(serverId) { session { this.refreshToken = null } }
    }

    override suspend fun deletePreferences() {
        localStorage.remove("${serverId}_$PREF_BIOMETRIC_ENABLED")
        localStorage.remove("${serverId}_$PREF_BIOMETRIC_HOME_BYPASS_ENABLED")
    }

    override suspend fun getSessionState(): SessionState {
        val server = server()
        return if (server.session.isComplete() &&
            server.session.installId == installId &&
            server.connection.hasAtLeastOneUrl
        ) {
            SessionState.CONNECTED
        } else {
            SessionState.ANONYMOUS
        }
    }

    override suspend fun buildBearerToken(): String {
        ensureValidSession()
        return "Bearer " + server().session.accessToken
    }

    private suspend fun ensureValidSession(forceRefresh: Boolean = false) {
        sessionMutex.withLock {
            val url = connectionStateProvider().urlFlow().firstUrlOrNull()?.toHttpUrlOrNull()
            val session = server().session
            val refreshToken = session.refreshToken.takeIf { session.isComplete() && session.installId == installId }
            if (refreshToken == null || url == null) {
                Timber.e("Unable to ensure valid session.")
                throw AuthorizationException()
            }

            if (session.isExpired() || forceRefresh) {
                // A new refresh token only exists in the response, so once the request is sent the
                // result has to be stored even when the caller is cancelled.
                withContext(NonCancellable) {
                    refreshSessionWithToken(url, refreshToken)
                }
            }
        }
    }

    @GuardedBy("sessionMutex")
    private suspend fun refreshSessionWithToken(baseUrl: HttpUrl, refreshToken: String) {
        return authenticationService.refreshToken(
            baseUrl.newBuilder().addPathSegments(SEGMENT_AUTH_TOKEN).build(),
            AuthenticationService.GRANT_TYPE_REFRESH,
            refreshToken,
            AuthenticationService.CLIENT_ID,
        ).let {
            if (it.isSuccessful) {
                val refreshedToken = it.body() ?: throw AuthorizationException()
                val expiration = System.currentTimeMillis() / 1000 + refreshedToken.expiresIn
                serverManager.updateServer(serverId) {
                    session {
                        accessToken = refreshedToken.accessToken
                        // The server may omit the refresh token, the current one then stays valid.
                        this.refreshToken = refreshedToken.refreshToken ?: refreshToken
                        tokenExpiration = expiration
                        tokenType = refreshedToken.tokenType
                        installId = this@AuthenticationRepositoryImpl.installId
                    }
                }
                return@let
            } else if (it.code() == 400 &&
                it.errorBody()?.string()?.contains("invalid_grant") == true
            ) {
                revokeCurrentSession()
            }
            throw AuthorizationException("Failed to refresh token", it.code(), it.errorBody())
        }
    }

    override suspend fun setLockEnabled(enabled: Boolean) = appLockChanges.changing {
        localStorage.putBoolean("${serverId}_$PREF_BIOMETRIC_ENABLED", enabled)
    }

    // A lock check reads the bypass too, so a check that overlaps this write must start again.
    override suspend fun setLockHomeBypassEnabled(enabled: Boolean) = appLockChanges.changing {
        localStorage.putBoolean("${serverId}_$PREF_BIOMETRIC_HOME_BYPASS_ENABLED", enabled)
    }

    override suspend fun isLockEnabledRaw(): Boolean = localStorage.getBoolean("${serverId}_$PREF_BIOMETRIC_ENABLED")

    override fun lockEnabledRawFlow(): Flow<Boolean> = flow {
        emitAll(localStorage.observeChanges("${serverId}_$PREF_BIOMETRIC_ENABLED") { isLockEnabledRaw() })
    }

    override suspend fun isLockHomeBypassEnabled(): Boolean =
        localStorage.getBoolean("${serverId}_$PREF_BIOMETRIC_HOME_BYPASS_ENABLED")

    override suspend fun isLockEnabled(): Boolean {
        val raw = isLockEnabledRaw()
        val bypass = isLockHomeBypassEnabled()
        return if (raw && bypass) {
            !connectionStateProvider().isInternal(requiresUrl = false)
        } else {
            raw
        }
    }
}

package io.homeassistant.companion.android.reauthentication

import io.homeassistant.companion.android.common.data.authentication.ServerRegistrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber

/** Outcome of [ReauthenticateServerUseCase]. */
sealed interface ReauthenticationResult {
    /** The server has a new session for the user it was registered with. */
    data object Success : ReauthenticationResult

    /** Another user logged in, the new session has been dropped. */
    data object DifferentUser : ReauthenticationResult

    /** No session could be created or the user could not be verified. */
    data object Failed : ReauthenticationResult
}

/**
 * Gives an existing server a new session from an authorization code, keeping its registration and
 * settings. Only the user the server was registered with is accepted: the session is verified
 * before it is stored, and revoked when it is not.
 *
 * A server without a stored user ID accepts anyone, since rejecting would leave no way to log in
 * again.
 */
class ReauthenticateServerUseCase @Inject constructor(
    private val serverManager: ServerManager,
    private val serverRegistrationRepository: ServerRegistrationRepository,
    private val verifySessionUser: VerifySessionUserUseCase,
) {
    /**
     * @param serverId The server to log in again to
     * @param url The URL the authorization code was issued by
     * @param authorizationCode The code returned by the authentication flow
     */
    suspend operator fun invoke(serverId: Int, url: String, authorizationCode: String): ReauthenticationResult {
        val server = serverManager.getServer(serverId)
        val session = server?.let { requestSession(url, authorizationCode) }
        if (server == null || session == null) {
            Timber.e("Unable to log in again to server $serverId")
            return ReauthenticationResult.Failed
        }
        val result = try {
            verifyUser(server, url, session)
        } catch (e: CancellationException) {
            revokeSession(server, url, session)
            throw e
        }
        if (result == ReauthenticationResult.Success) {
            storeSession(server, session)
        } else {
            revokeSession(server, url, session)
        }
        return result
    }

    private suspend fun storeSession(server: Server, session: ServerSessionInfo) = withContext(NonCancellable) {
        serverManager.updateServer(server.id) {
            session {
                accessToken = session.accessToken
                refreshToken = session.refreshToken
                tokenExpiration = session.tokenExpiration
                tokenType = session.tokenType
                installId = session.installId
            }
        }
    }

    private suspend fun requestSession(url: String, authorizationCode: String): ServerSessionInfo? = try {
        serverRegistrationRepository.registerAuthorizationCode(
            url = url,
            authorizationCode = authorizationCode,
            allowInsecureConnection = null,
        )?.session
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "Unable to get a session from the authorization code")
        null
    }

    /** A server whose user was never stored has nothing to compare with and accepts anyone. */
    private suspend fun verifyUser(server: Server, url: String, session: ServerSessionInfo): ReauthenticationResult {
        val expectedUserId = server.user.id ?: return ReauthenticationResult.Success
        val httpUrl = url.toHttpUrlOrNull()
        val accessToken = session.accessToken
        val verification = if (httpUrl == null || accessToken == null) {
            SessionUserVerification.Unknown
        } else {
            verifySessionUser(httpUrl, accessToken, expectedUserId)
        }
        return when (verification) {
            SessionUserVerification.Verified -> ReauthenticationResult.Success

            SessionUserVerification.Unknown -> ReauthenticationResult.Failed

            SessionUserVerification.DifferentUser -> {
                Timber.w("Another user logged in to server ${server.id}")
                ReauthenticationResult.DifferentUser
            }
        }
    }

    /** Revokes a session that is not stored, so it does not stay valid on the server. */
    private suspend fun revokeSession(server: Server, url: String, session: ServerSessionInfo) =
        withContext(NonCancellable) {
            val httpUrl = url.toHttpUrlOrNull()
            val refreshToken = session.refreshToken
            if (httpUrl == null || refreshToken == null) return@withContext
            try {
                serverRegistrationRepository.revokeToken(httpUrl, refreshToken, server.version)
            } catch (e: Exception) {
                Timber.e(e, "Unable to revoke the rejected session")
            }
        }
}

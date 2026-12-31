package io.homeassistant.companion.android.reauthentication

import io.homeassistant.companion.android.common.data.authentication.ServerRegistrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
 * settings. Only the user the server was registered with is accepted.
 */
class ReauthenticateServerUseCase @Inject constructor(
    private val serverManager: ServerManager,
    private val serverRegistrationRepository: ServerRegistrationRepository,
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
        // Once stored, the session has to be verified and dropped when it belongs to someone else,
        // even when the caller is cancelled.
        return withContext(NonCancellable) {
            storeSession(server, session)
            verifyUser(server).also { result ->
                if (result != ReauthenticationResult.Success) dropSession(server)
            }
        }
    }

    private suspend fun storeSession(server: Server, session: ServerSessionInfo) {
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
    private suspend fun verifyUser(server: Server): ReauthenticationResult {
        val expectedUserId = server.user.id ?: return ReauthenticationResult.Success
        val userId = try {
            serverManager.webSocketRepository(server.id).getCurrentUser()?.id
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Unable to get the user of the new session")
            null
        }
        return when (userId) {
            expectedUserId -> ReauthenticationResult.Success

            null -> ReauthenticationResult.Failed

            else -> {
                Timber.w("Another user logged in to server ${server.id}")
                ReauthenticationResult.DifferentUser
            }
        }
    }

    /** Revokes the new session and restores the user, which fetching the current user replaced. */
    private suspend fun dropSession(server: Server) {
        try {
            serverManager.authenticationRepository(server.id).revokeSession()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Unable to revoke the rejected session")
        }
        serverManager.updateServer(server.id) {
            // Revoking can fail before the session is cleared
            session { refreshToken = null }
            user {
                id = server.user.id
                name = server.user.name
                isOwner = server.user.isOwner
                isAdmin = server.user.isAdmin
                picturePath = server.user.picturePath
            }
        }
    }
}

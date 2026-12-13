package io.homeassistant.companion.android.frontend.session

import dagger.hilt.android.scopes.ViewModelScoped
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.authentication.AuthorizationException
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.frontend.error.FrontendConnectionError
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.net.ssl.SSLException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.SerializationException
import timber.log.Timber

private val PROXY_AUTH_HTTP_CODES = setOf(401, 403)

/**
 * Manages server session authentication operations.
 *
 * This class provides methods to check session state, retrieve external authentication
 * for JavaScript callbacks, and revoke sessions. It returns sealed result types that
 * allow the ViewModel to handle different outcomes appropriately.
 */
@ViewModelScoped
class ServerSessionManager @Inject constructor(private val serverManager: ServerManager) {
    /**
     * Check if server has an authenticated session.
     *
     * @param serverId The server ID to check
     * @return `true` if authenticated, `false` otherwise
     */
    suspend fun isSessionConnected(serverId: Int): Boolean {
        return try {
            serverManager.authenticationRepository(serverId).getSessionState() == SessionState.CONNECTED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Unable to get server session state")
            false
        }
    }

    /**
     * Retrieve external authentication for JavaScript callback.
     *
     * @param serverId The server ID to authenticate with
     * @param payload The auth payload containing callback name and force refresh flag
     * @return [ExternalAuthResult.Success] with callback script on success,
     *         or [ExternalAuthResult.Failed] with error for anonymous sessions
     */
    suspend fun getExternalAuth(serverId: Int, payload: AuthPayload): ExternalAuthResult {
        return try {
            val authJson = serverManager.authenticationRepository(serverId)
                .retrieveExternalAuthentication(payload.force)
            Timber.d("External auth retrieved successfully")
            ExternalAuthResult.Success(
                callbackScript = "${payload.callback}(true, $authJson)",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: AuthorizationException) {
            externalAuthFailure(serverId, payload, e, isProxyAuthCandidate = e.isProxyAuthChallenge())
        } catch (e: Exception) {
            externalAuthFailure(serverId, payload, e, isProxyAuthCandidate = false)
        }
    }

    private suspend fun externalAuthFailure(
        serverId: Int,
        payload: AuthPayload,
        e: Exception,
        isProxyAuthCandidate: Boolean,
    ): ExternalAuthResult {
        Timber.e(e, "Unable to retrieve external auth")

        val isAnonymousSession = try {
            serverManager.authenticationRepository(serverId)
                .getSessionState() == SessionState.ANONYMOUS
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            true
        }

        if (!isAnonymousSession && isProxyAuthCandidate) {
            Timber.d("Proxy authentication required when fetching external auth")
            return ExternalAuthResult.ProxyAuthRequired(
                callbackScript = "${payload.callback}(false)",
            )
        }

        val error = when {
            e.isSslException() -> FrontendConnectionError.SslError(
                message = commonR.string.webview_error_FAILED_SSL_HANDSHAKE,
                errorDetails = e.message,
                rawErrorType = "ExternalAuthSsl",
            )

            e is SocketTimeoutException -> FrontendConnectionError.Timeout(
                errorDetails = e.message,
                rawErrorType = "ExternalAuthTimeout",
            )

            isAnonymousSession -> FrontendConnectionError.AuthRevoked(
                message = commonR.string.error_connection_failed,
                errorDetails = e.message ?: "Authentication failed",
                rawErrorType = "ExternalAuthFailed",
            )

            else -> null
        }

        return ExternalAuthResult.Failed(
            callbackScript = "${payload.callback}(false)",
            error = error,
        )
    }

    /**
     * Revoke session for JavaScript callback.
     *
     * @param serverId The server ID to revoke session for
     * @param payload The auth payload containing callback name
     * @return [RevokeAuthResult.Success] or [RevokeAuthResult.Failed] with callback script
     */
    suspend fun revokeExternalAuth(serverId: Int, payload: AuthPayload): RevokeAuthResult {
        return try {
            serverManager.authenticationRepository(serverId).revokeSession()
            Timber.d("External auth revoked successfully")
            RevokeAuthResult.Success(callbackScript = "${payload.callback}(true)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Unable to revoke external auth")
            RevokeAuthResult.Failed(callbackScript = "${payload.callback}(false)")
        }
    }

    /**
     * Build the Bearer token authorization header for the given server.
     *
     * @param serverId The server ID to build the token for
     * @return The Bearer token string, or null if unavailable
     */
    suspend fun getAuthorizationHeader(serverId: Int): String? {
        return try {
            serverManager.authenticationRepository(serverId).buildBearerToken()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            Timber.e(e, "Failed to build bearer token")
            null
        }
    }

    /**
     * Check whether credentials can safely be sent to a given URL.
     *
     * Credentials are safe to send when the URL uses HTTPS, or belongs to the server
     * and the device is on the home network or insecure connections are explicitly allowed.
     *
     * @param serverId The server ID to check against
     * @param url The URL to verify
     * @return `true` if credentials can safely be included in a request to this URL
     */
    suspend fun canSafelySendCredentials(serverId: Int, url: String): Boolean {
        return try {
            serverManager.getServer(serverId) != null &&
                serverManager.connectionStateProvider(serverId).canSafelySendCredentials(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Unable to check if credentials can safely be sent")
            false
        }
    }

    /**
     * Whether this throwable represents an SSL/TLS failure. Walks the [Throwable.cause] chain (SSL
     * failures are commonly wrapped, e.g. an `IOException` caused by an `SSLException`) and also
     * checks [Throwable.suppressed] at each level (a socket timeout can carry a suppressed SSL error).
     */
    private fun Throwable.isSslException(): Boolean =
        generateSequence(this) { current -> current.cause?.takeIf { it != current } }
            .any { it is SSLException || it.suppressed.any { suppressed -> suppressed is SSLException } }
}

/**
 * Whether this failure looks like a reverse proxy intercepting the request, either by rejecting it
 * or by answering with a non-JSON (typically HTML login) page.
 */
private fun AuthorizationException.isProxyAuthChallenge(): Boolean =
    httpCode in PROXY_AUTH_HTTP_CODES || cause is SerializationException

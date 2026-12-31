package io.homeassistant.companion.android.common.data.authentication

import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService
import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService.Companion.SEGMENT_AUTH_REVOKE
import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService.Companion.SEGMENT_AUTH_TOKEN
import io.homeassistant.companion.android.common.data.authentication.impl.entities.Token
import io.homeassistant.companion.android.common.data.integration.IntegrationHttpException
import io.homeassistant.companion.android.common.util.di.SuspendProvider
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.TemporaryServer
import io.homeassistant.companion.android.di.qualifiers.NamedInstallId
import javax.inject.Inject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException
import timber.log.Timber

/**
 * Handles the registration of new Home Assistant servers by exchanging OAuth authorization
 * codes.
 */
class ServerRegistrationRepository @Inject constructor(
    private val authenticationServiceProvider: SuspendProvider<AuthenticationService>,
    @param:NamedInstallId private val installIdProvider: SuspendProvider<String>,
) {

    /**
     * Exchanges an OAuth authorization code for access and refresh tokens, creating a temporary
     * server configuration that can be used to complete the onboarding process.
     *
     * @param url The base URL of the Home Assistant server (e.g., "https://homeassistant.local:8123").
     * @param authorizationCode The OAuth authorization code received from the authentication flow.
     * @param allowInsecureConnection Whether to allow insecure connections (null to let this handle later in the flow).
     * @return A [TemporaryServer] containing the session tokens and server URL if successful,
     *         or `null` if the URL is invalid or the token response is missing a refresh token.
     */
    suspend fun registerAuthorizationCode(
        url: String,
        authorizationCode: String,
        allowInsecureConnection: Boolean?,
    ): TemporaryServer? {
        return url.toHttpUrlOrNull()?.let { httpUrl ->
            val token = try {
                authenticationServiceProvider().getToken(
                    httpUrl.newBuilder().addPathSegments(SEGMENT_AUTH_TOKEN).build(),
                    AuthenticationService.GRANT_TYPE_CODE,
                    authorizationCode,
                    AuthenticationService.CLIENT_ID,
                )
            } catch (e: HttpException) {
                throw IntegrationHttpException("Error registering authorization code", e)
            }
            if (token.refreshToken == null) {
                Timber.e("Missing refresh token in the retrieved token")
                null
            } else {
                TemporaryServer(
                    externalUrl = url,
                    allowInsecureConnection = allowInsecureConnection,
                    session = ServerSessionInfo(
                        accessToken = token.accessToken,
                        refreshToken = token.refreshToken,
                        tokenExpiration = System.currentTimeMillis() / 1000 + token.expiresIn,
                        tokenType = token.tokenType,
                        installId = installIdProvider(),
                    ),
                )
            }
        } ?: run {
            Timber.e("No URL available to register auth code")
            null
        }
    }

    /**
     * Exchanges a refresh token for a new [Token] against [baseUrl].
     *
     * @throws AuthorizationException If the server returned an empty token body.
     * @throws IntegrationHttpException If the refresh request failed with a non-successful HTTP status.
     */
    suspend fun refreshToken(baseUrl: HttpUrl, refreshToken: String): Token {
        val response = authenticationServiceProvider().refreshToken(
            baseUrl.newBuilder().addPathSegments(SEGMENT_AUTH_TOKEN).build(),
            AuthenticationService.GRANT_TYPE_REFRESH,
            refreshToken,
            AuthenticationService.CLIENT_ID,
        )
        if (response.isSuccessful) {
            return response.body() ?: throw AuthorizationException()
        } else {
            throw IntegrationHttpException("Error calling refresh token", response)
        }
    }

    /**
     * Revokes [refreshToken] on the server at [baseUrl].
     *
     * @throws IntegrationHttpException If the revoke request failed with a non-successful HTTP status.
     */
    suspend fun revokeToken(baseUrl: HttpUrl, refreshToken: String) {
        try {
            authenticationServiceProvider().revokeToken(
                baseUrl.newBuilder().addPathSegments(SEGMENT_AUTH_REVOKE).build(),
                refreshToken,
            )
        } catch (e: HttpException) {
            throw IntegrationHttpException("Error revoking token", e)
        }
    }
}

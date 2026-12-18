package io.homeassistant.companion.android.common.data.authentication

import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService
import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService.Companion.SEGMENT_AUTH_TOKEN
import io.homeassistant.companion.android.common.data.authentication.impl.entities.Token
import io.homeassistant.companion.android.common.data.integration.IntegrationException
import io.homeassistant.companion.android.common.util.di.SuspendProvider
import javax.inject.Inject
import okhttp3.HttpUrl

/**
 * Data source wrapping [AuthenticationService] calls that require HTTP response handling,
 * keeping Retrofit types internal to `:common`.
 */
class AuthenticationDataSource @Inject constructor(
    private val authenticationServiceProvider: SuspendProvider<AuthenticationService>,
) {

    /**
     * Exchanges a refresh token for a new [Token] against [baseUrl].
     *
     * @throws AuthorizationException If the server returned an empty token body.
     * @throws IntegrationException If the refresh request failed with a non-successful HTTP status.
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
            throw IntegrationException(
                "Error calling refresh token",
                response.code(),
                response.errorBody(),
            )
        }
    }
}

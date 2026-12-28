package io.homeassistant.companion.android.settings.wear

import io.homeassistant.companion.android.common.data.authentication.ServerRegistrationRepository
import io.homeassistant.companion.android.common.data.integration.IntegrationException
import io.homeassistant.companion.android.common.data.servers.tryOnUrls
import javax.inject.Inject

/**
 * Exchanges a Wear OS OAuth refresh token for a new access token against the server's configured
 * URLs and returns an updated [WearServer].
 */
class RefreshWearTokenUseCase @Inject constructor(
    private val serverRegistrationRepository: ServerRegistrationRepository,
) {

    /**
     * Refreshes the OAuth token for [server] using [refreshToken].
     *
     * @throws IntegrationException If the refresh request fails across all URLs.
     */
    suspend operator fun invoke(server: WearServer, refreshToken: String): WearServer {
        return tryOnUrls(server.getBaseUrls(), "refresh_token") {
            val refreshedToken = serverRegistrationRepository.refreshToken(it, refreshToken)
            server.copy(accessToken = refreshedToken.accessToken)
        }
    }
}

package io.homeassistant.companion.android.frontend.js

import io.homeassistant.companion.android.frontend.session.AuthPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonElement

/**
 * Handler interface for processing messages from the Home Assistant frontend.
 */
interface FrontendJsHandler {
    /**
     * Called when the frontend requests an authentication token.
     *
     * The callback name has already been validated by the bridge before this is called.
     *
     * @param authPayload Parsed authentication payload with callback name and force flag
     * @param serverId The server ID to authenticate against
     * @param isCurrent Checks whether the requesting page is still current after authentication
     */
    suspend fun getExternalAuth(authPayload: AuthPayload, serverId: Int, isCurrent: () -> Boolean)

    /**
     * Called when the frontend requests to revoke the authentication session.
     *
     * The callback name has already been validated by the bridge before this is called.
     *
     * @param authPayload Parsed authentication payload with callback name
     * @param serverId The server ID whose session should be revoked
     * @param sessionScope Owns the revocation and local cleanup independently of the WebView
     * @param isCurrent Checks whether the requesting page can still receive a reply
     */
    suspend fun revokeExternalAuth(
        authPayload: AuthPayload,
        serverId: Int,
        sessionScope: CoroutineScope,
        isCurrent: () -> Boolean,
    )

    /**
     * Called when the frontend sends a message through the external bus.
     *
     * @param message Already-parsed JSON element containing the bus message
     * @param isCurrent Checks whether the sending page is still current after buffering
     */
    suspend fun externalBus(message: JsonElement, isCurrent: () -> Boolean)
}

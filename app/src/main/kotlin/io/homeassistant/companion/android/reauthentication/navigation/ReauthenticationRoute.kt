package io.homeassistant.companion.android.reauthentication.navigation

import io.homeassistant.companion.android.onboarding.connection.navigation.ConnectionUrlRoute
import kotlinx.serialization.Serializable

/**
 * Logs in again to an existing server.
 *
 * @property serverId The server whose session is replaced
 */
@Serializable
internal data class ReauthenticationRoute(val serverId: Int, override val url: String) : ConnectionUrlRoute

package io.homeassistant.companion.android.common.data.servers

import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager.Companion.SERVER_ID_ACTIVE
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.TemporaryServer
import kotlinx.coroutines.flow.Flow
import timber.log.Timber

interface ServerManager {

    companion object {
        const val SERVER_ID_ACTIVE = -1
    }

    /**
     * Returns a list of all registered [Server]s.
     */
    suspend fun servers(): List<Server>

    /**
     * A [Flow] that emits the list of all registered [Server]s whenever it changes.
     */
    val serversFlow: Flow<List<Server>>

    /**
     * A [Flow] that emits the ID of the currently active [Server], or `null` when there is none.
     *
     * Emits the current value on collection, then each time the active server changes, whether through
     * [activateServer] or because a server was added or removed.
     */
    val activeServerIdFlow: Flow<Int?>

    /**
     * @return `true` if the app is registered with any server
     */
    suspend fun isRegistered(): Boolean

    /**
     * Persists a [TemporaryServer] as a registered [Server].
     *
     * @param server the temporary server configuration to persist
     * @return unique ID for the added server
     */
    suspend fun addServer(server: TemporaryServer): Int

    /**
     * Gets the server for the provided ID, or the currently active server if [SERVER_ID_ACTIVE].
     *
     * @param id the server ID, or [SERVER_ID_ACTIVE] to get the currently active server
     * @return [Server] or `null` if there is no server for the ID
     */
    suspend fun getServer(id: Int = SERVER_ID_ACTIVE): Server?

    /**
     * Gets the server for the provided webhook ID.
     *
     * @param webhookId the webhook ID to look up
     * @return [Server] or `null` if there is no server for the webhook ID
     */
    suspend fun getServer(webhookId: String): Server?

    /**
     * Marks the server for the provided ID as 'active'. The active server is used as the default
     * when [SERVER_ID_ACTIVE] is passed to other methods. This setting persists across app restarts.
     *
     * @param id the server ID to activate
     */
    suspend fun activateServer(id: Int)

    /**
     * Atomically updates a server: [update] runs on a [ServerUpdater] holding the current values and
     * what it changes is stored. Concurrent updates are applied one after the other, so none of them
     * can overwrite another with stale data.
     *
     * Does nothing if there is no server for the ID.
     *
     * @param id the server ID, or [SERVER_ID_ACTIVE] for the currently active server
     * @param update changes the fields to update
     */
    suspend fun updateServer(id: Int, update: ServerUpdater.() -> Unit)

    /**
     * Removes the server for the provided ID from the database and cleans up all related resources
     * such as authentication tokens and cached data.
     *
     * @param id the server ID to remove
     */
    suspend fun removeServer(id: Int)

    /**
     * Gets the [AuthenticationRepository] for the specified server.
     *
     * @param serverId the server ID, or [SERVER_ID_ACTIVE] for the currently active server
     * @return [AuthenticationRepository] for the server
     * @throws IllegalStateException if there is no server with the provided ID
     */
    suspend fun authenticationRepository(serverId: Int = SERVER_ID_ACTIVE): AuthenticationRepository

    /**
     * Gets the [IntegrationRepository] for the specified server.
     *
     * @param serverId the server ID, or [SERVER_ID_ACTIVE] for the currently active server
     * @return [IntegrationRepository] for the server
     * @throws IllegalStateException if there is no server with the provided ID
     */
    suspend fun integrationRepository(serverId: Int = SERVER_ID_ACTIVE): IntegrationRepository

    /**
     * Gets the [WebSocketRepository] for the specified server.
     *
     * @param serverId the server ID, or [SERVER_ID_ACTIVE] for the currently active server
     * @return [WebSocketRepository] for the server
     * @throws IllegalStateException if there is no server with the provided ID
     */
    suspend fun webSocketRepository(serverId: Int = SERVER_ID_ACTIVE): WebSocketRepository

    /**
     * Gets the [ServerConnectionStateProvider] for the specified server.
     *
     * @param serverId the server ID, or [SERVER_ID_ACTIVE] for the currently active server
     * @return [ServerConnectionStateProvider] for the server
     * @throws IllegalStateException if there is no server with the provided ID
     */
    suspend fun connectionStateProvider(serverId: Int = SERVER_ID_ACTIVE): ServerConnectionStateProvider
}

/**
 * Same as [ServerManager.integrationRepository], returning null instead of throwing when there is
 * no server with the provided ID, for callers that degrade instead of failing.
 *
 * @param serverId the server ID, or [ServerManager.SERVER_ID_ACTIVE] for the currently active server
 */
suspend fun ServerManager.integrationRepositoryOrNull(
    serverId: Int = ServerManager.SERVER_ID_ACTIVE,
): IntegrationRepository? = try {
    integrationRepository(serverId)
} catch (e: IllegalStateException) {
    Timber.e(e, "Failed to get IntegrationRepository for server $serverId")
    null
}

/**
 * Same as [ServerManager.webSocketRepository], returning null instead of throwing when there is no
 * server with the provided ID, for callers that degrade instead of failing.
 *
 * @param serverId the server ID, or [ServerManager.SERVER_ID_ACTIVE] for the currently active server
 */
suspend fun ServerManager.webSocketRepositoryOrNull(
    serverId: Int = ServerManager.SERVER_ID_ACTIVE,
): WebSocketRepository? = try {
    webSocketRepository(serverId)
} catch (e: IllegalStateException) {
    Timber.e(e, "Failed to get WebSocketRepository for server $serverId")
    null
}

package io.homeassistant.companion.android.common.data.servers

import io.homeassistant.companion.android.common.data.LocalStorage
import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepositoryFactory
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.integration.IntegrationRepositoryFactory
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager.Companion.SERVER_ID_ACTIVE
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepositoryFactory
import io.homeassistant.companion.android.common.sensors.SensorRepository
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.database.mediacontrol.MediaControlsDao
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerDao
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.TemporaryServer
import io.homeassistant.companion.android.database.settings.SettingsDao
import io.homeassistant.companion.android.di.qualifiers.NamedSessionStorage
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

private const val PREF_ACTIVE_SERVER = "active_server"

/**
 * A thread-safe map that associates server IDs with lazily-created values.
 *
 * This class provides concurrent access protection using a [Mutex] and supports
 * lazy initialization of values via the [creator] function when using [getOrCreate].
 *
 * @param T The type of values stored in the map.
 * @param creator A suspend function that creates a new value for a given server ID
 *                when the ID is not yet present in the map.
 */
private class ServerMap<T>(private val creator: suspend (Int) -> T) {
    private val internalMap = mutableMapOf<Int, T>()
    private val mutex = Mutex()

    suspend operator fun set(serverId: Int, value: T) {
        mutex.withLock {
            internalMap[serverId] = value
        }
    }

    suspend operator fun get(serverId: Int): T? {
        return mutex.withLock {
            internalMap[serverId]
        }
    }

    suspend fun getOrCreate(serverId: Int): T {
        return mutex.withLock {
            internalMap.getOrPut(serverId) {
                creator(serverId)
            }
        }
    }

    suspend fun remove(serverId: Int) {
        mutex.withLock {
            internalMap.remove(serverId)
        }
    }
}

internal class ServerManagerImpl @Inject constructor(
    private val authenticationRepositoryFactory: AuthenticationRepositoryFactory,
    private val integrationRepositoryFactory: IntegrationRepositoryFactory,
    private val webSocketRepositoryFactory: WebSocketRepositoryFactory,
    private val serverConnectionStateProviderFactory: ServerConnectionStateProviderFactory,
    private val prefsRepository: PrefsRepository,
    private val serverDao: ServerDao,
    private val sensorRepository: SensorRepository,
    private val settingsDao: SettingsDao,
    private val mediaControlsDao: MediaControlsDao,
    @NamedSessionStorage private val localStorage: LocalStorage,
) : ServerManager {

    private val authenticationRepos = ServerMap<AuthenticationRepository>(authenticationRepositoryFactory::create)
    private val integrationRepos = ServerMap<IntegrationRepository>(integrationRepositoryFactory::create)
    private val webSocketRepos = ServerMap(webSocketRepositoryFactory::create)
    private val connectionStateProviders =
        ServerMap<ServerConnectionStateProvider>(serverConnectionStateProviderFactory::create)

    override suspend fun servers(): List<Server> {
        return serverDao.getAll().filter { it.connection.isRegistered }
    }

    override val serversFlow: Flow<List<Server>>
        get() = serverDao.getAllFlow().map { servers -> servers.filter { it.connection.isRegistered } }

    override suspend fun allServers(): List<Server> {
        return serverDao.getAll()
    }

    override suspend fun restorableServers(): List<Server> {
        return serverDao.getAll().filter { !it.connection.isRegistered && it.connection.hasAtLeastOneUrl }
    }

    override suspend fun findRestorableServer(url: String): Server? {
        return restorableServers().singleOrNull { it.connection.isFrontendUrl(url) }
    }

    override suspend fun findVerifiedRestorableServer(url: String, userId: String?, cloudUrl: String?): Server? {
        if (userId.isNullOrBlank()) return null
        return restorableServers().singleOrNull { server ->
            server.user.id == userId &&
                (
                    server.connection.isFrontendUrl(url) ||
                        (cloudUrl != null && server.connection.isFrontendUrl(cloudUrl))
                    )
        }
    }

    override suspend fun prepareServerForRestoration(id: Int) {
        val server = serverDao.get(id) ?: return
        if (!server.connection.hasAtLeastOneUrl) {
            removeServer(id)
            return
        }
        webSocketRepos[id]?.shutdown()
        webSocketRepos.remove(id)
        if (localStorage.getInt(PREF_ACTIVE_SERVER) == id) {
            localStorage.remove(PREF_ACTIVE_SERVER)
        }
        val alreadyScrubbed = !server.connection.isRegistered &&
            server.connection.secret == null &&
            server.connection.cloudhookUrl == null &&
            server.deviceRegistryId == null &&
            server.session == ServerSessionInfo()
        if (!alreadyScrubbed) {
            // Reset sensors before clearing webhook_id so an interruption between the two writes
            // still leaves the server eligible to retry on the next launch.
            sensorRepository.resetRegistrationForServer(id)
            serverDao.update(
                server.copy(
                    deviceRegistryId = null,
                    connection = server.connection.copy(
                        webhookId = null,
                        secret = null,
                        cloudhookUrl = null,
                    ),
                    session = ServerSessionInfo(),
                ),
            )
        }
    }

    override suspend fun isRegistered(): Boolean {
        return serverDao.getAll().any {
            it.connection.isRegistered &&
                FailFast.failOnCatchSuspend(
                    message = {
                        """Failed to get authenticationRepository for ${it.id}."""
                    },
                    fallback = false,
                ) { authenticationRepository(it.id).getSessionState() == SessionState.CONNECTED }
        }
    }

    override suspend fun addServer(server: TemporaryServer): Int {
        return serverDao.add(Server.fromTemporaryServer(server)).toInt()
    }

    override suspend fun getServer(id: Int): Server? {
        val serverId = getServerIdSanitize(id)
        return serverId?.let {
            serverDao.get(it)
        }
    }

    override suspend fun getServer(webhookId: String): Server? {
        return serverDao.get(webhookId)
    }

    override suspend fun activateServer(id: Int) {
        if (id != SERVER_ID_ACTIVE) {
            localStorage.putInt(PREF_ACTIVE_SERVER, id)
        } else {
            Timber.w("Activate with SERVER_ID_ACTIVE is not doing anything")
        }
    }

    override suspend fun updateServer(server: Server) {
        serverDao.update(server)
    }

    override suspend fun removeServer(id: Int) {
        authenticationRepository(id).deletePreferences()
        integrationRepository(id).deletePreferences()
        prefsRepository.removeServer(id)
        authenticationRepos.remove(id)
        integrationRepos.remove(id)
        webSocketRepos[id]?.shutdown()
        webSocketRepos.remove(id)
        connectionStateProviders.remove(id)

        if (localStorage.getInt(PREF_ACTIVE_SERVER) == id) localStorage.remove(PREF_ACTIVE_SERVER)
        settingsDao.delete(id)
        sensorRepository.removeServer(id)
        mediaControlsDao.deleteByServerId(id)
        serverDao.delete(id)
    }

    override suspend fun authenticationRepository(serverId: Int): AuthenticationRepository {
        val id = validateServerId(serverId)
        return authenticationRepos.getOrCreate(id)
    }

    override suspend fun integrationRepository(serverId: Int): IntegrationRepository {
        val id = validateServerId(serverId)
        return integrationRepos.getOrCreate(id)
    }

    override suspend fun webSocketRepository(serverId: Int): WebSocketRepository {
        val id = validateServerId(serverId)
        return webSocketRepos.getOrCreate(id)
    }

    override suspend fun connectionStateProvider(serverId: Int): ServerConnectionStateProvider {
        val id = validateServerId(serverId)
        return connectionStateProviders.getOrCreate(id)
    }

    private suspend fun getServerIdSanitize(serverId: Int): Int? {
        return if (serverId == SERVER_ID_ACTIVE) {
            localStorage.getInt(PREF_ACTIVE_SERVER)
                ?: servers().maxByOrNull { it.id }?.id
        } else {
            serverId
        }
    }

    private suspend fun validateServerId(serverId: Int): Int {
        val id = checkNotNull(getServerIdSanitize(serverId)) { "Impossible to determine the serverID from $serverId" }
        checkNotNull(serverDao.get(id)) { "No server for ID ($id)" }
        return id
    }
}

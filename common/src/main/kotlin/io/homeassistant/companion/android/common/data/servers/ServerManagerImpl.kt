package io.homeassistant.companion.android.common.data.servers

import io.homeassistant.companion.android.common.data.LocalStorage
import io.homeassistant.companion.android.common.data.authentication.AppLockChanges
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
import io.homeassistant.companion.android.database.server.TemporaryServer
import io.homeassistant.companion.android.database.settings.SettingsDao
import io.homeassistant.companion.android.di.qualifiers.NamedSessionStorage
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    authenticationRepositoryFactory: AuthenticationRepositoryFactory,
    integrationRepositoryFactory: IntegrationRepositoryFactory,
    webSocketRepositoryFactory: WebSocketRepositoryFactory,
    serverConnectionStateProviderFactory: ServerConnectionStateProviderFactory,
    private val prefsRepository: PrefsRepository,
    private val serverDao: ServerDao,
    private val sensorRepository: SensorRepository,
    private val settingsDao: SettingsDao,
    private val mediaControlsDao: MediaControlsDao,
    @NamedSessionStorage private val localStorage: LocalStorage,
    private val appLockChanges: AppLockChanges,
) : ServerManager {

    private val authenticationRepos = ServerMap<AuthenticationRepository>(authenticationRepositoryFactory::create)
    private val integrationRepos = ServerMap<IntegrationRepository>(integrationRepositoryFactory::create)
    private val webSocketRepos = ServerMap(webSocketRepositoryFactory::create)
    private val connectionStateProviders =
        ServerMap<ServerConnectionStateProvider>(serverConnectionStateProviderFactory::create)

    /** Serializes the read-modify-write of [updateServer]. */
    private val updateMutex = Mutex()

    /** Serializes selection and removal: none compares against a pending write, and no server is removed twice. */
    private val selectionMutex = Mutex()

    override suspend fun servers(): List<Server> {
        return serverDao.getAll()
    }

    override val serversFlow: Flow<List<Server>>
        get() = serverDao.getAllFlow()

    override val activeServerIdFlow: Flow<Int?>
        get() = combine(
            serversFlow,
            flow { emitAll(localStorage.observeChanges(PREF_ACTIVE_SERVER) { Unit }) },
        ) { _, _ -> getServer()?.id }.distinctUntilChanged()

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

    override suspend fun addServer(server: TemporaryServer): Int = appLockChanges.changing {
        serverDao.add(Server.fromTemporaryServer(server)).toInt()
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
        if (id == SERVER_ID_ACTIVE) {
            Timber.w("Activate with SERVER_ID_ACTIVE is not doing anything")
            return
        }
        selectionMutex.withLock {
            if (localStorage.getInt(PREF_ACTIVE_SERVER) != id && serverDao.get(id) != null) {
                appLockChanges.changing { localStorage.putInt(PREF_ACTIVE_SERVER, id) }
            }
        }
    }

    override suspend fun updateServer(id: Int, update: ServerUpdater.() -> Unit) {
        updateMutex.withLock {
            val server = getServer(id)
            if (server == null) {
                Timber.w("No server to update for ID ($id)")
                return
            }
            serverDao.update(ServerUpdater(server).apply(update).applyTo(server))
        }
    }

    override suspend fun removeServer(id: Int) = appLockChanges.changing {
        // From the first deleted preference on, an activation of this server must wait and then find it gone.
        selectionMutex.withLock {
            withContext(NonCancellable) {
                val serverId = getServer(id)?.id
                if (serverId == null) {
                    Timber.w("No server to remove for ID ($id)")
                    return@withContext
                }

                authenticationRepository(serverId).deletePreferences()
                integrationRepository(serverId).deletePreferences()
                prefsRepository.removeServer(serverId)
                authenticationRepos.remove(serverId)
                integrationRepos.remove(serverId)
                webSocketRepos[serverId]?.shutdown()
                webSocketRepos.remove(serverId)
                connectionStateProviders.remove(serverId)

                if (localStorage.getInt(PREF_ACTIVE_SERVER) == serverId) localStorage.remove(PREF_ACTIVE_SERVER)
                settingsDao.delete(serverId)
                sensorRepository.removeServer(serverId)
                mediaControlsDao.deleteByServerId(serverId)
                serverDao.delete(serverId)
            }
        }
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
                ?: serverDao.getLastServerId()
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

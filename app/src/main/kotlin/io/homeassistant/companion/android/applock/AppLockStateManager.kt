package io.homeassistant.companion.android.applock

import io.homeassistant.companion.android.common.data.authentication.AppLockChanges
import io.homeassistant.companion.android.common.data.servers.ServerManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Centralizes app lock state operations against a server's integration repository.
 *
 * Settings and Launch share one session lock. Acquire it before any server lookup
 * so a late activation cannot overtake a pause, and a new screen cannot read a half-written session.
 *
 * Both ViewModels start session updates with CoroutineStart.UNDISPATCHED so even a cleared
 * viewModelScope enters the manager. NonCancellable lets the final release wait for a pending
 * write and finish after that scope has been cancelled.
 */
@Singleton
class AppLockStateManager @Inject constructor(
    private val serverManager: ServerManager,
    internal val changes: AppLockChanges,
) {
    /** A per-window token that does not retain the Activity or its ViewModel. */
    internal class Owner

    private val sessionMutex = Mutex()
    private val sessions = mutableMapOf<Owner, Set<Int>>()

    /** The concrete server to check and keep for the lifetime of a foreground session. */
    internal suspend fun activeServerId(): Int? = serverManager.getServer()?.id

    /** Start a session for the current server, or close the same session even after a server switch. */
    internal suspend fun setActiveServerSession(owner: Owner, active: Boolean) = withContext(NonCancellable) {
        sessionMutex.withLock { updateSessions(owner, if (active) setOfNotNull(activeServerId()) else emptySet()) }
    }

    /** Keep exactly these checked servers active until the window switches servers or pauses. */
    internal suspend fun setSessions(owner: Owner, serverIds: Set<Int>) = withContext(NonCancellable) {
        sessionMutex.withLock { updateSessions(owner, serverIds) }
    }

    private suspend fun updateSessions(owner: Owner, serverIds: Set<Int>) {
        val previous = sessions.remove(owner).orEmpty()
        (previous - serverIds).forEach { id ->
            if (sessions.values.none { id in it }) writeSession(id, false)
        }
        if (serverIds.isNotEmpty()) {
            sessions[owner] = serverIds.filterTo(mutableSetOf()) { id ->
                id in previous || sessions.values.any { id in it } || writeSession(id, true)
            }
        }
    }

    private suspend fun writeSession(serverId: Int, active: Boolean): Boolean {
        if (serverManager.getServer(serverId) == null) return false
        return try {
            serverManager.integrationRepository(serverId).setAppActive(active)
            true
        } catch (e: IllegalArgumentException) {
            Timber.w(e, "Cannot set app active $active for server $serverId")
            false
        } catch (e: IllegalStateException) {
            Timber.w(e, "Server $serverId unavailable for session update")
            false
        }
    }

    /**
     * Return whether the user turned app lock on for the given server (or the active server when
     * [serverId] is `null`), regardless of whether the app is currently locked.
     *
     * Returns `false` if the server cannot be resolved or its authentication repository is unavailable.
     */
    suspend fun isAppLockEnabled(serverId: Int? = null): Boolean {
        val resolvedId = serverId ?: ServerManager.SERVER_ID_ACTIVE
        return serverManager.getServer(resolvedId)?.let {
            try {
                serverManager.authenticationRepository(it.id).isLockEnabledRaw()
            } catch (e: IllegalStateException) {
                currentCoroutineContext().ensureActive()
                Timber.w(e, "Cannot determine app lock setting for server $resolvedId")
                false
            }
        } ?: false
    }

    /**
     * Emits whether app lock is enabled for the active server, re-emitting whenever that setting or
     * the registered servers change, and emitting the current value immediately on collection.
     *
     * Emits `false` while no server can be resolved.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun isAppLockEnabledFlow(): Flow<Boolean> = serverManager.activeServerIdFlow.flatMapLatest { lockPreference(it) }

    /** Track both preferences even while Settings is stopped. A change of server also invalidates the session. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun settingsLockFlow(visibleId: Int?): Flow<SettingsLock> =
        serverManager.activeServerIdFlow.flatMapLatest { activeId ->
            val visible = visibleId?.takeUnless { it == activeId }
            combine(lockPreference(activeId), lockPreference(visible)) { activeEnabled, visibleEnabled ->
                SettingsLock(activeId, visibleId, activeEnabled, visibleEnabled)
            }
        }.distinctUntilChanged()

    private fun lockPreference(serverId: Int?): Flow<Boolean> = flow {
        val repository = try {
            serverId?.let { serverManager.authenticationRepository(it) }
        } catch (e: IllegalStateException) {
            currentCoroutineContext().ensureActive()
            Timber.w(e, "Server $serverId unavailable for app lock observation")
            null
        }
        if (repository == null) emit(false) else emitAll(repository.lockEnabledRawFlow())
    }

    /**
     * Return whether the given server (or the active server when [serverId] is `null`) is locked.
     *
     * Returns `false` if the server cannot be resolved or its integration repository is unavailable.
     */
    suspend fun isAppLocked(serverId: Int? = null): Boolean = sessionMutex.withLock {
        val resolvedId = serverId ?: ServerManager.SERVER_ID_ACTIVE
        serverManager.getServer(resolvedId)?.let {
            try {
                serverManager.integrationRepository(it.id).isAppLocked()
            } catch (e: IllegalStateException) {
                currentCoroutineContext().ensureActive()
                Timber.w(e, "Cannot determine app locked state for server $resolvedId")
                false
            }
        } ?: false
    }
}

internal data class SettingsLock(
    val activeId: Int?,
    val visibleId: Int?,
    val activeEnabled: Boolean,
    val visibleEnabled: Boolean,
) {
    val enabled: Boolean get() = activeEnabled || visibleEnabled
    val serverIds: Set<Int> = setOfNotNull(visibleId, activeId)
}

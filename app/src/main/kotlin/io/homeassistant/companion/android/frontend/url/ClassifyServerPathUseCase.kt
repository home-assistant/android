package io.homeassistant.companion.android.frontend.url

import dagger.hilt.android.scopes.ViewModelScoped
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.webSocketRepositoryOrNull
import io.homeassistant.companion.android.common.data.websocket.WebSocketState
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import timber.log.Timber

/**
 * First path segments under which Home Assistant serves content that is not the frontend
 * (API responses, files of the `www` folder, media, files of custom integrations, static assets).
 */
private val NON_FRONTEND_PATH_SEGMENTS = setOf("api", "local", "media", "hacsfiles", "static")

/**
 * First path segments of the built-in panels of Home Assistant, considered to be the frontend
 * without asking the server for its panels.
 *
 * Each integration registers its own panel through `async_register_built_in_panel`, see
 * https://github.com/search?q=repo%3Ahome-assistant%2Fcore+async_register_built_in_panel&type=code
 */
private val FRONTEND_PATH_SEGMENTS = setOf(
    "lovelace",
    "config",
    "profile",
    "history",
    "logbook",
    "energy",
    "media-browser",
    "todo",
    "calendar",
    // Redirects of the `my` integration, used by the my.home-assistant.io links
    "_my_redirect",
    "marketplace",
    // Panel of the HACS custom integration, redirected to the marketplace by the servers having it
    "hacs",
    // Former panels, redirected by the server to `config` and `todo`
    "developer-tools",
    "shopping-list",
)

/** What Home Assistant serves under a path of the server. */
sealed interface ServerPathType {
    /** The path is served by the frontend. */
    data object Frontend : ServerPathType

    /** The path is served by something else than the frontend (API, file, ...). */
    data object NotFrontend : ServerPathType

    /**
     * The path could not be classified. It can be a frontend panel hidden from the user, for
     * which the frontend shows the default panel, or content that is not the frontend.
     */
    data object Unknown : ServerPathType

    /** The path could not be classified because the panels of the server could not be retrieved. */
    data object PanelsUnavailable : ServerPathType

    /** The path could not be classified because the server rejected the access token. */
    data object Unauthorized : ServerPathType
}

/**
 * Classifies a path of the server the same way Home Assistant does: the frontend is served on the
 * root and on the paths starting with the url path of a panel, anything else is not the frontend.
 *
 * The url paths of the panels are kept in memory for the lifetime of the frontend screen, to not
 * ask the server for its panels on every classification.
 */
@ViewModelScoped
class ClassifyServerPathUseCase @Inject constructor(private val serverManager: ServerManager) {

    /** Also makes concurrent callers wait for the fetch in progress instead of starting their own. */
    private val mutex = Mutex()
    private val panelUrlPathsByServer = mutableMapOf<Int, Set<String>>()

    /**
     * Classifies the path of [url], which must be on the origin of the server [serverId].
     *
     * The panels returned to a user who is not an admin leave out the panels restricted to
     * admins, so a path outside of the panels is only [ServerPathType.NotFrontend] for an admin
     * or when it starts with a segment known to not be the frontend.
     */
    suspend operator fun invoke(serverId: Int, url: HttpUrl): ServerPathType {
        val firstSegment = url.pathSegments.first()
        return when {
            firstSegment.isEmpty() || firstSegment in FRONTEND_PATH_SEGMENTS -> ServerPathType.Frontend
            firstSegment in NON_FRONTEND_PATH_SEGMENTS -> ServerPathType.NotFrontend
            else -> classifyWithPanels(serverId = serverId, firstSegment = firstSegment)
        }
    }

    private suspend fun classifyWithPanels(serverId: Int, firstSegment: String): ServerPathType {
        val panelUrlPaths = getPanelUrlPaths(serverId = serverId, expectedUrlPath = firstSegment)
        return when {
            panelUrlPaths == null -> if (isUnauthorized(serverId)) {
                ServerPathType.Unauthorized
            } else {
                ServerPathType.PanelsUnavailable
            }
            firstSegment in panelUrlPaths -> ServerPathType.Frontend
            isAdmin(serverId) -> ServerPathType.NotFrontend
            else -> ServerPathType.Unknown
        }
    }

    /**
     * Returns the url paths kept in memory when they contain [expectedUrlPath]. Otherwise they are
     * fetched again, since a panel can be added to the server at any time.
     */
    private suspend fun getPanelUrlPaths(serverId: Int, expectedUrlPath: String): Set<String>? = mutex.withLock {
        panelUrlPathsByServer[serverId]?.takeIf { expectedUrlPath in it }
            ?: fetchPanelUrlPaths(serverId)?.also { panelUrlPathsByServer[serverId] = it }
    }

    private suspend fun isUnauthorized(serverId: Int): Boolean =
        serverManager.webSocketRepositoryOrNull(serverId)?.getConnectionState() == WebSocketState.Unauthorized

    private suspend fun fetchPanelUrlPaths(serverId: Int): Set<String>? {
        val panels = try {
            serverManager.webSocketRepositoryOrNull(serverId)?.getPanels()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to get the panels of server $serverId")
            return null
        }
        if (panels == null) Timber.w("Panels not available for server $serverId")
        return panels?.map { it.urlPath }?.toSet()
    }

    private suspend fun isAdmin(serverId: Int): Boolean = serverManager.getServer(serverId)?.user?.isAdmin == true
}

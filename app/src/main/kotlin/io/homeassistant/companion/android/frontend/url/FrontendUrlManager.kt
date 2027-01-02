package io.homeassistant.companion.android.frontend.url

import dagger.hilt.android.scopes.ViewModelScoped
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.frontend.session.ServerSessionManager
import io.homeassistant.companion.android.util.UrlUtil
import io.homeassistant.companion.android.util.compose.webview.EXTERNAL_AUTH_QUERY_PARAM
import io.homeassistant.companion.android.util.hasSameOrigin
import io.homeassistant.companion.android.util.sensitive
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber

private const val MORE_INFO_ENTITY_ID_QUERY_PARAM = "more-info-entity-id"

/**
 * Manages URL resolution and security checks for the frontend.
 *
 * This class handles:
 * - Server URL resolution with path handling
 * - Session authentication verification
 * - Insecure connection detection
 * - Security level configuration tracking
 * - Adding `external_auth=1` query parameter to signal the Home Assistant frontend
 *   that authentication will be provided via the JavaScript bridge
 */
@ViewModelScoped
class FrontendUrlManager @Inject constructor(
    private val serverManager: ServerManager,
    private val sessionManager: ServerSessionManager,
    private val classifyServerPath: ClassifyServerPathUseCase,
) {

    /**
     * Tracks whether the ConnectionSecurityLevel has been shown for each server
     * during this viewModel lifecycle. Once shown for a specific server, the screen
     * won't be shown again for that server.
     *
     * Key: server ID, Value: `true` if already shown
     */
    private val connectionSecurityLevelShown = hashMapOf<Int, Boolean>()

    /**
     * Retrieve URL for server. Returns a Flow that emits URL updates when connection state changes.
     *
     * The target is only applied to the first emission to handle deep links.
     * Subsequent emissions (e.g., when switching between internal/external URLs) load only the base URL.
     *
     * @param serverId The server ID to use (can be [ServerManager.SERVER_ID_ACTIVE])
     * @param target The frontend destination to open on the initial URL (e.g., a deep link)
     * @return Flow of [UrlLoadResult] that emits when URL state changes
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun serverUrlFlow(serverId: Int, target: FrontendTarget): Flow<UrlLoadResult> = flow {
        val server = serverManager.getServer(serverId)
        if (server == null) {
            Timber.e("Server not found for id: $serverId")
            emit(UrlLoadResult.ServerNotFound(serverId))
            return@flow
        }

        val actualServerId = server.id
        if (!sessionManager.isSessionConnected(actualServerId)) {
            Timber.w("Session not connected for server: $actualServerId")
            emit(UrlLoadResult.SessionNotConnected(actualServerId))
            return@flow
        }

        serverManager.activateServer(actualServerId)

        var targetConsumed = false
        // A new URL cancels the handling of the previous one, which can be waiting for the server
        val results = serverManager.connectionStateProvider(actualServerId).urlFlow().mapLatest { urlState ->
            val currentTarget = if (targetConsumed) FrontendTarget.Default else target

            // The session can be lost while the URLs are observed, a new URL must not load the frontend again
            val result = if (sessionManager.isSessionConnected(actualServerId)) {
                handleUrlState(serverId = actualServerId, urlState = urlState, target = currentTarget)
            } else {
                Timber.w("Session not connected for server: $actualServerId")
                UrlLoadResult.SessionNotConnected(actualServerId)
            }
            // Only consume the target when a URL was actually loaded with it
            if (urlState is UrlState.HasUrl && result !is UrlLoadResult.PanelsUnavailable) {
                targetConsumed = true
            }
            result
        }
        emitAll(results)
    }

    private suspend fun handleUrlState(serverId: Int, urlState: UrlState, target: FrontendTarget): UrlLoadResult {
        return when (urlState) {
            is UrlState.HasUrl -> {
                buildUrl(
                    baseUrl = urlState.url?.toHttpUrlOrNull(),
                    serverId = serverId,
                    target = target,
                )
            }

            UrlState.InsecureState -> {
                Timber.w("Insecure connection blocked for server: $serverId")
                val securityState = serverManager.connectionStateProvider(serverId).getSecurityState()
                UrlLoadResult.InsecureBlocked(
                    serverId = serverId,
                    missingHomeSetup = !securityState.hasHomeSetup,
                    missingLocation = !securityState.locationEnabled,
                )
            }
        }
    }

    private suspend fun buildUrl(baseUrl: HttpUrl?, serverId: Int, target: FrontendTarget): UrlLoadResult {
        val resolved = resolveTarget(baseUrl = baseUrl, serverId = serverId, target = target)
        val url = resolved.url
        return when {
            url == null -> {
                Timber.e("No valid URL available for server $serverId")
                UrlLoadResult.NoUrlAvailable(serverId)
            }

            // An absolute target can point anywhere, only the server origin can be used as frontend
            baseUrl == null || !url.hasSameOrigin(baseUrl) -> {
                Timber.w("Target ${sensitive(url.toString())} is outside the server origin, opening externally")
                UrlLoadResult.ExternalUrl(url = url.toString(), serverId = serverId)
            }

            isSecurityLevelRequired(serverId) -> {
                Timber.d("Security level not set for server $serverId, showing SecurityLevelRequired")
                UrlLoadResult.SecurityLevelRequired(serverId)
            }

            else -> resultForSameOriginUrl(
                baseUrl = baseUrl,
                url = url,
                serverId = serverId,
                moreInfoEntityIdForJs = resolved.moreInfoEntityIdForJs,
            )
        }
    }

    /**
     * Classifies the path of [url], which must be on the origin of the server [serverId], to tell
     * whether the WebView can navigate to it.
     */
    suspend fun classifyServerUrl(serverId: Int, url: HttpUrl): ServerPathType =
        classifyServerPath(serverId = serverId, url = url)

    /**
     * Builds the result for [url], which is on the server origin. The WebView gives the page
     * access to the JavaScript bridge, so only the frontend can be loaded in it.
     */
    private suspend fun resultForSameOriginUrl(
        baseUrl: HttpUrl,
        url: HttpUrl,
        serverId: Int,
        moreInfoEntityIdForJs: String?,
    ): UrlLoadResult {
        val pathType = classifyServerPath(serverId = serverId, url = url).let { pathType ->
            // A rejected access token is replaced when the session is still valid, then the path can be classified
            if (pathType == ServerPathType.Unauthorized && sessionManager.refreshSession(serverId)) {
                classifyServerPath(serverId = serverId, url = url)
            } else {
                pathType
            }
        }
        return when (pathType) {
            ServerPathType.Frontend -> frontendUrl(url, serverId, moreInfoEntityIdForJs)

            ServerPathType.NotFrontend -> {
                Timber.w("Target ${sensitive(url.toString())} is not a frontend page, opening outside the WebView")
                UrlLoadResult.NonFrontendUrl(url = url.toString(), serverId = serverId)
            }

            ServerPathType.Unknown -> {
                Timber.w("Target ${sensitive(url.toString())} is not a known frontend page, loading the server URL")
                frontendUrl(baseUrl, serverId, moreInfoEntityIdForJs)
            }

            // Asking for the panels refreshes an expired access token, which ends the session when it is refused
            ServerPathType.Unauthorized, ServerPathType.PanelsUnavailable -> if (
                !sessionManager.isSessionConnected(serverId)
            ) {
                Timber.w("Session lost for server: $serverId")
                UrlLoadResult.SessionNotConnected(serverId)
            } else {
                Timber.w("Target ${sensitive(url.toString())} cannot be classified without the panels")
                // The WebView loads the URL of the error state, only the server URL is known to be the frontend
                UrlLoadResult.PanelsUnavailable(
                    url = frontendUrl(baseUrl, serverId, moreInfoEntityId = null).url,
                    targetUrl = url.toString(),
                    serverId = serverId,
                )
            }
        }
    }

    private fun frontendUrl(url: HttpUrl, serverId: Int, moreInfoEntityId: String?): UrlLoadResult.Success {
        // Signal the frontend that authentication is provided through the JavaScript bridge
        val urlWithAuth = url.newBuilder().setQueryParameter(EXTERNAL_AUTH_QUERY_PARAM, "1").build().toString()
        Timber.d("Loading server URL: ${sensitive(urlWithAuth)}")
        return UrlLoadResult.Success(url = urlWithAuth, serverId = serverId, moreInfoEntityId = moreInfoEntityId)
    }

    /**
     * Resolves [target] against [baseUrl]. The resulting URL is `null` when it cannot be resolved
     * to a valid HTTP(S) URL.
     */
    private suspend fun resolveTarget(baseUrl: HttpUrl?, serverId: Int, target: FrontendTarget): ResolvedTarget {
        return when (target) {
            FrontendTarget.Default -> ResolvedTarget(url = baseUrl)

            is FrontendTarget.Path -> ResolvedTarget(
                url = UrlUtil.handle(baseUrl?.toUrl(), target.path)?.toHttpUrlOrNull(),
            )

            is FrontendTarget.EntityMoreInfo -> if (supportsMoreInfoQueryParam(serverId)) {
                // The query builder percent-encodes the entity id
                val url = baseUrl
                    ?.newBuilder()
                    ?.addQueryParameter(MORE_INFO_ENTITY_ID_QUERY_PARAM, target.entityId)
                    ?.build()
                ResolvedTarget(url = url)
            } else {
                ResolvedTarget(url = baseUrl, moreInfoEntityIdForJs = target.entityId)
            }
        }
    }

    private suspend fun isSecurityLevelRequired(serverId: Int): Boolean {
        return shouldSetSecurityLevel(serverId) && !connectionSecurityLevelShown.getOrPut(serverId) { false }
    }

    /**
     * Whether the server honors the `more-info-entity-id` URL query parameter (HA 2025.6+). Older
     * servers ignore it, so the more-info dialog must be opened via JavaScript after the page loads.
     */
    private suspend fun supportsMoreInfoQueryParam(serverId: Int): Boolean {
        return serverManager.getServer(serverId)?.version?.isAtLeast(2025, 6, 0) == true
    }

    private suspend fun shouldSetSecurityLevel(serverId: Int): Boolean {
        val connection = serverManager.getServer(serverId)?.connection ?: return false
        if (!connection.hasPlainTextUrl) {
            return false
        }
        return connection.allowInsecureConnection == null
    }

    /**
     * Mark security level as shown for a given server.
     *
     * After calling this, [serverUrlFlow] will no longer return [UrlLoadResult.SecurityLevelRequired]
     * for this server during the current session.
     *
     * @param serverId The server ID that had security level shown
     */
    fun onSecurityLevelShown(serverId: Int) {
        connectionSecurityLevelShown[serverId] = true
    }
}

/**
 * A [FrontendTarget] resolved against the server URL.
 *
 * @property url The URL to load, `null` when the target cannot be resolved to a valid HTTP(S) URL
 * @property moreInfoEntityIdForJs Entity whose more-info dialog must be opened via JavaScript once
 *   the page has loaded, for servers that ignore the `more-info-entity-id` URL parameter
 */
private data class ResolvedTarget(val url: HttpUrl?, val moreInfoEntityIdForJs: String? = null)

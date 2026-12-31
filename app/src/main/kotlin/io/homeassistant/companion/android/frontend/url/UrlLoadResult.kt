package io.homeassistant.companion.android.frontend.url

/**
 * Result of loading a server URL from [FrontendUrlManager.serverUrlFlow].
 *
 * Each result type indicates either success or a specific condition that prevents
 * loading the frontend, allowing the UI to show the appropriate screen.
 */
sealed interface UrlLoadResult {

    /**
     * URL ready to load in the WebView.
     *
     * @property moreInfoEntityId When non-null, the more-info dialog for this entity must be opened
     *   via JavaScript once the page has loaded. Used as a fallback for servers older than HA 2025.6,
     *   which ignore the `more-info-entity-id` URL parameter.
     */
    data class Success(val url: String, val serverId: Int, val moreInfoEntityId: String? = null) : UrlLoadResult

    /**
     * Server not found in the database.
     *
     * This typically indicates the server was deleted or an invalid ID was provided.
     *
     * @property serverId The server ID that was not found
     */
    data class ServerNotFound(val serverId: Int) : UrlLoadResult

    /**
     * No session is stored for the server. The user needs to log in again.
     *
     * This occurs when the server has no [io.homeassistant.companion.android.common.data.authentication.SessionState.STORED]
     * session, indicating the stored credentials are invalid or expired.
     *
     * @property serverId The server ID with unauthenticated session
     */
    data class SessionNotStored(val serverId: Int) : UrlLoadResult

    /**
     * Insecure (HTTP) connection was blocked based on user's security settings.
     *
     * The UI should show the blocked insecure connection screen with options
     * to configure home network detection or proceed anyway.
     *
     * @property serverId The server ID with blocked insecure connection
     * @property missingHomeSetup `true` if home network Wi-Fi SSID/BSSID is not configured
     * @property missingLocation `true` if location permission is needed for home network detection
     */
    data class InsecureBlocked(val serverId: Int, val missingHomeSetup: Boolean, val missingLocation: Boolean) :
        UrlLoadResult

    /**
     * Server has a plain-text (HTTP) URL but the user hasn't configured their security preference.
     *
     * The UI should show the security level configuration screen where the user
     * can choose to allow or block insecure connections. After configuration,
     * call [FrontendUrlManager.onSecurityLevelShown] to proceed.
     *
     * @property serverId The server ID requiring security level configuration
     */
    data class SecurityLevelRequired(val serverId: Int) : UrlLoadResult

    /**
     * No URL could be resolved for the server.
     *
     * This can occur when neither internal nor external URL is configured,
     * or when the URL cannot be parsed.
     *
     * @property serverId The server ID with no available URL
     */
    data class NoUrlAvailable(val serverId: Int) : UrlLoadResult

    /**
     * The target resolved to a URL outside the server origin.
     *
     * It must not be loaded in the WebView.
     *
     * @property url The URL to open externally
     * @property serverId The server ID the target was requested for
     */
    data class ExternalUrl(val url: String, val serverId: Int) : UrlLoadResult

    /**
     * The target could not be classified as a frontend page because the panels of the server
     * could not be retrieved.
     *
     * @property url The URL of the server, without the target that could not be classified
     * @property targetUrl The URL the target resolved to, which must not be loaded in the WebView
     * @property serverId The server ID whose panels are not available
     */
    data class PanelsUnavailable(val url: String, val targetUrl: String, val serverId: Int) : UrlLoadResult

    /**
     * The target is on the server origin but is not a frontend page (e.g. a file under `/local/`).
     *
     * It must not be loaded in the WebView, which is reserved for the frontend.
     *
     * @property url The URL to open outside the WebView
     * @property serverId The server ID the target was requested for
     */
    data class NonFrontendUrl(val url: String, val serverId: Int) : UrlLoadResult
}

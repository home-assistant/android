package io.homeassistant.companion.android.util

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val HTTP_SCHEME = "http"
private const val HTTPS_SCHEME = "https"
private val ALLOWED_SCHEMES = setOf(HTTP_SCHEME, HTTPS_SCHEME)

/**
 * Tracks reverse-proxy authentication portal origins (such as Authelia) during in-app navigation
 * so that main-frame redirects and form navigations on the auth portal remain within the WebView
 * while external links are opened in an external browser.
 */
class SsoAuthFlowTracker {

    private val trackedAuthOrigins = mutableSetOf<HttpUrl>()

    /**
     * Returns whether [uriString] downgrades a secure [serverOrigin] to HTTP.
     */
    fun isHttpsDowngrade(uriString: String, serverOrigin: HttpUrl): Boolean =
        serverOrigin.isHttps && uriString.toHttpUrlOrNull()?.scheme == HTTP_SCHEME

    /**
     * Determines whether [uriString] should be allowed to load in the WebView as part of an active
     * SSO authentication flow.
     *
     * @param uriString The target URI string being navigated to.
     * @param isForMainFrame Whether the request target is the main frame.
     * @param isRedirect Whether the navigation was initiated by a server-side HTTP redirect.
     * @param serverOrigin The Home Assistant server origin.
     * @param isServerOriginMatch Whether [uriString] matches the Home Assistant server host/origin.
     * @return `true` if the navigation should remain in the WebView; `false` if it should be handled externally.
     */
    fun shouldAllowNavigation(
        uriString: String,
        isForMainFrame: Boolean,
        isRedirect: Boolean,
        serverOrigin: HttpUrl,
        isServerOriginMatch: Boolean,
    ): Boolean {
        val targetUrl = uriString.toHttpUrlOrNull()
        return when {
            targetUrl == null || targetUrl.scheme !in ALLOWED_SCHEMES -> false

            // Do not allow https -> http downgrade
            serverOrigin.isHttps && !targetUrl.isHttps -> false

            isServerOriginMatch -> {
                reset()
                true
            }

            extractOrigin(targetUrl) in trackedAuthOrigins -> true

            isForMainFrame && isRedirect -> {
                trackedAuthOrigins.add(extractOrigin(targetUrl))
                true
            }

            else -> false
        }
    }

    /**
     * Registers a known auth portal [url] (for example discovered via proxy probe) so subsequent
     * navigations on its origin are permitted in the WebView.
     */
    fun registerTrackedOrigin(url: String) {
        val httpUrl = url.toHttpUrlOrNull() ?: return
        trackedAuthOrigins.add(extractOrigin(httpUrl))
    }

    /**
     * Returns `true` if [url] shares an origin with any tracked auth portal.
     */
    fun isTrackedAuthUrl(url: String?): Boolean {
        val httpUrl = url?.toHttpUrlOrNull() ?: return false
        return extractOrigin(httpUrl) in trackedAuthOrigins
    }

    /**
     * Clears all tracked auth portal origins.
     */
    fun reset() {
        trackedAuthOrigins.clear()
    }

    private fun extractOrigin(url: HttpUrl): HttpUrl {
        return HttpUrl.Builder()
            .scheme(url.scheme)
            .host(url.host)
            .port(url.port)
            .build()
    }
}

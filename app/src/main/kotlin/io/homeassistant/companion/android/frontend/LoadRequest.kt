package io.homeassistant.companion.android.frontend

import io.homeassistant.companion.android.util.compose.webview.BLANK_URL

/** What the WebView is asked to load. */
sealed interface LoadRequest {
    val url: String

    /** Clears the WebView of any previously loaded page. */
    data object Blank : LoadRequest {
        override val url: String = BLANK_URL
    }

    /**
     * A single attempt to load the frontend at [url].
     *
     * Must not be a data class: the WebView reloads only when the request changes, so retrying the
     * same [url] needs a new instance that is not equal to the previous one.
     */
    class Frontend(override val url: String) : LoadRequest
}

package io.homeassistant.companion.android.frontend.session

import io.homeassistant.companion.android.frontend.error.FrontendConnectionError

/**
 * Result of retrieving external authentication.
 */
sealed interface ExternalAuthResult {
    /**
     * Auth retrieved successfully.
     *
     * @property callbackScript JavaScript callback to execute with auth token
     */
    data class Success(val callbackScript: String) : ExternalAuthResult

    /**
     * Auth retrieval failed.
     *
     * @property callbackScript JavaScript callback to execute with failure status
     * @property error Non-null if the session is lost - otherwise it is an unknown error
     */
    data class Failed(val callbackScript: String, val error: FrontendConnectionError?) : ExternalAuthResult
}

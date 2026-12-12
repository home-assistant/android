package io.homeassistant.companion.android.common.data.websocket

/**
 * Represents the state of a WebSocket connection
 */
sealed interface WebSocketState {

    /** No usable connection: not started, connecting, or closed. */
    data object Inactive : WebSocketState

    /** The last connection ended because the server rejected the access token. */
    data object Unauthorized : WebSocketState

    /** Connected and authenticated. */
    data object Active : WebSocketState
}

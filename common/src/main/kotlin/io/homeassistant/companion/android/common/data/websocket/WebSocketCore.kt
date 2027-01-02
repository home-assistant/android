package io.homeassistant.companion.android.common.data.websocket

import io.homeassistant.companion.android.common.data.network.NetworkChangeObserver
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketCoreImpl
import io.homeassistant.companion.android.common.data.websocket.impl.entities.RawMessageSocketResponse
import io.homeassistant.companion.android.common.util.di.SuspendProvider
import io.homeassistant.companion.android.database.server.Server
import javax.inject.Inject
import javax.inject.Provider
import kotlin.time.Duration
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import okhttp3.OkHttpClient

/**
 * This interface provides a low-level abstraction for interacting with the Home Assistant WebSocket API.
 *
 * **Key Responsibilities:**
 *   - Establishing and maintaining a WebSocket connection.
 *   - Handling authentication with Home Assistant.
 *   - Sending and receiving structured and raw messages.
 *   - Subscribing to and receiving events.
 *   - Managing the WebSocket connection lifecycle.
 *
 * Implementations of this interface handle the underlying network communication and basic message serialization/deserialization.
 *
 * It is meant to stay as minimal as possible to ease the maintenance of this complicated piece.
 *
 * All the method are thread safe.
 *
 * For reference check [Websocket core documentation](https://contributors.home-assistant.io/core/internals/websocket-api/)
 */
internal interface WebSocketCore {
    /**
     * Returns the current state of the WebSocket connection.
     */
    fun getConnectionState(): WebSocketState

    /**
     * Sends a message over the WebSocket connection and waits for a response.
     *
     * @param request The message to send.
     * @return The response from the server, or `null` if the message could not be sent.
     */
    suspend fun sendMessage(request: Map<String, Any?>): RawMessageSocketResponse?
    suspend fun sendMessage(request: WebSocketRequest): RawMessageSocketResponse?

    /**
     * Sends binary data over the WebSocket connection.
     *
     * @param data The binary data to send. Maximum size of 16MiB
     * @return `true` if the data was sent successfully, `false` otherwise.
     */
    suspend fun sendBytes(data: ByteArray): Boolean

    /**
     * Sends an application-level ping and verifies that the connection is alive.
     *
     * If no pong is received while the connection is believed to be established, this indicates a
     * silently dropped connection. The function will properly handle this as a closed connection
     * and try restoring any active subscriptions.
     *
     * @return `true` if a pong was received, `false` otherwise.
     */
    suspend fun ping(): Boolean

    /**
     * Get a Flow for listening to the events of a subscription on the websocket connection. The
     * subscription starts when the Flow is collected, and is cancelled using `unsubscribe_events`
     * when there are no more listeners. Identical subscriptions share one subscription, unless
     * [reconnectPolicy] is [SubscriptionReconnectPolicy.Complete], which always starts a
     * subscription of its own.
     *
     * When the subscription cannot be established the Flow completes without any event, and
     * collecting it again makes a new attempt.
     *
     * @param type value for the `type` key in the subscription message, for example `subscribe_events`
     * @param data a key/value map of additional data to be included in the subscription message, for
     *             example the `event_type` + value when subscribing with `subscribe_events`
     * @param timeout timeout until the subscription is ended after the flow is no longer collected.
     *                Ignored with [SubscriptionReconnectPolicy.Complete], whose Flow is not shared.
     * @param reconnectPolicy what happens to the subscription when the connection is lost
     * @return a Flow that will emit messages delivered to this subscription
     */
    fun <T : Any> subscribeTo(
        type: String,
        data: Map<String, Any?> = emptyMap(),
        timeout: Duration = Duration.ZERO,
        reconnectPolicy: SubscriptionReconnectPolicy = SubscriptionReconnectPolicy.Resubscribe,
    ): Flow<T>

    /**
     * Starts a subscription of its own, returns the first event it delivers and ends it. Use it
     * for commands answering with the events of a subscription, like the states `subscribe_entities`
     * starts with, which an existing subscription shared through [subscribeTo] doesn't replay.
     *
     * The event is waited for as long as the connection lasts: callers bound the wait themselves,
     * the subscription ends when they are cancelled.
     *
     * @param type value for the `type` key in the subscription message
     * @param data a key/value map of additional data to be included in the subscription message
     * @return the first event, or `null` if the subscription failed or ended without an event
     */
    suspend fun <T : Any> firstEventOf(type: String, data: Map<String, Any?> = emptyMap()): T?

    fun shutdown()

    suspend fun server(): Server?
}

/** What [WebSocketCore.subscribeTo] does with a subscription when the connection is lost. */
internal sealed interface SubscriptionReconnectPolicy {
    /** Subscribe again once reconnected; the Flow keeps emitting across connections. */
    data object Resubscribe : SubscriptionReconnectPolicy

    /**
     * Complete the Flow instead of subscribing again: the server dropped the state behind the
     * subscription with the connection, and replaying the command would create new state the
     * collector does not expect.
     *
     * Such a subscription belongs to its caller, so it is never shared: every call starts a
     * subscription of its own, even for an identical message, and its Flow is collected once.
     * For example each `camera/webrtc/offer` opens a WebRTC session on the server that is tied to
     * one peer connection: a second caller joining it would receive the answer and candidates of
     * a session it did not negotiate, and the first collector leaving would close it for both.
     */
    data object Complete : SubscriptionReconnectPolicy
}

internal class WebSocketCoreFactory @Inject constructor(
    private val okHttpClientProvider: SuspendProvider<OkHttpClient>,
    // Use a Provider to avoid a dependency circle since serverManager needs the factory
    private val serverManagerProvider: Provider<ServerManager>,
    private val networkChangeObserver: NetworkChangeObserver,
) {

    suspend fun create(serverId: Int): WebSocketCore {
        return WebSocketCoreImpl(
            okHttpClient = okHttpClientProvider(),
            serverManager = serverManagerProvider.get(),
            serverId = serverId,
            activeNetworks = networkChangeObserver.activeNetworkChange
                .mapNotNull { it.handle }
                .distinctUntilChanged(),
        )
    }
}

/**
 * Exception thrown when a WebSocket operation fails.
 *
 * This exception is used to signal failures in the WebSocket communication layer,
 * such as when attempting to send a message without an active connection or when
 * the underlying send operation fails.
 */
class HAWebSocketException(override val message: String?) : Exception()

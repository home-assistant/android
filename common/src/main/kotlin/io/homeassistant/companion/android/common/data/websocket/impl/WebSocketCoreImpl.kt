package io.homeassistant.companion.android.common.data.websocket.impl

import androidx.annotation.GuardedBy
import androidx.annotation.VisibleForTesting
import io.homeassistant.companion.android.common.data.HomeAssistantApis.Companion.USER_AGENT
import io.homeassistant.companion.android.common.data.HomeAssistantApis.Companion.USER_AGENT_STRING
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.common.data.websocket.HAWebSocketException
import io.homeassistant.companion.android.common.data.websocket.SubscriptionReconnectPolicy
import io.homeassistant.companion.android.common.data.websocket.WebSocketCore
import io.homeassistant.companion.android.common.data.websocket.WebSocketRequest
import io.homeassistant.companion.android.common.data.websocket.WebSocketState
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.EVENT_AREA_REGISTRY_UPDATED
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.EVENT_DEVICE_REGISTRY_UPDATED
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.EVENT_ENTITY_REGISTRY_UPDATED
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.EVENT_STATE_CHANGED
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_ASSIST_PIPELINE_RUN
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_CAMERA_WEBRTC_OFFER
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_RENDER_TEMPLATE
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_SUBSCRIBE_TRIGGER
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AreaRegistryUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineError
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEventType
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineIntentEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineIntentProgress
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineIntentStart
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunStart
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineSttEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineTtsEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AuthInvalidSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AuthOkSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AuthRequiredSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CompressedStateChangedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.DeviceRegistryUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.EntityRegistryUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.EventResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.EventSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.MessageSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.PongSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.RawMessageSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.SocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.StateChangedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.TemplateUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.TriggerEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.UnknownTypeSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.WebRtcEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.webRtcJsonMapper
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.common.util.MapAnySerializer
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.util.sensitive
import java.io.IOException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import timber.log.Timber

private val DELAY_BEFORE_RECONNECT = 10.seconds

/** Upper bound for the backoff between reconnection attempts while the server stays unreachable. */
private val MAX_DELAY_BEFORE_RECONNECT = 2.minutes

/** Close code sent when the app is done with the connection (going away, RFC 6455 section 7.4.1). */
private const val GOING_AWAY_CLOSE_CODE = 1001

/**
 * Implementation of the [WebSocketCore] interface for managing WebSocket connections to a Home Assistant server.
 *
 * ### Implementation Details:
 *
 * #### Message handling:
 * - Each socket has its own listener and is exposed as an [AuthenticatedSocket] once it passed the authentication, so nothing of a previous socket can reach the current one.
 * - All incoming messages are handled by [onMessage], parsed, and dispatched to their appropriate handlers based on their types and IDs.
 * - Messages are processed sequentially by the single collector of the socket, ensuring that each message is handled in order without race conditions.
 * - The [activeMessages] map is used to track requests and their corresponding IDs. If no matching ID is found or an error occurs, the message is dropped.
 *
 * #### Connection lifecycle:
 * - The WebSocket connection will automatically close itself after the last subscription created with [subscribeTo] is dismissed.
 * - Calling [sendMessage] will open the connection if it is closed. Once the connection is open, it remains open and does not close automatically.
 * - If the connection is lost or closed, the implementation waits for [DELAY_BEFORE_RECONNECT] before attempting to reconnect.
 * - When [activeNetworks] reports a switch to another network, an authenticated connection is closed and reopened right away, since a socket bound to the previous network may stay silently broken until the ping times out.
 *
 * #### Reconnection and re-subscription:
 * - On failure or when the socket is closing, if there are active subscriptions created with [subscribeTo], the implementation will automatically retry to open the connection until it succeeds.
 * - Upon reconnection, the implementation resubscribes to all active subscriptions to ensure continuity. Each attempt is tracked as an [ActiveMessage.Reconnecting] entry until the server acknowledges it.
 * - A subscription created with [SubscriptionReconnectPolicy.Complete] is not restored: its Flow completes when the connection is lost, and it does not keep the connection alive for reconnection.
 * - A subscription the server actively rejects is retried indefinitely with capped backoff — it is never abandoned while its collector is still listening. An attempt that receives no answer cancels the socket so restoration resumes on a clean connection where no ambiguous acceptance can linger.
 * - Restoration always starts when a connection is established, whoever established it: any subscription still tracked from a previous connection is restored (for example after the reconnection loop gave up on an authentication failure and a later [sendMessage] reconnects).
 *
 * #### Supported features:
 * - If the connected server version is 2022.9 or above, the implementation automatically sends a `supported_features` message after the connection is established.
 *
 * #### Threading:
 * - A connection runs in one coroutine from the observation of the URL to the end of its socket, the replacement of the current connection is protected by [connectedMutex].
 * - Outbound messages are serialized through a dedicated channel to ensure ordering.
 * - The [eventSubscriptionMutex] ensures that only one subscription is created for multiple invocations with the same parameters.
 * - The implementation uses coroutines extensively for asynchronous operations, ensuring non-blocking behavior.
 *
 * @param okHttpClient The HTTP client used to establish the WebSocket connection.
 * @param serverManager Manages server configurations and authentication.
 * @param serverId The ID of the server to connect to.
 * @param wsScope The coroutine scope used for WebSocket operations. Defaults to a scope with `Dispatchers.IO`.
 * @param backgroundScope A dedicated scope for background tasks, primarily used for testing.
 * @param activeNetworks Emits the handle of the network used by default each time it changes.
 */
internal class WebSocketCoreImpl(
    private val okHttpClient: OkHttpClient,
    private val serverManager: ServerManager,
    private val serverId: Int,
    private val wsScope: CoroutineScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() +
            CoroutineExceptionHandler { ctx, err -> Timber.e(err, "Uncaught exception in WebSocketCoreImpl") },
    ),
    // We need a dedicated scope in test to control job that are in background
    private val backgroundScope: CoroutineScope = wsScope,
    private val activeNetworks: Flow<Long> = emptyFlow(),
) : WebSocketCore {

    /**
     * Tracks active WebSocket requests by their unique IDs.
     * We never modify the entries in the map, only add or remove.
     */
    @VisibleForTesting
    val activeMessages = ConcurrentHashMap<Long, ActiveMessage>()

    // Each message that we send needs a unique ID to match it to the answer
    private val id = AtomicLong(1)

    /**
     * The connection being established or established, null when there is none.
     *
     * **Thread safety:** Written while holding [connectedMutex], read from anywhere.
     */
    @Volatile
    private var connection: Connection? = null

    /**
     * How the last connection ended, null when none ended yet or since a new one started.
     *
     * **Thread safety:** Written while holding [connectedMutex], read from anywhere.
     */
    @Volatile
    private var lastConnectionEnd: ConnectionEndReason? = null

    /**
     * The senders counted from before they connect until their message is sent, so [closeIfIdle]
     * does not close the connection they are about to use.
     */
    private val pendingSends = AtomicInteger(0)

    /**
     * The job reconnecting after a connection was lost while subscriptions are still tracked,
     * replaced on each closing so only one runs at a time.
     */
    @GuardedBy("connectedMutex")
    private var reconnectJob: Job? = null

    /**
     * Protects the changes of [connection], [lastConnectionEnd] and [reconnectJob], and the cleanup
     * of a connection that ended, so a connection starting, being established, ending and being
     * closed are seen one after the other. Never held while waiting for the server.
     */
    private val connectedMutex = Mutex()

    /**
     * Protects subscription operations to ensure only one subscription is created
     * for multiple invocations with the same parameters. Also guards unsubscription
     * during flow cancellation.
     */
    private val eventSubscriptionMutex = Mutex()

    /**
     * Channel for send commands one by one in sequential order. It could have been
     * a coroutine Actor but the Actor API is obsolete.
     *
     * This is to ensure that the order of sending command is respected.
     *
     * It uses the [backgroundScope] scope to do the send operation.
     */
    private val sendCommandChannel = Channel<Command<*>>(capacity = Channel.UNLIMITED).apply {
        backgroundScope.launch {
            consumeEach {
                processSendCommand(it)
            }
        }
    }

    /**
     * Processes the send command by enqueuing it on the connection, it does not directly make the network call.
     *
     * @param command The command to process. Its [Command.sendCompleted] will be completed
     *                to indicate success or failure for sending.
     */
    private fun processSendCommand(command: Command<*>) {
        val socket = connection?.openSocket
        if (socket == null) {
            command.sendCompleted.completeExceptionally(
                HAWebSocketException("No connection to send the message to"),
            )
            return
        }
        when (command) {
            is Command.WithAnswer -> {
                // Its sender left before it got its turn, nothing waits for the answer
                if (command.sendCompleted.isCancelled) return
                val id = id.getAndIncrement()
                val outbound = command.request.message.plus("id" to id)
                Timber.d("Sending message $id: ${sensitive { outbound.toString() }}")
                activeMessages[id] = command.toActiveMessage()
                val result = socket.send(
                    kotlinJsonMapper.encodeToString(MapAnySerializer, outbound),
                )
                if (!result) {
                    Timber.e("Failed to send message $id")
                    activeMessages.remove(id)
                    command.sendCompleted.completeExceptionally(HAWebSocketException("Failed to send message"))
                } else if (!command.sendCompleted.complete(id)) {
                    // Its sender left while it was being sent: nothing tracks it, and the server
                    // may accept a subscription that has no collector
                    activeMessages.remove(id)
                    if (command is Command.WithAnswer.Subscription) {
                        wsScope.launch { unsubscribeEvents(id) }
                    }
                }
            }

            is Command.Bytes -> {
                val result = socket.send(command.data.toByteString())
                command.sendCompleted.complete(result)
            }
        }
    }

    override suspend fun server() = serverManager.getServer(serverId)

    private suspend fun connectionStateProvider() = serverManager.connectionStateProvider(serverId)

    /**
     * Establishes a WebSocket connection and authenticates with the server.
     *
     * Multiple concurrent calls will share the same connection attempt - subsequent callers
     * will await the result of the first caller's connection attempt rather than starting
     * a new one.
     *
     * @return `true` if the connection is successful and authenticated, `false` otherwise.
     */
    @VisibleForTesting
    suspend fun connect(): Boolean {
        val current = connectedMutex.withLock { connection ?: startConnection() }
        return when {
            !current.awaitAuthentication() -> false

            current.openSocket != null -> true

            // Its socket ended but what follows from it is not applied yet, which takes the time to
            // handle the messages already received: wait for it, then connect again. Only once, so a
            // server closing every socket it accepts is not hammered
            else -> {
                current.job.join()
                connectedMutex.withLock { connection ?: startConnection() }.awaitAuthentication()
            }
        }
    }

    @GuardedBy("connectedMutex")
    private fun startConnection(): Connection {
        lateinit var started: Connection
        val job = backgroundScope.launch(start = CoroutineStart.LAZY) { connectAndServe(started) }
        started = Connection(job)
        // The job does not run at all when it is cancelled before it starts, by a close
        // coming right after: without this, the callers would wait forever
        job.invokeOnCompletion { started.onEnded() }
        connection = started
        lastConnectionEnd = null
        job.start()
        return started
    }

    /**
     * Intentionally closes the WebSocket connection with the given code and reason.
     *
     * New connection attempts can be made after this call.
     */
    @GuardedBy("connectedMutex")
    private fun closeConnection(code: Int, reason: String?) {
        // An intentional close also stops the restore loop, otherwise a shutdown could
        // leave it running and re-establishing the connection that was just closed
        reconnectJob?.cancel()
        reconnectJob = null

        val closed = connection
        connection = null
        if (closed != null) {
            // Gracefully when it is authenticated; a socket still authenticating is cancelled with the job
            closed.openSocket?.close(code, reason)
            closed.job.cancel()
        }

        cleanupClosingSocket()
    }

    /** Runs [running] until its socket ends, then decides what follows from how it ended. */
    private suspend fun connectAndServe(running: Connection) {
        var end: ConnectionEndReason = ConnectionEndReason.Cancelled
        try {
            end = serveOnLatestUrl(running)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Unable to observe the URL of the server")
            end = ConnectionEndReason.Failed
        } finally {
            withContext(NonCancellable) { onConnectionEnded(running, end) }
        }
    }

    /**
     * Watches the URL of the server for as long as the connection lasts, and no longer: the
     * collection stops with the first socket that ends on its own. A socket is opened on the first
     * URL. A newer URL cancels the socket of the previous one, replacing it while it is not
     * authenticated yet, and ending the connection once it is.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun serveOnLatestUrl(running: Connection): ConnectionEndReason = combine(
        connectionStateProvider().urlFlow().map { (it as? UrlState.HasUrl)?.url },
        activeNetworkSwitches(),
    ) { url, networkSwitches -> url to networkSwitches }
        .distinctUntilChanged()
        .mapLatest { (url, _) ->
            when {
                running.wasAuthenticated -> {
                    Timber.w("URL, insecure state or active network changed, disconnecting immediately")
                    ConnectionEndReason.UrlChanged
                }

                url == null -> {
                    Timber.w("No URL available to open WebSocket connection")
                    ConnectionEndReason.NoUrl
                }

                else -> openAndServe(running, url)
            }
        }
        // Null when the URLs completed before giving any
        .firstOrNull() ?: ConnectionEndReason.NoUrl

    private fun activeNetworkSwitches(): Flow<Int> = activeNetworks
        .drop(1)
        .runningFold(0) { switches, _ -> switches + 1 }

    /** Opens a socket on [url], authenticates and serves it until it ends. */
    private suspend fun openAndServe(running: Connection, url: URL): ConnectionEndReason {
        return try {
            Timber.d("Creating WebSocket connection")
            val accessToken = serverManager.authenticationRepository(serverId).retrieveAccessToken()
            val request = Request.Builder().url(url.toWebSocketURL())
                .header(USER_AGENT, USER_AGENT_STRING)
                .build()
            okHttpClient.openWebSocket(request)
                .authenticated(accessToken)
                .collect { socket -> serve(running, socket) }
            ConnectionEndReason.SocketClosed
        } catch (e: CancellationException) {
            throw e
        } catch (e: AuthenticationRejectedException) {
            Timber.e(e, "Unable to authenticate")
            ConnectionEndReason.AuthInvalid
        } catch (e: Exception) {
            // Includes a token that could not be retrieved: unlike a rejection by the server, it can be temporary
            Timber.e(e, "Connection failed")
            ConnectionEndReason.Failed
        }
    }

    /**
     * Makes [socket] the one messages are sent on, restores on it the subscriptions of a previous
     * socket, and handles what it receives until it ends.
     * Also sends the supported_features message if the server supports it.
     */
    private suspend fun serve(running: Connection, socket: AuthenticatedSocket) = coroutineScope {
        if (socket.haVersion?.isAtLeast(minYear = 2022, minMonth = 9) == true) {
            sendSupportedFeatures(socket)
        }
        // A fresh socket has no registrations, and none can be made before it is published:
        // everything tracked now comes from a previous socket
        val leftover = activeMessages.filterValues { it is ActiveMessage.Subscription }.keys
        // Not seen by anyone when the connection was closed in the meantime: it is not current anymore
        running.onAuthenticated(socket)
        // Ends with the socket: the next one starts a new restoration with a fresh snapshot
        val restoration = launch { restoreSubscriptions(socket, leftover) }
        try {
            socket.messages.collect(::onMessage)
        } finally {
            restoration.cancel()
        }
    }

    /**
     * Applies the end of [ended]: its state, the cleanup of what was waiting on it, and the
     * reconnection when subscriptions are still tracked.
     */
    private suspend fun onConnectionEnded(ended: Connection, end: ConnectionEndReason) = connectedMutex.withLock {
        // Replaced means it was closed on purpose, and [closeConnection] already cleaned up
        val replaced = connection !== ended
        if (!replaced) {
            connection = null
            lastConnectionEnd = end
        }
        // After the state is updated, so whoever waits on the connection sees why it failed
        ended.onEnded()
        if (replaced || !ended.wasAuthenticated) return@withLock

        cleanupClosingSocket()
        val hasSubscriptions = activeMessages.any { it.value is ActiveMessage.Subscription }
        if (end != ConnectionEndReason.Cancelled && hasSubscriptions && wsScope.isActive) {
            reconnectJob?.cancel()
            reconnectJob = wsScope.launch {
                // Delay before reconnect unless URL changed
                if (end != ConnectionEndReason.UrlChanged) {
                    delay(DELAY_BEFORE_RECONNECT)
                }
                reconnectForSubscriptions()
            }
        }
    }

    private fun sendSupportedFeatures(socket: AuthenticatedSocket) {
        val supportedFeaturesMessage = mapOf(
            "type" to "supported_features",
            "id" to id.getAndIncrement(),
            "features" to mapOf(
                "coalesce_messages" to 1,
            ),
        )
        Timber.d("Sending message ${supportedFeaturesMessage["id"]}: $supportedFeaturesMessage")
        val result = socket.send(
            kotlinJsonMapper.encodeToString(
                MapAnySerializer,
                supportedFeaturesMessage,
            ),
        )
        if (!result) {
            Timber.w("Unable to send supported features message")
        }
    }

    override fun getConnectionState(): WebSocketState = when {
        connection?.openSocket != null -> WebSocketState.Active
        lastConnectionEnd == ConnectionEndReason.AuthInvalid -> WebSocketState.Unauthorized
        else -> WebSocketState.Inactive
    }

    override suspend fun sendMessage(request: Map<String, Any?>): RawMessageSocketResponse? =
        sendMessage(WebSocketRequest(request))

    override suspend fun sendMessage(request: WebSocketRequest): RawMessageSocketResponse? {
        return sendMessage(
            Command.WithAnswer.Message(request),
        )
    }

    override suspend fun sendBytes(data: ByteArray): Boolean {
        pendingSends.incrementAndGet()
        try {
            if (!connect()) {
                Timber.w("Unable to send bytes, not connected")
                return false
            }

            val command = Command.Bytes(data)

            sendCommandChannel.send(command)

            return try {
                command.sendCompleted.await()
            } catch (e: HAWebSocketException) {
                Timber.e(e, "Failed to send bytes")
                false
            }
        } finally {
            pendingSends.decrementAndGet()
        }
    }

    override suspend fun ping(): Boolean {
        // Capture the socket this ping verifies, so a connection (re)established while
        // waiting for the pong is never cancelled by mistake.
        val pinged = connection?.openSocket
        val response = sendMessage(mapOf("type" to "ping"))
        if (response is PongSocketResponse) return true

        if (pinged != null && connection?.openSocket === pinged) {
            // No pong on a socket that is believed to be open means it is
            // half-open: the server went away without the TCP connection being reset, for
            // example when it restarted and its address moved. OkHttp keeps buffering writes
            // into such a socket without ever failing, so no close callback would fire on its
            // own. Cancelling makes the socket fail, which ends the connection and lets the
            // restore loop bring it and its subscriptions back.
            Timber.w("No pong received on the established connection, cancelling it to trigger reconnection")
            pinged.cancel()
        }
        return false
    }

    override fun <T : Any> subscribeTo(
        type: String,
        data: Map<String, Any?>,
        timeout: Duration,
        reconnectPolicy: SubscriptionReconnectPolicy,
    ): Flow<T> {
        val subscribeMessage = buildMap {
            put("type", type)
            putAll(data)
        }

        val events = when (reconnectPolicy) {
            SubscriptionReconnectPolicy.Resubscribe -> sharedSubscriptionEvents(subscribeMessage, timeout)
            // Its Flow is collected once, so the subscription is never one that already exists
            SubscriptionReconnectPolicy.Complete -> completingSubscriptionEvents(subscribeMessage)
        }
        // The events are decoded from the type of the subscription, which the caller knows the events of
        @Suppress("UNCHECKED_CAST")
        return events as Flow<T>
    }

    override suspend fun <T : Any> firstEventOf(type: String, data: Map<String, Any?>): T? {
        // Never shared and not restored: the event is the answer to this one request
        return subscribeTo<T>(type, data, reconnectPolicy = SubscriptionReconnectPolicy.Complete).firstOrNull()
    }

    override fun shutdown() {
        Timber.i("Shutting down websocket")
        wsScope.launch {
            connectedMutex.withLock { closeConnection(GOING_AWAY_CLOSE_CODE, "Session removed from app.") }
        }
    }

    private suspend fun sendMessage(command: Command.WithAnswer): RawMessageSocketResponse? {
        val id = connectAndSend(command) ?: return null

        // Wait for response with timeout
        val response = try {
            withTimeoutOrNull(command.request.timeout) {
                command.responseDeferred.await()
            }
        } catch (e: CancellationException) {
            // The server may already have accepted a subscription: it stays tracked for
            // endSubscription to unsubscribe it, since its collector left
            if (command !is Command.WithAnswer.Subscription) {
                activeMessages.remove(id)
            }
            throw e
        } catch (e: Exception) {
            // Connection closed or other error while waiting for response
            Timber.e(e, "Error waiting for response to message $id")
            activeMessages.remove(id)
            return null
        }

        if (response == null) {
            activeMessages.remove(id)
        }

        return response
    }

    /**
     * Connects if needed and sends [command].
     *
     * @return the ID it was sent with and is tracked under in [activeMessages], null when it was not sent
     */
    private suspend fun connectAndSend(command: Command.WithAnswer): Long? {
        pendingSends.incrementAndGet()
        try {
            if (!connect()) {
                Timber.w("Unable to send message, not connected: ${sensitive { command.request.toString() }}")
                return null
            }

            sendCommandChannel.send(command)

            return try {
                command.sendCompleted.await()
            } catch (e: HAWebSocketException) {
                Timber.e(e, "Failed to send message ${sensitive { command.request.toString() }}")
                null
            } finally {
                // Tells the send queue the sender left before the command was sent, so it is skipped or
                // cleaned up. Does nothing once the command was sent or its sending failed
                command.sendCompleted.cancel()
            }
        } finally {
            pendingSends.decrementAndGet()
        }
    }

    /**
     * Handles a text received on the authenticated socket. It holds several messages when the
     * server coalesces them, handled one after the other in the order they were received.
     */
    private fun onMessage(text: String) {
        Timber.d("Websocket: onMessage (text: ${sensitive(text)})")
        val messages = FailFast.failOnCatch(
            message = { "Unable to decode a WebSocket message, skipping it" },
            fallback = emptyList(),
        ) {
            val jsonElement = kotlinJsonMapper.decodeFromString<JsonElement>(text)
            if (jsonElement is JsonArray) {
                jsonElement.map { kotlinJsonMapper.decodeFromJsonElement<SocketResponse>(it) }
            } else {
                listOf(kotlinJsonMapper.decodeFromJsonElement<SocketResponse>(jsonElement))
            }
        }
        messages.forEach(::handleSocketResponse)
    }

    /**
     * Dispatches [message] to its handler. A message that cannot be handled is skipped, so it
     * does not end a working socket.
     */
    private fun handleSocketResponse(message: SocketResponse) {
        Timber.d("Message id ${message.maybeId()} received")
        FailFast.failOnCatch(message = { "Unable to handle message ${message.maybeId()}, skipping it" }) {
            when (message) {
                is EventSocketResponse -> handleEvent(message)
                is MessageSocketResponse, is PongSocketResponse -> handleMessage(message)
                is UnknownTypeSocketResponse -> Timber.w("Unknown message received: $message")
                // Only expected during the authentication
                is AuthRequiredSocketResponse, is AuthOkSocketResponse, is AuthInvalidSocketResponse -> Unit
            }
        }
    }

    /**
     * Emits the events of the subscription shared by every collector asking for [subscribeMessage],
     * which is kept for [timeout] after the last one left. The Flow completes without any event when
     * the subscription cannot be established.
     */
    private fun sharedSubscriptionEvents(subscribeMessage: Map<String, Any?>, timeout: Duration): Flow<Any> =
        channelFlow {
            eventSubscriptionMutex.withLock {
                val events = findSharedSubscription(subscribeMessage)
                    ?: MutableSharedFlow<Any>().takeIf { startSharedSubscription(subscribeMessage, it, timeout) }
                    ?: return@channelFlow
                // The collection must start before the mutex is released, hence UNDISPATCHED:
                // shareUntilUnused waits for the mutex to end a subscription without collector, and
                // would otherwise end this one before its first collector is collecting
                launch(start = CoroutineStart.UNDISPATCHED) { events.collect(::send) }
            }
        }

    /**
     * Subscribes to [subscribeMessage] on the server and shares its events through [events] until
     * they stayed without collector for [timeout].
     *
     * Must be called while holding [eventSubscriptionMutex], which is kept until the server answered,
     * so no other collector starts the same subscription meanwhile.
     *
     * @return whether the subscription is established
     */
    @GuardedBy("eventSubscriptionMutex")
    private suspend fun startSharedSubscription(
        subscribeMessage: Map<String, Any?>,
        events: MutableSharedFlow<Any>,
        timeout: Duration,
    ): Boolean {
        // Unlimited so that delivering an event never suspends the inbound message queue, see handleEvent
        val onEvent = Channel<Any>(capacity = Channel.UNLIMITED)
        var established = false
        try {
            established = startSubscription(
                Command.WithAnswer.Subscription.Shared(WebSocketRequest(subscribeMessage), onEvent, events),
            )
        } finally {
            if (!established) {
                // The collector may have left while the server already accepted the subscription
                withContext(NonCancellable) {
                    if (endTrackedSubscription(subscribeMessage, onEvent)) closeIfIdle()
                }
            }
        }
        if (established) {
            backgroundScope.launch { shareUntilUnused(subscribeMessage, onEvent, events, timeout) }
        }
        return established
    }

    /**
     * Subscribes on the server with each collection, with [SubscriptionReconnectPolicy.Complete], and
     * emits the events of that subscription until the collector leaves or the connection is lost.
     * Completes without any event when the subscription cannot be established.
     */
    private fun completingSubscriptionEvents(subscribeMessage: Map<String, Any?>): Flow<Any> = channelFlow {
        // Unlimited so that delivering an event never suspends the inbound message queue, see handleEvent
        val channel = Channel<Any>(capacity = Channel.UNLIMITED)
        try {
            val subscription = Command.WithAnswer.Subscription.Completing(WebSocketRequest(subscribeMessage), channel)
            if (startSubscription(subscription)) {
                // Only returns for a completing subscription, once cleanupClosingSocket closed its channel
                channel.consumeAsFlow().collect(::send)
            }
        } finally {
            wsScope.launch {
                val ended = eventSubscriptionMutex.withLock { endTrackedSubscription(subscribeMessage, channel) }
                if (ended) closeIfIdle()
            }
        }
    }

    /**
     * Shares an established subscription between its collectors, and ends it once nobody uses it.
     * It does what `shareIn` with `SharingStarted.WhileSubscribed` does, with two differences that
     * the tracking in [activeMessages] needs:
     * - The subscription only ends while holding [eventSubscriptionMutex], after checking again
     *   that it has no collector. A collector joins under the same lock, so it can never join a
     *   subscription that is ending.
     * - Once ended it is not started again and this function returns, where `shareIn` keeps its
     *   coroutine for a later collector. A later collector starts a new subscription.
     *
     * The events are forwarded from the first collector on, the ones received before it wait in
     * [onEvent]. A collector joining later only receives the events that follow, and the events
     * received while there is no collector during [timeout] are dropped.
     *
     * Ending the subscription unsubscribes it on the server, stops tracking it, and closes the
     * connection when nothing else uses it.
     *
     * @param subscribeMessage the message the subscription was started with
     * @param onEvent the channel the events of the subscription are delivered to
     * @param events the Flow the collectors of the subscription collect
     * @param timeout how long the subscription is kept once its last collector left, so a collector
     * coming back in time joins it instead of subscribing again
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun shareUntilUnused(
        subscribeMessage: Map<String, Any?>,
        onEvent: Channel<Any>,
        events: MutableSharedFlow<Any>,
        timeout: Duration,
    ) = coroutineScope {
        val forwarding = launch {
            // The events wait in the channel for the first collector, so it misses none
            events.subscriptionCount.first { it > 0 }
            onEvent.consumeAsFlow().collect(events::emit)
        }
        events.subscriptionCount
            .mapLatest { collectors ->
                if (collectors > 0) return@mapLatest false
                delay(timeout)
                eventSubscriptionMutex.withLock {
                    // Collectors only join while holding the lock, so none can come now
                    val unused = events.subscriptionCount.value == 0
                    if (unused) endTrackedSubscription(subscribeMessage, onEvent)
                    unused
                }
            }
            .first { ended -> ended }
        forwarding.cancel()
        closeIfIdle()
    }

    /**
     * Sends [subscription] to subscribe on the server.
     *
     * @return whether the subscription is established
     */
    private suspend fun startSubscription(subscription: Command.WithAnswer.Subscription): Boolean {
        val response = sendMessage(subscription)
        if (response?.success == true) return true

        Timber.e("Unable to subscribe to ${sensitive { subscription.request.message.toString() }}")
        // Still tracked when the server rejected it; without answer sendMessage already dropped it
        response?.id?.let { activeMessages.remove(it) }
        return false
    }

    /**
     * Unsubscribes the subscription delivering its events to [onEvent] and stops tracking it. Must be
     * called while holding [eventSubscriptionMutex], so no collector joins the subscription while it ends.
     *
     * @return whether it was still tracked
     */
    @GuardedBy("eventSubscriptionMutex")
    private suspend fun endTrackedSubscription(subscribeMessage: Map<String, Any?>, onEvent: Channel<*>): Boolean {
        // Found by its channel: an identical subscription that isn't shared ends its own
        val tracked = findSubscription(onEvent)
        tracked?.let { (subscriptionId, subscription) ->
            Timber.d("Unsubscribing from ${sensitive { subscribeMessage.toString() }}")
            // Unsubscribe must happen before removing from activeMessages to ensure
            // the server acknowledges before we stop handling events for this subscription
            unsubscribeEvents(subscriptionId)
            activeMessages.remove(subscriptionId)
            // Drop any resubscription attempt still in flight for this subscription:
            // its acknowledgement must not resurrect the closed subscription, and the
            // server may already have accepted it, so its pending id is unsubscribed
            // rather than left to linger
            activeMessages.entries
                .filter { (it.value as? ActiveMessage.Reconnecting)?.original === subscription }
                .forEach {
                    unsubscribeEvents(it.key)
                    activeMessages.remove(it.key)
                }
        }
        onEvent.close()
        return tracked != null
    }

    /**
     * Closes the connection when no message nor subscription uses it anymore.
     *
     * The check and the close happen while holding [connectedMutex], which a sender takes in
     * [connect] after it is counted in [pendingSends]: a sender is either seen here, and the
     * connection is kept, or it comes after the close and opens a new connection.
     */
    private fun closeIfIdle() = wsScope.launch {
        connectedMutex.withLock {
            // In this order: a sender is tracked in activeMessages before it stops being counted,
            // the other way around it could be missed by both checks while it moves from one to the other
            if (pendingSends.get() == 0 && activeMessages.isEmpty()) {
                Timber.i("No more subscriptions, closing connection")
                closeConnection(GOING_AWAY_CLOSE_CODE, "Done listening to subscriptions.")
            } else {
                Timber.i(
                    "Connection still in use (${activeMessages.size} active, ${pendingSends.get()} pending), not closing it",
                )
            }
        }
    }

    /**
     * Finds the events of the shared subscription to [subscribeMessage], the one new collectors join.
     *
     * The lookup is safe on its own. Hold [eventSubscriptionMutex] until the events found are
     * collected, since the subscription can end in between otherwise.
     */
    private fun findSharedSubscription(subscribeMessage: Map<String, Any?>): SharedFlow<Any>? =
        activeMessages.values.firstNotNullOfOrNull { message ->
            (message as? ActiveMessage.Subscription.Shared)
                ?.takeIf { it.request.message == subscribeMessage }
                ?.eventFlow
        }

    /**
     * Finds the [ActiveMessage.Subscription] entry delivering its events to [onEvent], and its ID.
     *
     * The lookup is safe on its own. Hold [eventSubscriptionMutex] when acting on the ID found,
     * since the restoration of the subscription can replace it.
     */
    private fun findSubscription(onEvent: Channel<*>): Pair<Long, ActiveMessage.Subscription>? =
        activeMessages.firstNotNullOfOrNull { (id, message) ->
            (message as? ActiveMessage.Subscription)?.takeIf { it.onEvent === onEvent }?.let { id to it }
        }

    private fun handleMessage(response: RawMessageSocketResponse) {
        val id = checkNotNull(response.id) { "Response without ID" }
        activeMessages[id]?.let { request ->
            // Simple messages are done once answered; Subscription entries keep receiving
            // events and Reconnecting entries are resolved by the restore loop once it
            // observes this answer. Removed before the sender resumes, so it never sees its own
            // answered message as still pending
            if (request is ActiveMessage.Simple) {
                activeMessages.remove(id)
            }
            // Complete the deferred - this is safe to call multiple times (idempotent)
            val completed = request.responseDeferred.complete(response)
            if (!completed) {
                Timber.w("Response deferred was already completed for ${response.id}")
            }
        } ?: run { Timber.w("Response for message not in activeMessage id($id) skipping") }
    }

    /**
     * Resolves the subscription events for [subscriptionId] belong to, or `null` when the
     * subscription is already gone.
     */
    private fun subscriptionForEvent(subscriptionId: Long?): ActiveMessage.Subscription? =
        when (val message = activeMessages[subscriptionId]) {
            // An event can arrive for the new id before the resubscription acknowledgement
            // has been processed, deliver it to the original subscription's flow
            is ActiveMessage.Reconnecting -> message.original
            is ActiveMessage.Subscription -> message
            is ActiveMessage.Simple -> {
                FailFast.fail { "Event $subscriptionId associated to a Simple message" }
                null
            }
            // A message can still arrive after unsubscribe, like run-end in Assist pipeline
            null -> null
        }

    private fun handleEvent(response: EventSocketResponse) {
        // TODO https://github.com/home-assistant/android/issues/5271
        val subscriptionId = response.id
        val activeMessage = subscriptionForEvent(subscriptionId)

        if (activeMessage == null) {
            Timber.d("Received event for unknown subscription id= $subscriptionId, unsubscribing")
            subscriptionId?.let {
                // Launch a new job to avoid stalling the inbound message queue
                wsScope.launch { unsubscribeEvents(subscriptionId) }
            }
            return
        }
        val subscriptionType = activeMessage.request.message["type"]
        val eventResponseType = (response.event as? JsonObject)?.get("event_type")

        val message: Any =
            if ((response.event as? JsonObject)?.contains("hass_confirm_id") == true) {
                kotlinJsonMapper.decodeFromJsonElement<Map<String, Any?>>(MapAnySerializer, response.event)
            } else if (subscriptionType == SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES) {
                if (response.event != null) {
                    kotlinJsonMapper.decodeFromJsonElement<CompressedStateChangedEvent>(response.event)
                } else {
                    Timber.w("Received no event for entity subscription, skipping")
                    return
                }
            } else if (subscriptionType == SUBSCRIBE_TYPE_RENDER_TEMPLATE) {
                if (response.event != null) {
                    kotlinJsonMapper.decodeFromJsonElement<TemplateUpdatedEvent>(response.event)
                } else {
                    Timber.w("Received no event for template subscription, skipping")
                    return
                }
            } else if (subscriptionType == SUBSCRIBE_TYPE_SUBSCRIBE_TRIGGER) {
                val trigger = ((response.event as? JsonObject)?.get("variables") as? JsonObject)?.get("trigger")
                if (trigger != null) {
                    kotlinJsonMapper.decodeFromJsonElement<TriggerEvent>(trigger)
                } else {
                    Timber.w("Received no trigger value for trigger subscription, skipping")
                    return
                }
            } else if (subscriptionType == SUBSCRIBE_TYPE_ASSIST_PIPELINE_RUN) {
                val eventType = (response.event as? JsonObject)?.get("type")
                if ((eventType as? JsonPrimitive)?.isString == true) {
                    val eventDataMap = response.event["data"]
                    if (eventDataMap == null) {
                        Timber.w("Received Assist pipeline event without data, skipping")
                        return
                    }
                    val eventData = when (eventType.jsonPrimitive.content) {
                        AssistPipelineEventType.RUN_START ->
                            kotlinJsonMapper.decodeFromJsonElement<AssistPipelineRunStart>(eventDataMap)

                        AssistPipelineEventType.STT_END ->
                            kotlinJsonMapper.decodeFromJsonElement<AssistPipelineSttEnd>(eventDataMap)

                        AssistPipelineEventType.INTENT_START ->
                            kotlinJsonMapper.decodeFromJsonElement<AssistPipelineIntentStart>(eventDataMap)

                        AssistPipelineEventType.INTENT_PROGRESS ->
                            kotlinJsonMapper.decodeFromJsonElement<AssistPipelineIntentProgress>(eventDataMap)

                        AssistPipelineEventType.INTENT_END ->
                            kotlinJsonMapper.decodeFromJsonElement<AssistPipelineIntentEnd>(eventDataMap)

                        AssistPipelineEventType.TTS_END ->
                            kotlinJsonMapper.decodeFromJsonElement<AssistPipelineTtsEnd>(eventDataMap)

                        AssistPipelineEventType.ERROR ->
                            kotlinJsonMapper.decodeFromJsonElement<AssistPipelineError>(eventDataMap)

                        else -> {
                            Timber.d("Unknown event type ignoring. received data = \n$response")
                            null
                        }
                    }
                    AssistPipelineEvent(eventType.jsonPrimitive.content, eventData)
                } else {
                    Timber.w("Received Assist pipeline event without type, skipping")
                    return
                }
            } else if (subscriptionType == SUBSCRIBE_TYPE_CAMERA_WEBRTC_OFFER) {
                if (response.event != null) {
                    webRtcJsonMapper.decodeFromJsonElement<WebRtcEvent>(response.event)
                } else {
                    Timber.w("Received no event for WebRTC subscription, skipping")
                    return
                }
            } else if (eventResponseType != null && (eventResponseType as? JsonPrimitive)?.isString == true) {
                when (eventResponseType.content) {
                    EVENT_STATE_CHANGED -> {
                        kotlinJsonMapper.decodeFromJsonElement<EventResponse<StateChangedEvent>>(
                            response.event,
                        ).data
                    }

                    EVENT_AREA_REGISTRY_UPDATED -> {
                        kotlinJsonMapper.decodeFromJsonElement<EventResponse<AreaRegistryUpdatedEvent>>(
                            response.event,
                        ).data
                    }

                    EVENT_DEVICE_REGISTRY_UPDATED -> {
                        kotlinJsonMapper.decodeFromJsonElement<EventResponse<DeviceRegistryUpdatedEvent>>(
                            response.event,
                        ).data
                    }

                    EVENT_ENTITY_REGISTRY_UPDATED -> {
                        kotlinJsonMapper.decodeFromJsonElement<EventResponse<EntityRegistryUpdatedEvent>>(
                            response.event,
                        ).data
                    }

                    else -> {
                        Timber.d("Unknown event type received ${response.event}")
                        return
                    }
                }
            } else {
                Timber.d("Unknown event for subscription received, skipping")
                return
            }

        // Never suspend here: events, results and pongs share the sequential inbound message queue, so
        // waiting for a subscriber that is slow or not collecting yet would hold back every answer
        // until it times out, see https://github.com/home-assistant/android/issues/7810
        activeMessage.onEvent.trySend(message).onFailure { e ->
            // The channel of an unlimited capacity only refuses events once closed, which is expected
            // while the subscription is being torn down
            Timber.d(e, "Dropping event for closed subscription id=$subscriptionId")
        }
    }

    private suspend fun unsubscribeEvents(id: Long) {
        sendMessage(
            mapOf(
                "type" to "unsubscribe_events",
                "subscription" to id,
            ),
        )
    }

    /**
     * Clean up the messages waiting on a connection that is gone.
     */
    @GuardedBy("connectedMutex")
    private fun cleanupClosingSocket() {
        completeNonReplayableSubscriptions()

        // Complete all pending simple messages and in-flight resubscription attempts with an
        // error; the original subscriptions the attempts point to stay tracked and are restored
        // once a connection is established again
        activeMessages
            .filterValues { it is ActiveMessage.Simple || it is ActiveMessage.Reconnecting }
            .forEach { (key, activeMessage) ->
                val completed =
                    activeMessage.responseDeferred.completeExceptionally(IOException("Connection closed"))
                if (!completed) {
                    Timber.w("Response deferred was already completed, skipping IOException")
                }
                activeMessages.remove(key)
            }
    }

    /** Ends every subscription created with [SubscriptionReconnectPolicy.Complete]. */
    @GuardedBy("connectedMutex")
    private fun completeNonReplayableSubscriptions() {
        activeMessages
            .mapNotNull { (key, activeMessage) ->
                (activeMessage as? ActiveMessage.Subscription.Completing)?.let { key to it }
            }
            .forEach { (key, subscription) ->
                activeMessages.remove(key)
                subscription.responseDeferred.completeExceptionally(IOException("Connection closed"))
                subscription.onEvent.close()
            }
    }

    /**
     * Re-establishes the connection with capped backoff while subscriptions are still tracked.
     */
    private suspend fun reconnectForSubscriptions() {
        var retryDelay = DELAY_BEFORE_RECONNECT
        while (activeMessages.any { it.value is ActiveMessage.Subscription }) {
            if (connect()) return
            if (lastConnectionEnd == ConnectionEndReason.AuthInvalid) {
                Timber.e("Authentication failed, not retrying to reconnect for active subscriptions")
                return
            }
            Timber.w("Unable to reconnect, retrying in $retryDelay to restore active subscriptions")
            // Back off so a long outage is not hammered; a subscription is never abandoned
            // while its collector is still listening
            delay(retryDelay)
            retryDelay = (retryDelay * 2).coerceAtMost(MAX_DELAY_BEFORE_RECONNECT)
        }
    }

    /**
     * Restores [subscriptionsToRestore] (the subscriptions tracked when [socket] was established)
     * on [socket], retrying with capped backoff while the server keeps rejecting some of them.
     * Runs as part of serving [socket], so it stops when the socket ends.
     */
    private suspend fun restoreSubscriptions(socket: AuthenticatedSocket, subscriptionsToRestore: Set<Long>) {
        if (subscriptionsToRestore.isEmpty()) return
        Timber.i("Connection established with ${subscriptionsToRestore.size} subscriptions to restore")
        try {
            // Subscriptions closed since the snapshot was taken no longer need to be restored
            var toRestore: Set<Long> =
                subscriptionsToRestore.filterTo(mutableSetOf()) { activeMessages[it] is ActiveMessage.Subscription }
            var retryDelay = DELAY_BEFORE_RECONNECT
            while (toRestore.isNotEmpty()) {
                val unrestored = resubscribeActiveSubscriptions(socket, toRestore)
                if (unrestored.isEmpty()) return
                if (unrestored.size < toRestore.size) {
                    retryDelay = DELAY_BEFORE_RECONNECT
                }
                toRestore = unrestored
                Timber.w("${toRestore.size} subscriptions not restored, retrying in $retryDelay")
                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(MAX_DELAY_BEFORE_RECONNECT)
                // Subscriptions closed while waiting no longer need to be restored
                toRestore = toRestore.filterTo(mutableSetOf()) { activeMessages[it] is ActiveMessage.Subscription }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failure of the restoration must not end a socket that works
            Timber.e(e, "Unable to restore the subscriptions")
        }
    }

    /**
     * Resubscribes [oldIds] on [socket]. Each attempt is tracked as an
     * [ActiveMessage.Reconnecting] entry under the id the server will use, while the original
     * subscription stays under its old id until the attempt is acknowledged and promoted.
     *
     * A subscription the server actively rejects is kept and retried by the caller with its
     * capped backoff — silently abandoning it would leave the collector of its flow waiting for
     * events that can never arrive. An attempt that receives no answer leaves the server state
     * ambiguous (the subscribe may have been accepted with the answer lost), so the socket is
     * cancelled and restoration resumes on a clean connection.
     *
     * @return the ids of the subscriptions that could not be restored and are kept for a retry
     */
    private suspend fun resubscribeActiveSubscriptions(socket: AuthenticatedSocket, oldIds: Set<Long>): Set<Long> {
        Timber.d("Resubscribing to active subscriptions...")
        val failed = mutableSetOf<Long>()
        val remaining = oldIds.toMutableList()
        while (remaining.isNotEmpty()) {
            val oldId = remaining.removeAt(0)
            val original = activeMessages[oldId] as? ActiveMessage.Subscription ?: continue

            val response = sendMessage(Command.WithAnswer.Resubscription(original))
            when {
                response == null -> {
                    // No answer: the attempt entry is already dropped by sendMessage, but the
                    // server may have accepted the subscribe with the answer lost. Cancel the
                    // socket being restored so the retry happens on a clean connection where no
                    // ambiguous acceptance can linger.
                    Timber.e(
                        "No answer re-registering subscription with ${sensitive { original.request.toString() }}," +
                            " restoring on a clean connection",
                    )
                    failed += oldId
                    failed += remaining
                    socket.cancel()
                    return failed
                }

                response.success != true -> {
                    response.id?.let { activeMessages.remove(it) }
                    failed += oldId
                    Timber.e(
                        "Subscription ${sensitive { original.request.toString() }} rejected, retrying with backoff",
                    )
                }

                else -> {
                    val newId = checkNotNull(response.id) { "Response without ID" }
                    eventSubscriptionMutex.withLock {
                        if (activeMessages.remove(oldId, original)) {
                            // Use the server's new id for the original subscription, flow and channel
                            activeMessages[newId] = original
                        } else {
                            // Subscription was stopped while attempt was in flight, unsubscribe
                            activeMessages.remove(newId)
                            unsubscribeEvents(newId)
                        }
                    }
                }
            }
        }
        return failed
    }

    private fun URL.toWebSocketURL(): String {
        return toString()
            .replace("https://", "wss://")
            .replace("http://", "ws://")
            .plus("api/websocket")
    }
}

/**
 * One connection, from the moment it is needed until its socket ends.
 */
private class Connection(
    /** The job running the connection, cancelling it cancels its socket. */
    val job: Job,
) {
    /** Completes with the socket once authenticated, with null when the connection ended before that. */
    private val authentication = CompletableDeferred<AuthenticatedSocket?>()

    /** The socket messages can be sent on, null before the authentication and once the socket ended. */
    val openSocket: AuthenticatedSocket? get() = authenticatedSocket?.takeIf { it.isOpen }

    /** Whether the connection got an authenticated socket, which may have ended since. */
    val wasAuthenticated: Boolean get() = authenticatedSocket != null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val authenticatedSocket: AuthenticatedSocket?
        get() = if (authentication.isCompleted) authentication.getCompleted() else null

    /** @return true once authenticated, false when the connection ended before that */
    suspend fun awaitAuthentication(): Boolean = authentication.await() != null

    fun onAuthenticated(socket: AuthenticatedSocket) {
        authentication.complete(socket)
    }

    /** Makes whoever waits for the authentication stop waiting. Does nothing once authenticated. */
    fun onEnded() {
        authentication.complete(null)
    }
}

/**
 * How a [Connection] ended.
 */
private sealed interface ConnectionEndReason {
    /** There was no URL to connect to. */
    data object NoUrl : ConnectionEndReason

    /** The URL changed or became unavailable while authenticated. */
    data object UrlChanged : ConnectionEndReason

    /** The server rejected the authentication. */
    data object AuthInvalid : ConnectionEndReason

    /** The socket was closed by the server. */
    data object SocketClosed : ConnectionEndReason

    /** The access token could not be retrieved, or the socket could not be created, failed, or its authentication got no answer. */
    data object Failed : ConnectionEndReason

    /** The job of the connection was cancelled, by [WebSocketCoreImpl] closing it or with its scope. */
    data object Cancelled : ConnectionEndReason
}

/**
 * Represents an active WebSocket message that has been sent and is awaiting a response.
 *
 * Stored in the active messages map to correlate incoming responses with their original requests.
 */
@VisibleForTesting
internal sealed interface ActiveMessage {
    /** Completes when the server sends a response for this message */
    val responseDeferred: CompletableDeferred<RawMessageSocketResponse>

    /**
     * A one-shot message.
     */
    class Simple(override val responseDeferred: CompletableDeferred<RawMessageSocketResponse>) : ActiveMessage

    /**
     * A subscription that receive multiple events over time.
     *
     * @param responseDeferred Completes with the initial subscription confirmation response
     * @param onEvent The channel used to send events into the flow
     * @param request The original request, retained for resubscription after reconnection
     */
    sealed class Subscription(
        override val responseDeferred: CompletableDeferred<RawMessageSocketResponse>,
        val onEvent: Channel<Any>,
        val request: WebSocketRequest,
    ) : ActiveMessage {
        /**
         * A subscription shared between its collectors and restored after a reconnection, see
         * [SubscriptionReconnectPolicy.Resubscribe].
         *
         * @param eventFlow The events its collectors share
         */
        class Shared(
            responseDeferred: CompletableDeferred<RawMessageSocketResponse>,
            onEvent: Channel<Any>,
            request: WebSocketRequest,
            val eventFlow: SharedFlow<Any>,
        ) : Subscription(responseDeferred, onEvent, request)

        /**
         * A subscription that belongs to one collector and completes when the connection is lost,
         * see [SubscriptionReconnectPolicy.Complete].
         */
        class Completing(
            responseDeferred: CompletableDeferred<RawMessageSocketResponse>,
            onEvent: Channel<Any>,
            request: WebSocketRequest,
        ) : Subscription(responseDeferred, onEvent, request)
    }

    /**
     * A resubscription attempt in flight after a reconnection.
     *
     * @param responseDeferred Completes with the subscription confirmation response
     * @param original The subscription being restored
     */
    class Reconnecting(
        override val responseDeferred: CompletableDeferred<RawMessageSocketResponse>,
        val original: Subscription,
    ) : ActiveMessage
}

/**
 * Represents a command to be sent through the send command channel for serialized WebSocket sending.
 *
 * @param T The type of result returned when the send operation completes
 */
private sealed interface Command<T> {
    /** Completes when the send operation finishes, with the result of type [T] */
    val sendCompleted: CompletableDeferred<T>

    /**
     * A command that sends a message and expects a response from the server.
     *
     * @param request The request containing the message to send and timeout configuration
     * @property sendCompleted Completes with the assigned message ID when sent successfully,
     *                         or completes exceptionally with [HAWebSocketException] on failure
     * @property responseDeferred Completes when the server responds to this message
     */
    sealed class WithAnswer(val request: WebSocketRequest) : Command<Long> {
        override val sendCompleted: CompletableDeferred<Long> = CompletableDeferred()
        val responseDeferred: CompletableDeferred<RawMessageSocketResponse> = CompletableDeferred()

        /** Creates an [ActiveMessage] to track this request while awaiting a response */
        abstract fun toActiveMessage(): ActiveMessage

        /** A simple one-shot message that expects a single response */
        class Message(request: WebSocketRequest) : WithAnswer(request) {
            override fun toActiveMessage(): ActiveMessage {
                return ActiveMessage.Simple(responseDeferred)
            }
        }

        /**
         * A subscription message that receives multiple events over time.
         *
         * @param onEvent The channel used internally to send events to the flow
         */
        sealed class Subscription(request: WebSocketRequest, val onEvent: Channel<Any>) : WithAnswer(request) {
            /**
             * A subscription tracked as an [ActiveMessage.Subscription.Shared].
             *
             * @param eventFlow The events its collectors share
             */
            class Shared(request: WebSocketRequest, onEvent: Channel<Any>, private val eventFlow: SharedFlow<Any>) :
                Subscription(request, onEvent) {
                override fun toActiveMessage(): ActiveMessage =
                    ActiveMessage.Subscription.Shared(responseDeferred, onEvent, request, eventFlow)
            }

            /** A subscription tracked as an [ActiveMessage.Subscription.Completing]. */
            class Completing(request: WebSocketRequest, onEvent: Channel<Any>) : Subscription(request, onEvent) {
                override fun toActiveMessage(): ActiveMessage =
                    ActiveMessage.Subscription.Completing(responseDeferred, onEvent, request)
            }
        }

        /**
         * A resubscription attempt for [original] after a reconnection.
         *
         * When answered successfully, [original] should be tracked instead of this entire message.
         */
        class Resubscription(private val original: ActiveMessage.Subscription) : WithAnswer(original.request) {

            override fun toActiveMessage(): ActiveMessage {
                return ActiveMessage.Reconnecting(responseDeferred, original)
            }
        }
    }

    /**
     * A command that sends raw bytes without expecting a typed response.
     * Used for binary data like audio streams.
     *
     * @param data The raw bytes to send
     * @property sendCompleted Completes with `true` if sent successfully, `false` otherwise
     */
    class Bytes(val data: ByteArray) : Command<Boolean> {
        override val sendCompleted: CompletableDeferred<Boolean> = CompletableDeferred()
    }
}

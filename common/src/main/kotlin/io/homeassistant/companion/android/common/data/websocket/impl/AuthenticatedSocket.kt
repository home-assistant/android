package io.homeassistant.companion.android.common.data.websocket.impl

import io.homeassistant.companion.android.common.data.HomeAssistantVersion
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AuthInvalidSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AuthOkSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.SocketResponse
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import timber.log.Timber

private val AUTHENTICATION_TIMEOUT = 30.seconds

/** Close code sent back when the server closes the connection (normal closure, RFC 6455 section 7.4.1). */
private const val CLOSE_CODE_NORMAL = 1000

internal class AuthenticationTimeoutException : IOException("Authentication timed out")

/** The server answered the authentication with `auth_invalid`: it does not accept the access token. */
internal class AuthenticationRejectedException : IOException("Authentication rejected by the server")

/** What a single socket reports while it is alive. Its end is the end of the flow. */
internal sealed interface SocketEvent {
    /** The socket exists and can be written to, it may not be open yet. */
    data class Created(val socket: OpenSocket) : SocketEvent

    data class Message(val text: String) : SocketEvent
}

/**
 * The write side of one socket. The raw [WebSocket] does not go further than this.
 *
 * @param open shared with the listener of the socket, false once it is closing, closed or failed
 */
internal class OpenSocket(private val webSocket: WebSocket, private val open: AtomicBoolean) {
    /** False once the socket is closing, closed or failed: nothing can be sent on it anymore. */
    val isOpen: Boolean get() = open.get()

    /** @return false when the message could not be enqueued */
    fun send(text: String): Boolean = webSocket.send(text)

    /** @return false when the message could not be enqueued */
    fun send(bytes: ByteString): Boolean = webSocket.send(bytes)

    /**
     * Starts a graceful close: what is already enqueued is written, then the close frame.
     *
     * @return false when the socket is already closing or closed
     */
    fun close(code: Int, reason: String?): Boolean {
        open.set(false)
        return webSocket.close(code, reason)
    }

    /** Ends the socket immediately, which makes its flow fail. */
    fun cancel() {
        open.set(false)
        webSocket.cancel()
    }
}

/**
 * A socket that passed the authentication, the only kind messages are exchanged on.
 * The raw [WebSocket] and the handshake messages are not reachable from here.
 */
internal class AuthenticatedSocket(
    private val socket: OpenSocket,
    val haVersion: HomeAssistantVersion?,
    /** The messages received after the authentication. Completes or fails with the socket. */
    val messages: Flow<String>,
) {
    /** False once the socket is closing, closed or failed: nothing can be sent on it anymore. */
    val isOpen: Boolean get() = socket.isOpen

    /** @return false when the message could not be enqueued */
    fun send(text: String): Boolean = socket.send(text)

    /** @return false when the message could not be enqueued */
    fun send(bytes: ByteString): Boolean = socket.send(bytes)

    /** Starts a graceful close, see [OpenSocket.close]. */
    fun close(code: Int, reason: String?): Boolean = socket.close(code, reason)

    /** Ends the socket immediately, which makes [messages] fail. */
    fun cancel() {
        socket.cancel()
    }
}

/**
 * Opens one socket per collection, with its own listener.
 *
 * The flow completes when the socket is closed and fails when the socket fails. Callbacks coming
 * after that are dropped by the closed channel, so nothing stale can reach the collector.
 * A collector leaving while the socket is still alive cancels it.
 */
internal fun OkHttpClient.openWebSocket(request: Request): Flow<SocketEvent> = callbackFlow {
    val open = AtomicBoolean(true)
    val socket = newWebSocket(
        request,
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Timber.d("Websocket: onOpen")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                trySend(SocketEvent.Message(text))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                Timber.d("Websocket: onMessage (bytes)")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Timber.d("Websocket: onClosing code: $code, reason: $reason")
                open.set(false)
                // Answer the server's close frame: OkHttp does not do it on its own. Without it the
                // server waits for the answer until its own timeout and the socket stays half closed
                webSocket.close(CLOSE_CODE_NORMAL, null)
                close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Timber.d("Websocket: onClosed")
                open.set(false)
                close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Timber.e(t, "Websocket: onFailure")
                open.set(false)
                close(t)
            }
        },
    )
    trySend(SocketEvent.Created(OpenSocket(socket, open)))
    awaitClose {
        // Only when the collector leaves a socket still open. One that ended on its own does not
        // need it, and cancelling one that is closing would drop the close frame before it is written
        if (open.getAndSet(false)) socket.cancel()
    }
    // Unlimited so the OkHttp reader thread is never blocked and no message is dropped
}.buffer(Channel.UNLIMITED)

/**
 * Authenticates the socket behind this flow with [accessToken] and emits it once it is usable.
 *
 * Emits at most one [AuthenticatedSocket]. The socket lives for as long as the collector's block
 * for that emission runs: when the block returns or is cancelled, the socket is cancelled unless
 * it is being closed.
 * Fails with [AuthenticationRejectedException] when the token is rejected, [AuthenticationTimeoutException]
 * when the server does not answer in time, or the socket's own failure.
 */
internal fun Flow<SocketEvent>.authenticated(accessToken: String): Flow<AuthenticatedSocket> = flow {
    coroutineScope {
        val events = produceIn(this)
        try {
            val socket = withTimeoutOrNull(AUTHENTICATION_TIMEOUT) { authenticate(events, accessToken) }
                ?: throw AuthenticationTimeoutException()
            emit(socket)
        } finally {
            events.cancel()
        }
    }
}

private suspend fun authenticate(events: ReceiveChannel<SocketEvent>, accessToken: String): AuthenticatedSocket {
    var socket: OpenSocket? = null
    for (event in events) {
        when (event) {
            is SocketEvent.Created -> {
                socket = event.socket
                event.socket.sendAuthentication(accessToken)
            }

            is SocketEvent.Message -> when (val response = decodeHandshakeMessage(event.text)) {
                is AuthOkSocketResponse -> return AuthenticatedSocket(
                    socket = checkNotNull(socket) { "Authenticated before the socket was created" },
                    haVersion = response.haVersion?.let { HomeAssistantVersion.fromString(it) },
                    messages = events.receiveAsFlow().filterIsInstance<SocketEvent.Message>().map { it.text },
                )

                is AuthInvalidSocketResponse -> throw AuthenticationRejectedException()

                // auth_required, or anything the server sends before the authentication is done
                else -> Timber.d("Waiting for the authentication result")
            }
        }
    }
    throw IOException("Socket closed before the authentication completed")
}

private fun OpenSocket.sendAuthentication(accessToken: String) {
    val sent = send(kotlinJsonMapper.encodeToString(mapOf("type" to "auth", "access_token" to accessToken)))
    if (!sent) throw IOException("Unable to send the authentication message")
}

private fun decodeHandshakeMessage(text: String): SocketResponse? = FailFast.failOnCatch(
    message = { "Unable to decode a WebSocket message during the authentication, skipping it" },
    fallback = null,
) {
    kotlinJsonMapper.decodeFromString<SocketResponse>(text)
}

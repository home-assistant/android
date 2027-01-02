package io.homeassistant.companion.android.common.data.authentication

import io.homeassistant.companion.android.common.data.HomeAssistantApis.Companion.USER_AGENT
import io.homeassistant.companion.android.common.data.HomeAssistantApis.Companion.USER_AGENT_STRING
import io.homeassistant.companion.android.common.data.websocket.impl.AuthenticatedSocket
import io.homeassistant.companion.android.common.data.websocket.impl.authenticated
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CurrentUserResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.RawMessageSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.SocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.openWebSocket
import io.homeassistant.companion.android.common.util.di.SuspendProvider
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import java.io.IOException
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

private val CURRENT_USER_TIMEOUT = 30.seconds
private const val CURRENT_USER_MESSAGE_ID = 1L
private const val CURRENT_USER_MESSAGE_TYPE = "auth/current_user"
private const val WEBSOCKET_PATH = "api/websocket"

/** Tells who a session belongs to, without a server stored for it. */
class SessionUserRepository @Inject constructor(private val okHttpClientProvider: SuspendProvider<OkHttpClient>) {

    /**
     * Asks the server at [url] for the user [accessToken] belongs to, on a connection of its own.
     *
     * @return the ID of the user, or `null` when the server did not give it in time
     * @throws IOException when the server cannot be reached or rejects the token
     */
    suspend fun getUserId(url: HttpUrl, accessToken: String): String? {
        val request = Request.Builder()
            .url(url.newBuilder().addPathSegments(WEBSOCKET_PATH).build())
            .header(USER_AGENT, USER_AGENT_STRING)
            .build()
        return withTimeoutOrNull(CURRENT_USER_TIMEOUT) {
            okHttpClientProvider().openWebSocket(request)
                .authenticated(accessToken)
                // The socket is closed once the answer is taken
                .map { socket -> socket.currentUserId() }
                .firstOrNull()
        }
    }

    private suspend fun AuthenticatedSocket.currentUserId(): String? {
        val message = buildJsonObject {
            put("id", CURRENT_USER_MESSAGE_ID)
            put("type", CURRENT_USER_MESSAGE_TYPE)
        }
        if (!send(message.toString())) {
            throw IOException("Unable to ask for the current user")
        }
        return try {
            messages
                .mapNotNull { kotlinJsonMapper.decodeFromString<SocketResponse>(it) as? RawMessageSocketResponse }
                .firstOrNull { it.id == CURRENT_USER_MESSAGE_ID }
                ?.takeIf { it.success == true }
                ?.result
                ?.let { kotlinJsonMapper.decodeFromJsonElement<CurrentUserResponse>(it).id }
        } catch (e: SerializationException) {
            Timber.e(e, "Unable to read the current user")
            null
        }
    }
}

package io.homeassistant.companion.android.common.data.authentication

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val ACCESS_TOKEN = "access-token"
private const val AUTH_OK = """{"type":"auth_ok","ha_version":"2026.12.0"}"""

@OptIn(ExperimentalCoroutinesApi::class)
class SessionUserRepositoryTest {

    private val webSocket: WebSocket = mockk(relaxed = true)
    private val okHttpClient: OkHttpClient = mockk()
    private val request = slot<Request>()
    private val listener = slot<WebSocketListener>()
    private val repository = SessionUserRepository { okHttpClient }

    init {
        every { okHttpClient.newWebSocket(capture(request), capture(listener)) } returns webSocket
        every { webSocket.send(any<String>()) } returns true
    }

    @Test
    fun `Given server answers with the user when getUserId then returns its ID and closes the socket`() = runTest {
        val userId = getUserIdAsync()
        receive(AUTH_OK)
        receive(
            """{"id":1,"type":"result","success":true,"result":{"id":"user-1","name":"Paulus","is_owner":true,"is_admin":true}}""",
        )

        assertEquals("user-1", userId.await().getOrThrow())
        assertEquals("https://home.example.com/api/websocket", request.captured.url.toString())
        verify { webSocket.send("""{"type":"auth","access_token":"$ACCESS_TOKEN"}""") }
        verify { webSocket.send("""{"id":1,"type":"auth/current_user"}""") }
        verify { webSocket.cancel() }
    }

    @Test
    fun `Given server refuses the command when getUserId then returns null`() = runTest {
        val userId = getUserIdAsync()
        receive(AUTH_OK)
        receive("""{"id":1,"type":"result","success":false,"error":{"code":"unknown_error","message":"nope"}}""")

        assertNull(userId.await().getOrThrow())
    }

    @Test
    fun `Given server rejects the token when getUserId then throws`() = runTest {
        val userId = getUserIdAsync()
        receive("""{"type":"auth_invalid","message":"Invalid access token"}""")

        assertTrue(userId.await().exceptionOrNull() is IOException)
    }

    @Test
    fun `Given server never answers when getUserId then returns null after the timeout`() = runTest {
        val userId = getUserIdAsync()
        receive(AUTH_OK)
        advanceUntilIdle()

        assertNull(userId.await().getOrThrow())
        verify { webSocket.cancel() }
    }

    private fun TestScope.getUserIdAsync(): Deferred<Result<String?>> {
        val userId = async { runCatching { repository.getUserId("https://home.example.com".toHttpUrl(), ACCESS_TOKEN) } }
        runCurrent()
        return userId
    }

    private fun TestScope.receive(message: String) {
        listener.captured.onMessage(webSocket, message)
        runCurrent()
    }
}

package io.homeassistant.companion.android.frontend.session

import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.authentication.AuthorizationException
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.frontend.error.FrontendConnectionError
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@ExtendWith(MainDispatcherJUnit5Extension::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ServerSessionManagerTest {

    private val serverManager: ServerManager = mockk()
    private val authRepository: AuthenticationRepository = mockk()
    private lateinit var manager: ServerSessionManager

    @BeforeEach
    fun setup() {
        coEvery { serverManager.authenticationRepository(any()) } returns authRepository
        manager = ServerSessionManager(serverManager)
    }

    @Test
    fun `Given connected session when isSessionConnected then returns true`() = runTest {
        coEvery { authRepository.getSessionState() } returns SessionState.CONNECTED

        assertTrue(manager.isSessionConnected(serverId = 1))
    }

    @Test
    fun `Given anonymous session when isSessionConnected then returns false`() = runTest {
        coEvery { authRepository.getSessionState() } returns SessionState.ANONYMOUS

        assertFalse(manager.isSessionConnected(serverId = 1))
    }

    @Test
    fun `Given exception when isSessionConnected then returns false`() = runTest {
        coEvery { authRepository.getSessionState() } throws RuntimeException("Connection failed")

        assertFalse(manager.isSessionConnected(serverId = 1))
    }

    @Test
    fun `Given valid auth when getExternalAuth then returns Success with callback script`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        val authJson = """{"access_token":"test","expires_in":3600}"""
        coEvery { authRepository.retrieveExternalAuthentication(false) } returns authJson

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is ExternalAuthResult.Success)
        assertEquals("externalAuthCallback(true, $authJson)", (result as ExternalAuthResult.Success).callbackScript)
    }

    @Test
    fun `Given forced auth refresh when getExternalAuth then passes force flag`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = true)
        val authJson = """{"access_token":"refreshed","expires_in":3600}"""
        coEvery { authRepository.retrieveExternalAuthentication(true) } returns authJson

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is ExternalAuthResult.Success)
        assertEquals("externalAuthCallback(true, $authJson)", (result as ExternalAuthResult.Success).callbackScript)
    }

    @Test
    fun `Given auth failure with anonymous session when getExternalAuth then returns Failed with AuthRevoked`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws Exception("Auth failed")
        coEvery { authRepository.getSessionState() } returns SessionState.ANONYMOUS

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is ExternalAuthResult.Failed)
        val failed = result as ExternalAuthResult.Failed
        assertEquals("externalAuthCallback(false)", failed.callbackScript)
        val error = failed.error as FrontendConnectionError.AuthRevoked
        assertEquals("Auth failed", error.errorDetails)
        assertEquals("ExternalAuthFailed", error.rawErrorType)
    }

    @Test
    fun `Given SSL handshake failure when getExternalAuth then returns Failed with SslError`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery {
            authRepository.retrieveExternalAuthentication(false)
        } throws SSLHandshakeException("handshake failed")
        coEvery { authRepository.getSessionState() } returns SessionState.CONNECTED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        val failed = result as ExternalAuthResult.Failed
        assertTrue(failed.error is FrontendConnectionError.SslError)
        assertEquals("ExternalAuthSsl", failed.error?.rawErrorType)
    }

    @Test
    fun `Given SSL failure wrapped in a cause chain when getExternalAuth then returns Failed with SslError`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery {
            authRepository.retrieveExternalAuthentication(false)
        } throws IOException("network", SSLHandshakeException("handshake failed"))
        coEvery { authRepository.getSessionState() } returns SessionState.CONNECTED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        val failed = result as ExternalAuthResult.Failed
        assertTrue(failed.error is FrontendConnectionError.SslError)
        assertEquals("ExternalAuthSsl", failed.error?.rawErrorType)
    }

    @Test
    fun `Given socket timeout when getExternalAuth then returns Failed with Timeout`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws SocketTimeoutException("timed out")
        coEvery { authRepository.getSessionState() } returns SessionState.CONNECTED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        val failed = result as ExternalAuthResult.Failed
        assertTrue(failed.error is FrontendConnectionError.Timeout)
        assertEquals("ExternalAuthTimeout", failed.error?.rawErrorType)
    }

    @Test
    fun `Given auth failure with connected session when getExternalAuth then returns Failed without error`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws Exception("Auth failed")
        coEvery { authRepository.getSessionState() } returns SessionState.CONNECTED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is ExternalAuthResult.Failed)
        val failed = result as ExternalAuthResult.Failed
        assertEquals("externalAuthCallback(false)", failed.callbackScript)
        assertNull(failed.error)
    }

    @ParameterizedTest
    @ValueSource(ints = [401, 403])
    fun `Given a proxy auth response with connected session when getExternalAuth then requires proxy authentication`(
        httpCode: Int,
    ) = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws
            AuthorizationException("Unauthorized", httpCode, "login required".toResponseBody())
        coEvery { authRepository.getSessionState() } returns SessionState.CONNECTED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertEquals(
            ExternalAuthResult.ProxyAuthRequired("externalAuthCallback(false)"),
            result,
        )
    }

    @Test
    fun `Given an authorization exception without proxy status when session is connected then returns unknown failure`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws AuthorizationException()
        coEvery { authRepository.getSessionState() } returns SessionState.CONNECTED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is ExternalAuthResult.Failed)
        assertNull((result as ExternalAuthResult.Failed).error)
    }

    @Test
    fun `Given a non-JSON proxy response with connected session when getExternalAuth then requires proxy authentication`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws
            AuthorizationException(
                "Unexpected non-JSON response while refreshing token",
                SerializationException("Expected JSON"),
            )
        coEvery { authRepository.getSessionState() } returns SessionState.CONNECTED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertEquals(
            ExternalAuthResult.ProxyAuthRequired("externalAuthCallback(false)"),
            result,
        )
    }

    @Test
    fun `Given a proxy response with anonymous session when getExternalAuth then returns auth revoked`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws
            AuthorizationException("Forbidden", 403, "login required".toResponseBody())
        coEvery { authRepository.getSessionState() } returns SessionState.ANONYMOUS

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is ExternalAuthResult.Failed)
        assertTrue((result as ExternalAuthResult.Failed).error is FrontendConnectionError.AuthRevoked)
    }

    @Test
    fun `Given auth failure and session check failure when getExternalAuth then returns Failed with AuthRevoked`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws Exception("Auth failed")
        coEvery { authRepository.getSessionState() } throws Exception("Session check failed")

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        // When session check fails, treated as anonymous and returns AuthRevoked
        assertTrue(result is ExternalAuthResult.Failed)
        val failed = result as ExternalAuthResult.Failed
        assertEquals("externalAuthCallback(false)", failed.callbackScript)
        val error = failed.error as FrontendConnectionError.AuthRevoked
        assertEquals("Auth failed", error.errorDetails)
        assertEquals("ExternalAuthFailed", error.rawErrorType)
    }

    @Test
    fun `Given successful revoke when revokeExternalAuth then returns Success`() = runTest {
        val payload = AuthPayload(callback = "revokeCallback", force = false)
        coEvery { authRepository.revokeSession() } returns Unit

        val result = manager.revokeExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is RevokeAuthResult.Success)
        assertEquals("revokeCallback(true)", (result as RevokeAuthResult.Success).callbackScript)
    }

    @Test
    fun `Given revoke failure when revokeExternalAuth then returns Failed`() = runTest {
        val payload = AuthPayload(callback = "revokeCallback", force = false)
        coEvery { authRepository.revokeSession() } throws Exception("Revoke failed")

        val result = manager.revokeExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is RevokeAuthResult.Failed)
        assertEquals("revokeCallback(false)", (result as RevokeAuthResult.Failed).callbackScript)
    }

    @Test
    fun `Given valid token when getAuthorizationHeader then returns bearer token`() = runTest {
        coEvery { authRepository.buildBearerToken() } returns "Bearer test-token"

        val result = manager.getAuthorizationHeader(serverId = 1)

        assertEquals("Bearer test-token", result)
    }

    @Test
    fun `Given token build failure when getAuthorizationHeader then returns null`() = runTest {
        coEvery { authRepository.buildBearerToken() } throws IllegalStateException("No token")

        assertNull(manager.getAuthorizationHeader(serverId = 1))
    }

    @Test
    fun `Given safe URL when canSafelySendCredentials then returns true`() = runTest {
        val connectionStateProvider: ServerConnectionStateProvider = mockk()
        coEvery { serverManager.getServer(1) } returns mockk()
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        coEvery { connectionStateProvider.canSafelySendCredentials("https://example.com") } returns true

        assertTrue(manager.canSafelySendCredentials(serverId = 1, url = "https://example.com"))
    }

    @Test
    fun `Given unsafe URL when canSafelySendCredentials then returns false`() = runTest {
        val connectionStateProvider: ServerConnectionStateProvider = mockk()
        coEvery { serverManager.getServer(1) } returns mockk()
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        coEvery { connectionStateProvider.canSafelySendCredentials("http://unknown.com") } returns false

        assertFalse(manager.canSafelySendCredentials(serverId = 1, url = "http://unknown.com"))
    }

    @Test
    fun `Given no server when canSafelySendCredentials then returns false`() = runTest {
        coEvery { serverManager.getServer(1) } returns null

        assertFalse(manager.canSafelySendCredentials(serverId = 1, url = "https://example.com"))
    }

    @Test
    fun `Given exception when canSafelySendCredentials then returns false`() = runTest {
        coEvery { serverManager.getServer(1) } throws RuntimeException("Connection error")

        assertFalse(manager.canSafelySendCredentials(serverId = 1, url = "https://example.com"))
    }
}

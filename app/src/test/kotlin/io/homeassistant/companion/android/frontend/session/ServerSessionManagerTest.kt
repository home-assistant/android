package io.homeassistant.companion.android.frontend.session

import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.authentication.AuthorizationException
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.frontend.error.FrontendConnectionError
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

@ExtendWith(MainDispatcherJUnit5Extension::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ServerSessionManagerTest {

    private val serverManager: ServerManager = mockk()
    private val authRepository: AuthenticationRepository = mockk()
    private lateinit var manager: ServerSessionManager

    @BeforeEach
    fun setup() {
        coEvery { serverManager.authenticationRepository(any()) } returns authRepository
        coJustRun { serverManager.removeServer(any()) }
        manager = ServerSessionManager(serverManager)
    }

    @Test
    fun `Given stored session when hasStoredSession then returns true`() = runTest {
        coEvery { authRepository.getSessionState() } returns SessionState.STORED

        assertTrue(manager.hasStoredSession(serverId = 1))
    }

    @ParameterizedTest
    @EnumSource(SessionState::class, names = ["INCOMPLETE", "FROM_ANOTHER_DEVICE", "LOST"])
    fun `Given session lost when hasStoredSession then returns false`(state: SessionState) = runTest {
        coEvery { authRepository.getSessionState() } returns state

        assertFalse(manager.hasStoredSession(serverId = 1))
    }

    @Test
    fun `Given exception when hasStoredSession then returns false`() = runTest {
        coEvery { authRepository.getSessionState() } throws RuntimeException("Connection failed")

        assertFalse(manager.hasStoredSession(serverId = 1))
    }

    @Test
    fun `Given refresh succeeds when refreshSession then returns true`() = runTest {
        coEvery { authRepository.retrieveExternalAuthentication(true) } returns "{}"
        coEvery { authRepository.getSessionState() } returns SessionState.STORED

        assertTrue(manager.refreshSession(serverId = 1))
    }

    @Test
    fun `Given refresh revokes the session when refreshSession then returns false`() = runTest {
        coEvery { authRepository.retrieveExternalAuthentication(true) } throws AuthorizationException()
        coEvery { authRepository.getSessionState() } returns SessionState.INCOMPLETE

        assertFalse(manager.refreshSession(serverId = 1))
    }

    @Test
    fun `Given server unreachable when refreshSession then returns true`() = runTest {
        coEvery { authRepository.retrieveExternalAuthentication(true) } throws IOException("timeout")
        coEvery { authRepository.getSessionState() } returns SessionState.STORED

        assertTrue(manager.refreshSession(serverId = 1))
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

    @ParameterizedTest
    @EnumSource(SessionState::class, names = ["INCOMPLETE", "FROM_ANOTHER_DEVICE", "LOST"])
    fun `Given auth failure with session lost when getExternalAuth then returns Failed with SessionRevoked`(
        state: SessionState,
    ) = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws Exception("Auth failed")
        coEvery { authRepository.getSessionState() } returns state

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is ExternalAuthResult.Failed)
        val failed = result as ExternalAuthResult.Failed
        assertEquals("externalAuthCallback(false)", failed.callbackScript)
        val error = failed.error as FrontendConnectionError.SessionRevoked
        assertEquals("Auth failed", error.errorDetails)
        assertEquals("ExternalAuthFailed", error.rawErrorType)
    }

    @Test
    fun `Given SSL handshake failure when getExternalAuth then returns Failed with SslError`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery {
            authRepository.retrieveExternalAuthentication(false)
        } throws SSLHandshakeException("handshake failed")
        coEvery { authRepository.getSessionState() } returns SessionState.STORED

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
        coEvery { authRepository.getSessionState() } returns SessionState.STORED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        val failed = result as ExternalAuthResult.Failed
        assertTrue(failed.error is FrontendConnectionError.SslError)
        assertEquals("ExternalAuthSsl", failed.error?.rawErrorType)
    }

    @Test
    fun `Given socket timeout when getExternalAuth then returns Failed with Timeout`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws SocketTimeoutException("timed out")
        coEvery { authRepository.getSessionState() } returns SessionState.STORED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        val failed = result as ExternalAuthResult.Failed
        assertTrue(failed.error is FrontendConnectionError.Timeout)
        assertEquals("ExternalAuthTimeout", failed.error?.rawErrorType)
    }

    @Test
    fun `Given auth failure with stored session when getExternalAuth then returns Failed without error`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws Exception("Auth failed")
        coEvery { authRepository.getSessionState() } returns SessionState.STORED

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is ExternalAuthResult.Failed)
        val failed = result as ExternalAuthResult.Failed
        assertEquals("externalAuthCallback(false)", failed.callbackScript)
        assertNull(failed.error)
    }

    @Test
    fun `Given auth failure and session check failure when getExternalAuth then returns Failed with SessionRevoked`() = runTest {
        val payload = AuthPayload(callback = "externalAuthCallback", force = false)
        coEvery { authRepository.retrieveExternalAuthentication(false) } throws Exception("Auth failed")
        coEvery { authRepository.getSessionState() } throws Exception("Session check failed")

        val result = manager.getExternalAuth(serverId = 1, payload = payload)

        // When session check fails, treated as incomplete and returns SessionRevoked
        assertTrue(result is ExternalAuthResult.Failed)
        val failed = result as ExternalAuthResult.Failed
        assertEquals("externalAuthCallback(false)", failed.callbackScript)
        val error = failed.error as FrontendConnectionError.SessionRevoked
        assertEquals("Auth failed", error.errorDetails)
        assertEquals("ExternalAuthFailed", error.rawErrorType)
    }

    @Test
    fun `Given successful revoke when revokeExternalAuth then removes the server and returns Success`() = runTest {
        val payload = AuthPayload(callback = "revokeCallback", force = false)
        coEvery { authRepository.revokeSession() } returns Unit

        val result = manager.revokeExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is RevokeAuthResult.Success)
        assertEquals("revokeCallback(true)", (result as RevokeAuthResult.Success).callbackScript)
        coVerifyOrder {
            authRepository.revokeSession()
            serverManager.removeServer(1)
        }
    }

    @Test
    fun `Given revoke failure when revokeExternalAuth then keeps the server and returns Failed`() = runTest {
        val payload = AuthPayload(callback = "revokeCallback", force = false)
        coEvery { authRepository.revokeSession() } throws Exception("Revoke failed")

        val result = manager.revokeExternalAuth(serverId = 1, payload = payload)

        assertTrue(result is RevokeAuthResult.Failed)
        assertEquals("revokeCallback(false)", (result as RevokeAuthResult.Failed).callbackScript)
        coVerify(exactly = 0) { serverManager.removeServer(any()) }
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

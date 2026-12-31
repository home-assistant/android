package io.homeassistant.companion.android.common.data.authentication.impl

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.LocalStorage
import io.homeassistant.companion.android.common.data.authentication.AuthorizationException
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.authentication.impl.entities.Token
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.ServerUpdater
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import retrofit2.Response

private const val SERVER_ID = 1
private const val INSTALL_ID = "install-id"
private const val SERVER_URL = "http://homeassistant:8123"
private const val CURRENT_REFRESH_TOKEN = "old-refresh"
private const val LOCK_ENABLED_KEY = "${SERVER_ID}_biometric_enabled"

class AuthenticationRepositoryImplTest {

    private val keyChangesFlow = MutableSharedFlow<String>()
    private val mapperSlot = slot<suspend () -> Any>()
    private val localStorage = mockk<LocalStorage> {
        every { observeChanges(*anyVararg<String>()) } returns keyChangesFlow
        coEvery {
            observeChanges(*anyVararg<String>(), mapper = capture(mapperSlot))
        } answers {
            merge(keyChangesFlow, flowOf("")).map { mapperSlot.captured.invoke() }
        }
    }

    private val authenticationService = mockk<AuthenticationService>()
    private val serverManager = mockk<ServerManager>(relaxed = true)
    private val repository = AuthenticationRepositoryImpl(
        authenticationService = authenticationService,
        serverManager = serverManager,
        serverId = SERVER_ID,
        localStorage = localStorage,
        installId = INSTALL_ID,
    )

    @Nested
    inner class LockEnabledRawFlow {

        @Test
        fun `Given collecting flow then the current setting is emitted immediately`() = runTest {
            coEvery { localStorage.getBoolean(LOCK_ENABLED_KEY) } returns true

            repository.lockEnabledRawFlow().test {
                assertTrue(awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given collecting flow when the lock setting changes then the updated value is emitted`() = runTest {
            coEvery { localStorage.getBoolean(LOCK_ENABLED_KEY) } returns true

            repository.lockEnabledRawFlow().test {
                assertTrue(awaitItem())

                coEvery { localStorage.getBoolean(LOCK_ENABLED_KEY) } returns false
                keyChangesFlow.emit(LOCK_ENABLED_KEY)

                assertFalse(awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    inner class GetSessionState {

        private val completeSession = ServerSessionInfo(
            accessToken = "access",
            refreshToken = CURRENT_REFRESH_TOKEN,
            tokenExpiration = 0,
            tokenType = "Bearer",
            installId = INSTALL_ID,
        )

        private fun storeServer(session: ServerSessionInfo, webhookId: String? = "webhook", url: String = SERVER_URL) {
            coEvery { serverManager.getServer(SERVER_ID) } returns Server(
                id = SERVER_ID,
                _name = "Home",
                connection = ServerConnectionInfo(externalUrl = url, webhookId = webhookId),
                session = session,
                user = ServerUserInfo(),
            )
        }

        @Test
        fun `Given complete session of this device when getting the state then it is STORED`() = runTest {
            storeServer(completeSession)

            assertEquals(SessionState.STORED, repository.getSessionState())
        }

        @Test
        fun `Given registered server without refresh token when getting the state then it is LOST`() = runTest {
            storeServer(completeSession.copy(refreshToken = null))

            assertEquals(SessionState.LOST, repository.getSessionState())
        }

        @Test
        fun `Given unregistered server without refresh token when getting the state then it is INCOMPLETE`() = runTest {
            storeServer(completeSession.copy(refreshToken = null), webhookId = null)

            assertEquals(SessionState.INCOMPLETE, repository.getSessionState())
        }

        @Test
        fun `Given session of another device when getting the state then it is FROM_ANOTHER_DEVICE`() = runTest {
            storeServer(completeSession.copy(installId = "another-device"))

            assertEquals(SessionState.FROM_ANOTHER_DEVICE, repository.getSessionState())
        }

        @Test
        fun `Given revoked session of another device when getting the state then it is FROM_ANOTHER_DEVICE`() = runTest {
            storeServer(completeSession.copy(refreshToken = null, installId = "another-device"))

            assertEquals(SessionState.FROM_ANOTHER_DEVICE, repository.getSessionState())
        }

        @Test
        fun `Given session of another device without URL when getting the state then it is FROM_ANOTHER_DEVICE`() = runTest {
            storeServer(completeSession.copy(installId = "another-device"), url = "")

            assertEquals(SessionState.FROM_ANOTHER_DEVICE, repository.getSessionState())
        }

        @Test
        fun `Given registered server without install ID when getting the state then it is INCOMPLETE`() = runTest {
            storeServer(completeSession.copy(installId = null))

            assertEquals(SessionState.INCOMPLETE, repository.getSessionState())
        }

        @Test
        fun `Given server without URL when getting the state then it is INCOMPLETE`() = runTest {
            storeServer(completeSession, url = "")

            assertEquals(SessionState.INCOMPLETE, repository.getSessionState())
        }
    }

    @Nested
    inner class RefreshSession {

        private val server = Server(
            id = SERVER_ID,
            _name = "Home",
            connection = ServerConnectionInfo(externalUrl = SERVER_URL),
            session = ServerSessionInfo(
                accessToken = "old-access",
                refreshToken = CURRENT_REFRESH_TOKEN,
                tokenExpiration = 0,
                tokenType = "Bearer",
                installId = INSTALL_ID,
            ),
            user = ServerUserInfo(),
        )

        private var urlState: UrlState = UrlState.HasUrl(SERVER_URL.toHttpUrl().toUrl())

        @BeforeEach
        fun setup() {
            val connectionStateProvider = mockk<ServerConnectionStateProvider> {
                every { urlFlow(any()) } answers { flowOf(urlState) }
            }
            coEvery { serverManager.getServer(SERVER_ID) } returns server
            coEvery { serverManager.connectionStateProvider(SERVER_ID) } returns connectionStateProvider
        }

        private suspend fun refreshWith(token: Token): ServerSessionInfo {
            coEvery {
                authenticationService.refreshToken(any(), any(), CURRENT_REFRESH_TOKEN, any())
            } returns Response.success(token)
            val update = slot<ServerUpdater.() -> Unit>()

            repository.retrieveExternalAuthentication(forceRefresh = true)

            coVerify { serverManager.updateServer(SERVER_ID, capture(update)) }
            return ServerUpdater(server).apply(update.captured).applyTo(server).session
        }

        @Test
        fun `Given a response without refresh token when refreshing then the current refresh token is kept`() = runTest {
            val session = refreshWith(Token(accessToken = "new-access", expiresIn = 1800, tokenType = "Bearer"))

            assertEquals("new-access", session.accessToken)
            assertEquals(CURRENT_REFRESH_TOKEN, session.refreshToken)
        }

        @Test
        fun `Given a response with refresh token when refreshing then the new refresh token is stored`() = runTest {
            val session = refreshWith(
                Token(
                    accessToken = "new-access",
                    expiresIn = 1800,
                    refreshToken = "new-refresh",
                    tokenType = "Bearer",
                ),
            )

            assertEquals("new-refresh", session.refreshToken)
        }

        /** Makes [serverManager] keep the session updates, like the real one. */
        private fun storeServerUpdates() {
            var stored = server
            coEvery { serverManager.getServer(SERVER_ID) } answers { stored }
            coEvery { serverManager.updateServer(SERVER_ID, any()) } answers {
                stored = ServerUpdater(stored).apply(secondArg<ServerUpdater.() -> Unit>()).applyTo(stored)
            }
        }

        @Test
        fun `Given an expired session when several callers need it then the token is refreshed once`() = runTest {
            storeServerUpdates()
            coEvery {
                authenticationService.refreshToken(any(), any(), any(), any())
            } coAnswers {
                // Suspend so the other callers reach the refresh while this one is in flight.
                delay(1)
                Response.success(
                    Token(
                        accessToken = "new-access",
                        expiresIn = 1800,
                        refreshToken = "new-refresh",
                        tokenType = "Bearer",
                    ),
                )
            }

            val accessTokens = List(3) { async { repository.retrieveAccessToken() } }.awaitAll()

            assertEquals(List(3) { "new-access" }, accessTokens)
            coVerify(exactly = 1) { authenticationService.refreshToken(any(), any(), CURRENT_REFRESH_TOKEN, any()) }
        }

        @Test
        fun `Given a refresh in flight when the caller is cancelled then the new refresh token is still stored`() = runTest {
            storeServerUpdates()
            val requestSent = CompletableDeferred<Unit>()
            coEvery {
                authenticationService.refreshToken(any(), any(), CURRENT_REFRESH_TOKEN, any())
            } coAnswers {
                requestSent.complete(Unit)
                delay(1)
                Response.success(
                    Token(
                        accessToken = "new-access",
                        expiresIn = 1800,
                        refreshToken = "new-refresh",
                        tokenType = "Bearer",
                    ),
                )
            }
            val caller = launch { repository.retrieveAccessToken() }
            requestSent.await()

            caller.cancelAndJoin()

            assertEquals("new-refresh", serverManager.getServer(SERVER_ID)?.session?.refreshToken)
        }

        @Test
        fun `Given the server rejects the refresh token when refreshing then the session is revoked`() = runTest {
            storeServerUpdates()
            coEvery {
                authenticationService.refreshToken(any(), any(), CURRENT_REFRESH_TOKEN, any())
            } returns Response.error(400, """{"error":"invalid_grant"}""".toResponseBody())
            coEvery { authenticationService.revokeTokenLegacy(any(), CURRENT_REFRESH_TOKEN, any()) } just Runs

            val result = runCatching { repository.retrieveAccessToken() }

            assertTrue(result.exceptionOrNull() is AuthorizationException)
            assertNull(serverManager.getServer(SERVER_ID)?.session?.refreshToken)
            assertEquals(SessionState.INCOMPLETE, repository.getSessionState())
        }

        /** Makes the token endpoint answer with a new session once [response] completes. */
        private fun refreshOnceCompleted(response: CompletableDeferred<Unit>): CompletableDeferred<Unit> {
            val requestSent = CompletableDeferred<Unit>()
            coEvery {
                authenticationService.refreshToken(any(), any(), any(), any())
            } coAnswers {
                requestSent.complete(Unit)
                response.await()
                Response.success(
                    Token(
                        accessToken = "new-access",
                        expiresIn = 1800,
                        refreshToken = "new-refresh",
                        tokenType = "Bearer",
                    ),
                )
            }
            return requestSent
        }

        @Test
        fun `Given a caller waiting for a refresh when the URL becomes insecure then it does not use the session`() = runTest {
            storeServerUpdates()
            val response = CompletableDeferred<Unit>()
            val requestSent = refreshOnceCompleted(response)
            val refreshing = async { repository.retrieveAccessToken() }
            requestSent.await()
            val waiting = async { runCatching { repository.retrieveExternalAuthentication(forceRefresh = true) } }
            yield()

            urlState = UrlState.InsecureState
            response.complete(Unit)

            assertEquals("new-access", refreshing.await())
            assertTrue(waiting.await().exceptionOrNull() is AuthorizationException)
            coVerify(exactly = 1) { authenticationService.refreshToken(any(), any(), any(), any()) }
        }

        @Test
        fun `Given a refresh in flight when revoking the session then the new refresh token is revoked`() = runTest {
            storeServerUpdates()
            val response = CompletableDeferred<Unit>()
            val requestSent = refreshOnceCompleted(response)
            coEvery { authenticationService.revokeTokenLegacy(any(), any(), any()) } just Runs
            val refreshing = async { repository.retrieveAccessToken() }
            requestSent.await()
            val revoking = launch { repository.revokeSession() }
            yield()

            response.complete(Unit)
            refreshing.await()
            revoking.join()

            coVerify(exactly = 1) { authenticationService.revokeTokenLegacy(any(), "new-refresh", any()) }
            assertNull(serverManager.getServer(SERVER_ID)?.session?.refreshToken)
        }
    }
}

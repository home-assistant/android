package io.homeassistant.companion.android.reauthentication

import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.authentication.ServerRegistrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.ServerUpdater
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CurrentUserResponse
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.homeassistant.companion.android.database.server.TemporaryServer
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val SERVER_ID = 1
private const val URL = "https://home.example.com"
private const val AUTH_CODE = "auth-code"

@OptIn(ExperimentalCoroutinesApi::class)
class ReauthenticateServerUseCaseTest {

    private val serverManager: ServerManager = mockk()
    private val serverRegistrationRepository: ServerRegistrationRepository = mockk()
    private val authenticationRepository: AuthenticationRepository = mockk()
    private val webSocketRepository: WebSocketRepository = mockk()

    private val storedUser = ServerUserInfo(id = "user-1", name = "Paulus", isOwner = true, isAdmin = true)
    private val newSession = ServerSessionInfo(
        accessToken = "new-access",
        refreshToken = "new-refresh",
        tokenExpiration = 1234L,
        tokenType = "Bearer",
        installId = "install-id",
    )

    /** The server as stored, replaced by every update like the database would. */
    private var server = Server(
        id = SERVER_ID,
        _name = "Home",
        connection = ServerConnectionInfo(externalUrl = URL),
        session = ServerSessionInfo(accessToken = "old-access", installId = "install-id"),
        user = storedUser,
    )

    private lateinit var useCase: ReauthenticateServerUseCase

    @BeforeEach
    fun setUp() {
        coEvery { serverManager.getServer(SERVER_ID) } answers { server }
        coEvery { serverManager.updateServer(SERVER_ID, any()) } answers {
            val updater = ServerUpdater(server).apply(secondArg<ServerUpdater.() -> Unit>())
            server = server.copy(
                session = ServerSessionInfo(
                    accessToken = updater.session.accessToken,
                    refreshToken = updater.session.refreshToken,
                    tokenExpiration = updater.session.tokenExpiration,
                    tokenType = updater.session.tokenType,
                    installId = updater.session.installId,
                ),
                user = ServerUserInfo(
                    id = updater.user.id,
                    name = updater.user.name,
                    isOwner = updater.user.isOwner,
                    isAdmin = updater.user.isAdmin,
                    picturePath = updater.user.picturePath,
                ),
            )
        }
        coEvery { serverManager.authenticationRepository(SERVER_ID) } returns authenticationRepository
        coEvery { serverManager.webSocketRepository(SERVER_ID) } returns webSocketRepository
        coJustRun { authenticationRepository.revokeSession() }
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(URL, AUTH_CODE, allowInsecureConnection = null)
        } returns TemporaryServer(externalUrl = URL, session = newSession, allowInsecureConnection = null)
        useCase = ReauthenticateServerUseCase(serverManager, serverRegistrationRepository)
    }

    @Test
    fun `Given same user logs in when invoked then stores the new session and returns Success`() = runTest {
        coEvery { webSocketRepository.getCurrentUser() } returns currentUser(id = "user-1")

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(ReauthenticationResult.Success, result)
        assertEquals(newSession, server.session)
        coVerify(exactly = 0) { authenticationRepository.revokeSession() }
    }

    @Test
    fun `Given server without stored user when invoked then accepts the session without checking the user`() = runTest {
        server = server.copy(user = ServerUserInfo())

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(ReauthenticationResult.Success, result)
        assertEquals(newSession, server.session)
        coVerify(exactly = 0) { webSocketRepository.getCurrentUser() }
    }

    @Test
    fun `Given another user logs in when invoked then revokes the session, restores the user and returns DifferentUser`() = runTest {
        coEvery { webSocketRepository.getCurrentUser() } coAnswers {
            // Fetching the current user stores it on the server
            server = server.copy(user = ServerUserInfo(id = "user-2", name = "Other"))
            currentUser(id = "user-2")
        }

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(ReauthenticationResult.DifferentUser, result)
        coVerify { authenticationRepository.revokeSession() }
        assertEquals(null, server.session.refreshToken)
        assertEquals(storedUser, server.user)
    }

    @Test
    fun `Given user cannot be fetched when invoked then drops the session and returns Failed`() = runTest {
        coEvery { webSocketRepository.getCurrentUser() } returns null

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(ReauthenticationResult.Failed, result)
        coVerify { authenticationRepository.revokeSession() }
        assertEquals(null, server.session.refreshToken)
    }

    @Test
    fun `Given revoking the rejected session fails when invoked then still clears it locally`() = runTest {
        coEvery { webSocketRepository.getCurrentUser() } returns currentUser(id = "user-2")
        coEvery { authenticationRepository.revokeSession() } throws IOException("offline")

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(ReauthenticationResult.DifferentUser, result)
        assertEquals(null, server.session.refreshToken)
    }

    @Test
    fun `Given caller cancelled while verifying another user when invoked then still drops the session`() = runTest {
        val currentUser = CompletableDeferred<CurrentUserResponse>()
        coEvery { webSocketRepository.getCurrentUser() } coAnswers { currentUser.await() }

        val job = launch { useCase(SERVER_ID, URL, AUTH_CODE) }
        runCurrent()
        assertEquals(newSession, server.session)

        job.cancel()
        currentUser.complete(currentUser(id = "user-2"))
        job.join()

        coVerify { authenticationRepository.revokeSession() }
        assertEquals(null, server.session.refreshToken)
        assertEquals(storedUser, server.user)
    }

    @Test
    fun `Given authorization code is rejected when invoked then keeps the server untouched and returns Failed`() = runTest {
        val original = server
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(any(), any(), any())
        } throws IOException("offline")

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(ReauthenticationResult.Failed, result)
        assertEquals(original, server)
    }

    @Test
    fun `Given unknown server when invoked then returns Failed without requesting a session`() = runTest {
        coEvery { serverManager.getServer(SERVER_ID) } returns null

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(ReauthenticationResult.Failed, result)
        coVerify(exactly = 0) { serverRegistrationRepository.registerAuthorizationCode(any(), any(), any()) }
    }

    private fun currentUser(id: String) = CurrentUserResponse(id = id, name = "name", isOwner = false, isAdmin = false)
}

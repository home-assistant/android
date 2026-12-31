package io.homeassistant.companion.android.reauthentication

import io.homeassistant.companion.android.common.data.authentication.ServerRegistrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.ServerUpdater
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
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

private const val SERVER_ID = 1
private const val URL = "https://home.example.com"
private const val AUTH_CODE = "auth-code"
private const val USER_ID = "user-1"

@OptIn(ExperimentalCoroutinesApi::class)
class ReauthenticateServerUseCaseTest {

    private val serverManager: ServerManager = mockk()
    private val serverRegistrationRepository: ServerRegistrationRepository = mockk()
    private val verifySessionUser: VerifySessionUserUseCase = mockk()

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
        _version = "2026.12.0",
        connection = ServerConnectionInfo(externalUrl = URL),
        session = ServerSessionInfo(accessToken = "old-access", installId = "install-id"),
        user = ServerUserInfo(id = USER_ID, name = "Paulus", isOwner = true, isAdmin = true),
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
            )
        }
        coJustRun { serverRegistrationRepository.revokeToken(any(), any(), any()) }
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(URL, AUTH_CODE, allowInsecureConnection = null)
        } returns TemporaryServer(externalUrl = URL, session = newSession, allowInsecureConnection = null)
        useCase = ReauthenticateServerUseCase(serverManager, serverRegistrationRepository, verifySessionUser)
    }

    @Test
    fun `Given same user logs in when invoked then stores the new session and returns Success`() = runTest {
        givenVerification(SessionUserVerification.Verified)

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(ReauthenticationResult.Success, result)
        assertEquals(newSession, server.session)
        coVerify(exactly = 0) { serverRegistrationRepository.revokeToken(any(), any(), any()) }
    }

    @Test
    fun `Given server without stored user when invoked then accepts the session without checking the user`() = runTest {
        server = server.copy(user = ServerUserInfo())

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(ReauthenticationResult.Success, result)
        assertEquals(newSession, server.session)
        coVerify(exactly = 0) { verifySessionUser(any(), any(), any()) }
    }

    @ParameterizedTest
    @CsvSource("DifferentUser,DifferentUser", "Unknown,Failed")
    fun `Given user is not verified when invoked then revokes the session without storing it`(
        verification: String,
        expected: String,
    ) = runTest {
        val original = server
        givenVerification(
            when (verification) {
                "DifferentUser" -> SessionUserVerification.DifferentUser
                else -> SessionUserVerification.Unknown
            },
        )

        val result = useCase(SERVER_ID, URL, AUTH_CODE)

        assertEquals(expected, result.toString())
        assertEquals(original, server)
        coVerify { serverRegistrationRepository.revokeToken(URL.toHttpUrl(), "new-refresh", server.version) }
    }

    @Test
    fun `Given revoking the rejected session fails when invoked then still returns the outcome`() = runTest {
        givenVerification(SessionUserVerification.DifferentUser)
        coEvery { serverRegistrationRepository.revokeToken(any(), any(), any()) } throws IOException("offline")

        assertEquals(ReauthenticationResult.DifferentUser, useCase(SERVER_ID, URL, AUTH_CODE))
    }

    @Test
    fun `Given caller cancelled while verifying when invoked then revokes the session without storing it`() = runTest {
        val original = server
        val verification = CompletableDeferred<SessionUserVerification>()
        coEvery { verifySessionUser(any(), any(), any()) } coAnswers { verification.await() }

        val job = launch { useCase(SERVER_ID, URL, AUTH_CODE) }
        runCurrent()
        job.cancel()
        job.join()

        assertEquals(original, server)
        coVerify { serverRegistrationRepository.revokeToken(URL.toHttpUrl(), "new-refresh", server.version) }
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

    private fun givenVerification(verification: SessionUserVerification) {
        coEvery { verifySessionUser(URL.toHttpUrl(), "new-access", USER_ID) } returns verification
    }
}

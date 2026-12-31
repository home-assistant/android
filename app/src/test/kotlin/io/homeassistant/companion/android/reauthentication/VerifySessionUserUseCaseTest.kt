package io.homeassistant.companion.android.reauthentication

import io.homeassistant.companion.android.common.data.authentication.SessionUserRepository
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

private val URL = "https://home.example.com".toHttpUrl()
private const val ACCESS_TOKEN = "access-token"

class VerifySessionUserUseCaseTest {

    private val sessionUserRepository: SessionUserRepository = mockk()
    private val verifySessionUser = VerifySessionUserUseCase(sessionUserRepository)

    @Test
    fun `Given session of the expected user when invoked then returns Verified`() = runTest {
        coEvery { sessionUserRepository.getUserId(URL, ACCESS_TOKEN) } returns "user-1"

        assertEquals(SessionUserVerification.Verified, verifySessionUser(URL, ACCESS_TOKEN, "user-1"))
    }

    @Test
    fun `Given session of another user when invoked then returns DifferentUser`() = runTest {
        coEvery { sessionUserRepository.getUserId(URL, ACCESS_TOKEN) } returns "user-2"

        assertEquals(SessionUserVerification.DifferentUser, verifySessionUser(URL, ACCESS_TOKEN, "user-1"))
    }

    @Test
    fun `Given server does not give the user when invoked then returns Unknown`() = runTest {
        coEvery { sessionUserRepository.getUserId(URL, ACCESS_TOKEN) } returns null

        assertEquals(SessionUserVerification.Unknown, verifySessionUser(URL, ACCESS_TOKEN, "user-1"))
    }

    @Test
    fun `Given server cannot be reached when invoked then returns Unknown`() = runTest {
        coEvery { sessionUserRepository.getUserId(URL, ACCESS_TOKEN) } throws IOException("offline")

        assertEquals(SessionUserVerification.Unknown, verifySessionUser(URL, ACCESS_TOKEN, "user-1"))
    }
}

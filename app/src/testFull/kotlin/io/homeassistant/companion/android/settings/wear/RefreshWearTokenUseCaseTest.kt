package io.homeassistant.companion.android.settings.wear

import io.homeassistant.companion.android.common.data.authentication.AuthorizationException
import io.homeassistant.companion.android.common.data.authentication.ServerRegistrationRepository
import io.homeassistant.companion.android.common.data.authentication.impl.entities.Token
import io.homeassistant.companion.android.common.data.integration.IntegrationException
import io.homeassistant.companion.android.common.data.integration.IntegrationHttpException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

class RefreshWearTokenUseCaseTest {

    private val serverRegistrationRepository: ServerRegistrationRepository = mockk()
    private val useCase = RefreshWearTokenUseCase(serverRegistrationRepository)

    private fun createWearServer(
        externalUrl: String = "https://ha.local:8123",
        cloudUrl: String? = null,
    ) = WearServer(
        serverId = 42,
        externalUrl = externalUrl,
        cloudUrl = cloudUrl,
        webhookId = "test_webhook",
        cloudhookUrl = null,
        accessToken = null,
    )

    @Test
    fun `Given successful token refresh, when invoking use case, then return server with new access token`() = runTest {
        val server = createWearServer()
        val refreshToken = "refresh_token_123"
        val newAccessToken = "new_access_token_456"
        val urlSlot = slot<HttpUrl>()

        coEvery {
            serverRegistrationRepository.refreshToken(capture(urlSlot), any())
        } returns Token(newAccessToken, 3600, refreshToken, "Bearer")

        val result = useCase(server, refreshToken)

        assertEquals(newAccessToken, result.accessToken)
        assertEquals(server.externalUrl, result.externalUrl)
        assertEquals("https://ha.local:8123/".toHttpUrl(), urlSlot.captured)
        coVerify {
            serverRegistrationRepository.refreshToken(any(), refreshToken)
        }
    }

    @Test
    fun `Given AuthorizationException from repository, when invoking use case, then throw IntegrationException with AuthorizationException cause`() = runTest {
        val server = createWearServer()

        coEvery {
            serverRegistrationRepository.refreshToken(any(), any())
        } throws AuthorizationException()

        try {
            useCase(server, "refresh_token")
            fail("Expected IntegrationException to be thrown")
        } catch (e: IntegrationException) {
            assertInstanceOf(AuthorizationException::class.java, e.cause)
        }
    }

    @Test
    fun `Given IntegrationHttpException from repository, when invoking use case, then throw IntegrationException`() = runTest {
        val server = createWearServer()

        coEvery {
            serverRegistrationRepository.refreshToken(any(), any())
        } throws IntegrationHttpException("Error calling refresh token", 401)

        try {
            useCase(server, "refresh_token")
            fail("Expected IntegrationException to be thrown")
        } catch (e: IntegrationException) {
            val cause = assertInstanceOf(IntegrationHttpException::class.java, e.cause)
            assertEquals(401, cause.httpCode)
        }
    }
}

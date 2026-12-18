package io.homeassistant.companion.android.common.data.authentication

import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService
import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService.Companion.SEGMENT_AUTH_TOKEN
import io.homeassistant.companion.android.common.data.authentication.impl.entities.Token
import io.homeassistant.companion.android.common.data.integration.IntegrationException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import retrofit2.Response

class AuthenticationDataSourceTest {

    private val authenticationService: AuthenticationService = mockk()
    private val dataSource = AuthenticationDataSource { authenticationService }

    @Test
    fun `Given valid refresh response, when refreshing token, then return token and call service correctly`() = runTest {
        val baseUrl = "https://ha.local:8123".toHttpUrl()
        val refreshToken = "refresh_token_123"
        val expectedToken = Token("new_access_token", 3600, refreshToken, "Bearer")
        val urlSlot = slot<HttpUrl>()

        coEvery {
            authenticationService.refreshToken(capture(urlSlot), any(), any(), any())
        } returns Response.success(expectedToken)

        val result = dataSource.refreshToken(baseUrl, refreshToken)

        assertEquals(expectedToken, result)
        assertTrue(urlSlot.captured.encodedPath.endsWith("/$SEGMENT_AUTH_TOKEN"))
        coVerify {
            authenticationService.refreshToken(
                any(),
                AuthenticationService.GRANT_TYPE_REFRESH,
                refreshToken,
                AuthenticationService.CLIENT_ID,
            )
        }
    }

    @Test
    fun `Given successful refresh response with null body, when refreshing token, then throw AuthorizationException`() = runTest {
        coEvery {
            authenticationService.refreshToken(any(), any(), any(), any())
        } returns Response.success(null)

        try {
            dataSource.refreshToken("https://ha.local:8123".toHttpUrl(), "refresh_token")
            fail("Expected AuthorizationException to be thrown")
        } catch (_: AuthorizationException) {
            // Expected
        }
    }

    @Test
    fun `Given error refresh response, when refreshing token, then throw IntegrationException with httpCode`() = runTest {
        coEvery {
            authenticationService.refreshToken(any(), any(), any(), any())
        } returns Response.error(401, mockk(relaxed = true))

        try {
            dataSource.refreshToken("https://ha.local:8123".toHttpUrl(), "refresh_token")
            fail("Expected IntegrationException to be thrown")
        } catch (e: IntegrationException) {
            assertEquals(401, e.httpCode)
        }
    }
}

package io.homeassistant.companion.android.common.data.authentication

import io.homeassistant.companion.android.common.util.di.SuspendProvider
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ProbeProxyAuthRedirectUseCaseTest {

    @Test
    fun `Given redirect with relative location when probing then resolves the redirect URL`() = runTest {
        val useCase = useCaseFor { request ->
            response(request, code = 302, location = "/login")
        }

        assertEquals("https://ha.example.com/login", useCase("https://ha.example.com/dashboard"))
    }

    @Test
    fun `Given redirect that downgrades HTTPS when probing then ignores the redirect`() = runTest {
        val useCase = useCaseFor { request ->
            response(request, code = 302, location = "http://auth.example.com/login")
        }

        assertNull(useCase("https://ha.example.com"))
    }

    @Test
    fun `Given a non-redirect response when probing then returns null`() = runTest {
        val useCase = useCaseFor { request ->
            response(request, code = 200, location = null)
        }

        assertNull(useCase("https://ha.example.com"))
    }

    @Test
    fun `Given a redirect without location when probing then returns null`() = runTest {
        val useCase = useCaseFor { request ->
            response(request, code = 302, location = null)
        }

        assertNull(useCase("https://ha.example.com"))
    }

    @Test
    fun `Given an invalid URL when probing then returns null`() = runTest {
        var clientRequested = false
        val useCase = ProbeProxyAuthRedirectUseCase(
            okHttpClientProvider = SuspendProvider {
                clientRequested = true
                OkHttpClient()
            },
        )

        assertNull(useCase("not a URL"))
        assertEquals(false, clientRequested)
    }

    @Test
    fun `Given a network failure when probing then returns null`() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { throw IOException("network unavailable") }
            .build()
        val useCase = ProbeProxyAuthRedirectUseCase(SuspendProvider { client })

        assertNull(useCase("https://ha.example.com"))
    }

    private fun useCaseFor(responseFactory: (Request) -> Response): ProbeProxyAuthRedirectUseCase {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain -> responseFactory(chain.request()) }
            .build()
        return ProbeProxyAuthRedirectUseCase(SuspendProvider { client })
    }

    private fun response(request: Request, code: Int, location: String?): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test")
        .apply { location?.let { header("Location", it) } }
        .body("".toResponseBody())
        .build()
}

package io.homeassistant.companion.android.frontend.download

import android.net.Uri
import android.webkit.URLUtil
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.HomeAssistantApis
import io.homeassistant.companion.android.common.data.keychain.ClientCertificateManager
import io.homeassistant.companion.android.util.DataUriDownloadManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ClientCertificateDownloadManagerTest {
    private val apis: HomeAssistantApis = mockk()
    private val certificates: ClientCertificateManager = mockk()
    private val fileManager: DataUriDownloadManager = mockk(relaxed = true)
    private val manager = ClientCertificateDownloadManager(apis, certificates, fileManager, Dispatchers.IO)
    private val origin = "https://ha.example:8443/initial".toHttpUrl()
    private val requests = mutableListOf<Request>()

    @BeforeEach
    fun setup() {
        mockkStatic(URLUtil::class)
        every { URLUtil.guessFileName(any(), any(), any()) } returns "backup.tar"
        every { fileManager.showDownloadNotification(any(), any(), any(), any()) } returns true
    }

    @Test
    fun `Given a same origin redirect when downloading then streams the authenticated response to Downloads`() = runTest {
        val body = ByteArray(32 * 1024) { index -> index.toByte() }
        val output = ByteArrayOutputStream()
        val file = mockk<Uri>()
        coEvery { fileManager.writeDownload(any(), any(), any()) } coAnswers {
            arg<(OutputStream) -> Unit>(2).invoke(output)
            file
        }
        serve { request ->
            if (request.url == origin) {
                response(request, 302, location = "/backup")
            } else {
                response(request, 200, data = body)
            }
        }

        assertEquals(DownloadResult.Forwarded, manager.download(origin, "", "application/x-tar", "Bearer synthetic"))

        assertEquals(listOf("/initial", "/backup"), requests.map { it.url.encodedPath })
        assertEquals(listOf("Bearer synthetic", "Bearer synthetic"), requests.map { it.header("Authorization") })
        assertArrayEquals(body, output.toByteArray())
        verify(exactly = 1) { fileManager.showDownloadNotification(any(), "backup.tar", "application/x-tar", file) }
    }

    @Test
    fun `Given a saved file when notifications are unavailable then returns completion feedback`() = runTest {
        val file = mockk<Uri>()
        serve { response(it, 200) }
        coEvery { fileManager.writeDownload(any(), any(), any()) } returns file
        every { fileManager.showDownloadNotification(any(), any(), any(), file) } returns false

        assertEquals(DownloadResult.Completed, manager.download(origin, "", "", null))
    }

    @ParameterizedTest
    @ValueSource(strings = ["https://external.example/file", "https://ha.example:8444/file", "http://ha.example:8443/file"])
    fun `Given a redirect outside the authenticated origin when downloading then does not request it`(location: String) = runTest {
        serve { response(it, 302, location = location) }

        assertEquals(DownloadResult.Error(commonR.string.downloads_failed), manager.download(origin, "", "", "Bearer synthetic"))

        assertEquals(listOf(origin), requests.map { it.url })
        coVerify(exactly = 0) { fileManager.writeDownload(any(), any(), any()) }
    }

    @ParameterizedTest
    @ValueSource(ints = [401, 403, 206, 502])
    fun `Given a failed or partial response when downloading then does not create a file`(code: Int) = runTest {
        serve { response(it, code) }

        assertEquals(DownloadResult.Error(commonR.string.downloads_failed), manager.download(origin, "", "", null))

        coVerify(exactly = 0) { fileManager.writeDownload(any(), any(), any()) }
    }

    @Test
    fun `Given an active transfer when the caller is cancelled then cancels the HTTP call`() = runTest {
        val started = CompletableDeferred<Unit>()
        val released = CountDownLatch(1)
        val cancelled = CompletableDeferred<Unit>()
        val client = OkHttpClient.Builder()
            .eventListener(
                object : EventListener() {
                    override fun canceled(call: Call) {
                        cancelled.complete(Unit)
                        released.countDown()
                    }
                },
            )
            .addInterceptor {
                started.complete(Unit)
                check(released.await(5, TimeUnit.SECONDS))
                throw IOException("Synthetic cancellation")
            }
            .build()
        coEvery { apis.getDownloadClient() } returns client
        val download = launch { manager.download(origin, "", "", null) }

        started.await()
        download.cancelAndJoin()

        cancelled.await()
        coVerify(exactly = 0) { fileManager.writeDownload(any(), any(), any()) }
    }

    private fun serve(result: (Request) -> Response) {
        val client = OkHttpClient.Builder().addInterceptor {
            requests += it.request()
            result(it.request())
        }.build()
        coEvery { apis.getDownloadClient() } returns client
    }

    private fun response(request: Request, code: Int, location: String? = null, data: ByteArray = byteArrayOf()): Response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Synthetic response")
        .body(data.toResponseBody("application/x-tar".toMediaType()))
        .apply { location?.let { header("Location", it) } }
        .build()
}

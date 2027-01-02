package io.homeassistant.companion.android.frontend.download

import android.app.DownloadManager
import android.net.Uri
import android.webkit.URLUtil
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.HomeAssistantApis
import io.homeassistant.companion.android.common.data.keychain.ClientCertProvider
import io.homeassistant.companion.android.common.data.keychain.ClientCertificateManager
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.frontend.EvaluateJavascriptUsage
import io.homeassistant.companion.android.frontend.externalbus.FrontendExternalBusRepository
import io.homeassistant.companion.android.frontend.session.ServerSessionManager
import io.homeassistant.companion.android.util.DownloadFileWriter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.verify
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.URL
import java.security.KeyStoreException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCoroutinesApi::class, EvaluateJavascriptUsage::class)
class FrontendDownloadManagerTest {
    private val systemDownloadManager: DownloadManager = mockk(relaxed = true)
    private val fileWriter: DownloadFileWriter = mockk(relaxed = true)
    private val sessionManager: ServerSessionManager = mockk(relaxed = true)
    private val certificates: ClientCertificateManager = mockk()
    private val provider: ClientCertProvider = mockk()
    private val apis: HomeAssistantApis = mockk()
    private val origin = "https://ha.example:8443/initial"
    private val externalBusRepository: FrontendExternalBusRepository = mockk(relaxed = true)

    private lateinit var manager: FrontendDownloadManager

    @BeforeEach
    fun setup() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val uriString = firstArg<String>()
            createMockUri(uriString)
        }

        mockkStatic(URLUtil::class)
        every { URLUtil.guessFileName(any(), any(), any()) } returns "downloaded_file"

        mockkConstructor(DownloadManager.Request::class)
        every { anyConstructed<DownloadManager.Request>().setMimeType(any()) } answers { self as DownloadManager.Request }
        every { anyConstructed<DownloadManager.Request>().setNotificationVisibility(any()) } answers { self as DownloadManager.Request }
        every { anyConstructed<DownloadManager.Request>().setDestinationInExternalPublicDir(any(), any()) } answers { self as DownloadManager.Request }
        every { anyConstructed<DownloadManager.Request>().addRequestHeader(any(), any()) } answers { self as DownloadManager.Request }

        coEvery { externalBusRepository.evaluateScript(any()) } returns null
        coEvery { certificates.getClientCertProvider() } returns provider
        every { provider.certificate } returns null

        every { fileWriter.showDownloadNotification(any(), any(), any(), any()) } returns true

        manager = FrontendDownloadManager(
            systemDownloadManager = systemDownloadManager,
            fileWriter = fileWriter,
            sessionManager = sessionManager,
            certificates = certificates,
            apis = apis,
            externalBusRepository = externalBusRepository,
        )
    }

    private fun createMockUri(uriString: String): Uri {
        val scheme = try {
            URL(uriString).protocol
        } catch (_: Exception) {
            uriString.substringBefore(":").takeIf { it != uriString }
        }
        return mockk<Uri> {
            every { this@mockk.scheme } returns scheme
            every { this@mockk.toString() } returns uriString
        }
    }

    @Nested
    inner class BlobDownload {

        @Test
        fun `Given blob URL when downloadFile called then evaluates blob trigger script and returns Forwarded`() = runTest {
            val scriptSlot = slot<String>()
            coEvery { externalBusRepository.evaluateScript(capture(scriptSlot)) } returns null

            val result = manager.downloadFile(
                url = "blob:https://example.com/abc-123",
                contentDisposition = "",
                mimetype = "application/pdf",
                serverId = 1,
            )

            assertEquals(DownloadResult.Forwarded, result)
            coVerify { externalBusRepository.evaluateScript(any()) }
            assertTrue(scriptSlot.captured.contains("""fetch("blob:https://example.com/abc-123")"""))
            assertTrue(scriptSlot.captured.contains("""{type:'handleBlob',data:reader.result,filename:"downloaded_file"}"""))
        }

        @Test
        fun `Given blob URL and filename with quotes backslashes and newlines when downloadFile called then script contains escaped literals`() = runTest {
            val scriptSlot = slot<String>()
            coEvery { externalBusRepository.evaluateScript(capture(scriptSlot)) } returns null
            every { URLUtil.guessFileName(any(), any(), any()) } returns "re\"port\\name\n.pdf"

            manager.downloadFile(
                url = "blob:https://example.com/a\"b\\c\nd",
                contentDisposition = "",
                mimetype = "application/pdf",
                serverId = 1,
            )

            assertTrue(scriptSlot.captured.contains("""fetch("blob:https://example.com/a\"b\\c\nd")"""))
            assertTrue(scriptSlot.captured.contains("""filename:"re\"port\\name\n.pdf"}"""))
        }
    }

    @Nested
    inner class HttpDownload {

        @Test
        fun `Given two servers when switching then only the matching server authorizes a download`() = runTest {
            val servers = mapOf(
                1 to ServerConnectionInfo(externalUrl = "https://ha.example"),
                2 to ServerConnectionInfo(externalUrl = "https://ha.example:8443"),
            )
            val url = "https://ha.example:8443/file"
            coEvery { sessionManager.canSafelySendCredentials(any(), any()) } answers {
                servers.getValue(firstArg<Int>()).isKnownUrl(secondArg())
            }
            coEvery { sessionManager.getAuthorizationHeader(2) } returns "Bearer second"
            every { provider.certificate } returns mockk()
            serve { request ->
                assertEquals("Bearer second", request.header("Authorization"))
                response(request, 200)
            }

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(url, "", "", 1))
            coVerify(exactly = 0) { apis.getDownloadClient() }
            coVerify(exactly = 0) { sessionManager.getAuthorizationHeader(any()) }

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(url, "", "", 2))
            coVerify(exactly = 1) { apis.getDownloadClient() }
            coVerify(exactly = 1) { systemDownloadManager.enqueue(any()) }
        }

        @Test
        fun `Given a failed certificate lookup when downloading then fails without forwarding credentials`() = runTest {
            val url = "https://ha.example/file"
            coEvery { sessionManager.canSafelySendCredentials(1, url) } returns true
            coEvery { certificates.getClientCertProvider() } throws KeyStoreException()

            assertEquals(DownloadResult.Error(commonR.string.downloads_failed), manager.downloadFile(url, "", "", 1))

            coVerify(exactly = 0) { sessionManager.getAuthorizationHeader(any()) }
            coVerify(exactly = 0) { systemDownloadManager.enqueue(any()) }
            coVerify(exactly = 0) { apis.getDownloadClient() }
        }

        @Test
        fun `Given a certificate when using plain HTTP then preserves the system download`() = runTest {
            val url = "http://example.com/backup.tar"
            coEvery { sessionManager.canSafelySendCredentials(2, url) } returns true
            every { provider.certificate } returns mockk()

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(url, "", "application/x-tar", 2))

            coVerify(exactly = 1) { systemDownloadManager.enqueue(any()) }
            coVerify(exactly = 0) { certificates.getClientCertProvider() }
            coVerify(exactly = 0) { apis.getDownloadClient() }
        }

        @Test
        fun `Given no usable certificate when downloading from a trusted HTTPS server then enqueues with authorization`() = runTest {
            coEvery { sessionManager.canSafelySendCredentials(serverId = 1, url = "https://example.com/file.pdf") } returns true
            coEvery { sessionManager.getAuthorizationHeader(serverId = 1) } returns "Bearer token123"

            val result = manager.downloadFile(
                url = "https://example.com/file.pdf",
                contentDisposition = "attachment; filename=\"file.pdf\"",
                mimetype = "application/pdf",
                serverId = 1,
            )

            assertEquals(DownloadResult.Forwarded, result)
            coVerify { systemDownloadManager.enqueue(any()) }
            verify { anyConstructed<DownloadManager.Request>().addRequestHeader("Authorization", "Bearer token123") }
        }

        @Test
        fun `Given https URL without safe credentials when downloadFile called then enqueues download without auth and returns Forwarded`() = runTest {
            coEvery { sessionManager.canSafelySendCredentials(serverId = 1, url = "https://untrusted.com/file.pdf") } returns false

            val result = manager.downloadFile(
                url = "https://untrusted.com/file.pdf",
                contentDisposition = "attachment; filename=\"file.pdf\"",
                mimetype = "application/pdf",
                serverId = 1,
            )

            assertEquals(DownloadResult.Forwarded, result)
            coVerify { systemDownloadManager.enqueue(any()) }
            verify(exactly = 0) {
                anyConstructed<DownloadManager.Request>().addRequestHeader("Authorization", any())
            }
        }

        @Test
        fun `Given null system download manager when downloadFile called with https URL then returns Error`() = runTest {
            val managerWithoutSystem = FrontendDownloadManager(
                systemDownloadManager = null,
                fileWriter = fileWriter,
                sessionManager = sessionManager,
                certificates = certificates,
                apis = apis,
                externalBusRepository = externalBusRepository,
            )

            val result = managerWithoutSystem.downloadFile(
                url = "https://example.com/file.pdf",
                contentDisposition = "attachment; filename=\"file.pdf\"",
                mimetype = "application/pdf",
                serverId = 1,
            )

            assertTrue(result is DownloadResult.Error)
            assertEquals(commonR.string.downloads_failed, (result as DownloadResult.Error).messageResId)
        }
    }

    @Nested
    inner class DataUriDownload {

        @Test
        fun `Given data URL when downloadFile called then saves via DownloadFileWriter and returns Forwarded`() = runTest {
            val dataUrl = "data:application/pdf;base64,SGVsbG8="

            val result = manager.downloadFile(
                url = dataUrl,
                contentDisposition = "",
                mimetype = "application/pdf",
                serverId = 1,
            )

            assertEquals(DownloadResult.Forwarded, result)
            coVerify { fileWriter.saveDataUri(url = dataUrl, mimetype = "application/pdf") }
        }
    }

    @Nested
    inner class UnknownScheme {

        @Test
        fun `Given unknown scheme URL when downloadFile called then returns OpenWithSystem`() = runTest {
            val result = manager.downloadFile(
                url = "ftp://example.com/file.txt",
                contentDisposition = "",
                mimetype = "text/plain",
                serverId = 1,
            )

            assertTrue(result is DownloadResult.OpenWithSystem)
            assertEquals("ftp://example.com/file.txt", (result as DownloadResult.OpenWithSystem).uri.toString())
        }
    }

    @Nested
    inner class HandleBlob {

        @Test
        fun `Given blob data when handleBlob called then saves via DownloadFileWriter and returns Forwarded`() = runTest {
            val data = "data:application/pdf;base64,SGVsbG8="
            val filename = "test.pdf"

            val result = manager.handleBlob(data = data, filename = filename)

            assertEquals(DownloadResult.Forwarded, result)
            coVerify {
                fileWriter.saveDataUri(
                    url = data,
                    mimetype = "",
                    filename = filename,
                )
            }
        }
    }

    @Nested
    inner class CertificateDownload {

        @BeforeEach
        fun useClientCertificate() {
            coEvery { sessionManager.canSafelySendCredentials(1, origin) } returns true
            coEvery { sessionManager.getAuthorizationHeader(1) } returns "Bearer synthetic"
            every { provider.certificate } returns mockk()
        }

        @Test
        fun `Given a same origin redirect when downloading then streams the authenticated response to Downloads`() = runTest {
            val body = ByteArray(32 * 1024) { index -> index.toByte() }
            val output = ByteArrayOutputStream()
            val file = mockk<Uri>()
            coEvery { fileWriter.writeDownload(any(), any(), any()) } coAnswers {
                arg<(OutputStream) -> Unit>(2).invoke(output)
                file
            }
            serve { request ->
                assertEquals("Bearer synthetic", request.header("Authorization"))
                response(request.newBuilder().url("https://ha.example:8443/backup").build(), 200, body)
            }

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(origin, "", "application/x-tar", 1))

            assertArrayEquals(body, output.toByteArray())
            verify(exactly = 1) { fileWriter.showDownloadNotification(any(), "downloaded_file", "application/x-tar", file) }
        }

        @Test
        fun `Given a saved file when notifications are unavailable then returns completion feedback`() = runTest {
            val file = mockk<Uri>()
            serve { response(it, 200) }
            coEvery { fileWriter.writeDownload(any(), any(), any()) } returns file
            every { fileWriter.showDownloadNotification(any(), any(), any(), file) } returns false

            assertEquals(DownloadResult.Completed, manager.downloadFile(origin, "", "", 1))
        }

        @ParameterizedTest
        @ValueSource(strings = ["https://external.example/file", "https://ha.example:8444/file", "http://ha.example:8443/file"])
        fun `Given a final response outside the requested origin then reports failure without saving`(location: String) = runTest {
            serve { response(it.newBuilder().url(location).build(), 200) }
            every { fileWriter.showDownloadNotification(any(), null, "", null) } returns false

            assertEquals(DownloadResult.Error(commonR.string.downloads_failed), manager.downloadFile(origin, "", "", 1))

            verify(exactly = 1) { fileWriter.showDownloadNotification(any(), null, "", null) }
            coVerify(exactly = 0) { fileWriter.writeDownload(any(), any(), any()) }
        }

        @ParameterizedTest
        @ValueSource(ints = [401, 403, 206, 502])
        fun `Given a failed or partial response when downloading then does not create a file`(code: Int) = runTest {
            serve { response(it, code) }

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(origin, "", "", 1))
            verify(exactly = 1) { fileWriter.showDownloadNotification(any(), null, "", null) }

            coVerify(exactly = 0) { fileWriter.writeDownload(any(), any(), any()) }
        }

        @Test
        fun `Given a storage failure when streaming then posts a failure notification`() = runTest {
            serve { response(it, 200) }
            coEvery { fileWriter.writeDownload(any(), any(), any()) } throws IOException("Write failed")

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(origin, "", "", 1))
            verify(exactly = 1) { fileWriter.showDownloadNotification(any(), null, "", null) }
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
            val download = launch { manager.downloadFile(origin, "", "", 1) }

            started.await()
            download.cancelAndJoin()

            cancelled.await()
            verify(exactly = 0) { fileWriter.showDownloadNotification(any(), any(), any(), any()) }
            coVerify(exactly = 0) { fileWriter.writeDownload(any(), any(), any()) }
        }
    }

    private fun serve(result: (Request) -> Response) {
        val client = OkHttpClient.Builder().addInterceptor {
            result(it.request())
        }.build()
        coEvery { apis.getDownloadClient() } returns client
    }

    private fun response(request: Request, code: Int, data: ByteArray = byteArrayOf()): Response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Synthetic response")
        .body(data.toResponseBody("application/x-tar".toMediaType()))
        .build()
}

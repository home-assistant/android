package io.homeassistant.companion.android.frontend.download

import android.app.DownloadManager
import android.net.Uri
import android.webkit.URLUtil
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.keychain.ClientCertificateManager.Status
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.frontend.EvaluateJavascriptUsage
import io.homeassistant.companion.android.frontend.externalbus.FrontendExternalBusRepository
import io.homeassistant.companion.android.frontend.session.ServerSessionManager
import io.homeassistant.companion.android.util.DataUriDownloadManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.verify
import java.net.URL
import java.security.KeyStoreException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class, EvaluateJavascriptUsage::class)
class FrontendDownloadManagerTest {
    private val systemDownloadManager: DownloadManager = mockk(relaxed = true)
    private val dataUriDownloadManager: DataUriDownloadManager = mockk(relaxed = true)
    private val sessionManager: ServerSessionManager = mockk(relaxed = true)
    private val certificateDownloadManager: ClientCertificateDownloadManager = mockk(relaxed = true)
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
        coEvery { certificateDownloadManager.getCertificateStatus() } returns Status.Unconfigured

        manager = FrontendDownloadManager(
            systemDownloadManager = systemDownloadManager,
            dataUriDownloadManager = dataUriDownloadManager,
            sessionManager = sessionManager,
            certificateDownloadManager = certificateDownloadManager,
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
        fun `Given a client certificate when downloading from the active HTTPS server then uses the app client`() = runTest {
            val url = "https://example.com/backup.tar"
            coEvery { sessionManager.canSafelySendCredentials(2, url) } returns true
            coEvery { sessionManager.getAuthorizationHeader(2) } returns "Bearer token2"
            coEvery { certificateDownloadManager.getCertificateStatus() } returns Status.Available
            coEvery { certificateDownloadManager.download(url.toHttpUrl(), "", "application/x-tar", "Bearer token2") } returns
                DownloadResult.Forwarded

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(url, "", "application/x-tar", 2))

            coVerify(exactly = 1) { certificateDownloadManager.download(url.toHttpUrl(), "", "application/x-tar", "Bearer token2") }
            coVerify(exactly = 0) { systemDownloadManager.enqueue(any()) }
        }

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
            coEvery { certificateDownloadManager.getCertificateStatus() } returns Status.Available
            coEvery { certificateDownloadManager.download(url.toHttpUrl(), "", "", "Bearer second") } returns DownloadResult.Forwarded

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(url, "", "", 1))
            coVerify(exactly = 0) { certificateDownloadManager.download(any(), any(), any(), any()) }
            coVerify(exactly = 0) { sessionManager.getAuthorizationHeader(any()) }

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(url, "", "", 2))
            coVerify(exactly = 1) { certificateDownloadManager.download(url.toHttpUrl(), "", "", "Bearer second") }
            coVerify(exactly = 1) { systemDownloadManager.enqueue(any()) }
        }

        @Test
        fun `Given a failed certificate lookup when downloading then fails without forwarding credentials`() = runTest {
            val url = "https://ha.example/file"
            coEvery { sessionManager.canSafelySendCredentials(1, url) } returns true
            coEvery { certificateDownloadManager.getCertificateStatus() } throws KeyStoreException()

            assertEquals(DownloadResult.Error(commonR.string.downloads_failed), manager.downloadFile(url, "", "", 1))

            coVerify(exactly = 0) { sessionManager.getAuthorizationHeader(any()) }
            coVerify(exactly = 0) { systemDownloadManager.enqueue(any()) }
            coVerify(exactly = 0) { certificateDownloadManager.download(any(), any(), any(), any()) }
        }

        @Test
        fun `Given an unavailable selected identity when downloading then fails without dispatching the request`() = runTest {
            val url = "https://ha.example/file"
            coEvery { sessionManager.canSafelySendCredentials(1, url) } returns true
            coEvery { certificateDownloadManager.getCertificateStatus() } returns Status.Unavailable

            assertEquals(DownloadResult.Error(commonR.string.downloads_failed), manager.downloadFile(url, "", "", 1))

            coVerify(exactly = 0) { sessionManager.getAuthorizationHeader(any()) }
            coVerify(exactly = 0) { systemDownloadManager.enqueue(any()) }
            coVerify(exactly = 0) { certificateDownloadManager.download(any(), any(), any(), any()) }
        }

        @Test
        fun `Given a certificate when using plain HTTP then preserves the system download`() = runTest {
            val url = "http://example.com/backup.tar"
            coEvery { sessionManager.canSafelySendCredentials(2, url) } returns true
            coEvery { certificateDownloadManager.getCertificateStatus() } returns Status.Available

            assertEquals(DownloadResult.Forwarded, manager.downloadFile(url, "", "application/x-tar", 2))

            coVerify(exactly = 1) { systemDownloadManager.enqueue(any()) }
            coVerify(exactly = 0) { certificateDownloadManager.getCertificateStatus() }
            coVerify(exactly = 0) { certificateDownloadManager.download(any(), any(), any(), any()) }
        }

        @Test
        fun `Given https URL with safe credentials when downloadFile called then enqueues download with auth and returns Forwarded`() = runTest {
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
                dataUriDownloadManager = dataUriDownloadManager,
                sessionManager = sessionManager,
                certificateDownloadManager = certificateDownloadManager,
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
        fun `Given data URL when downloadFile called then saves via DataUriDownloadManager and returns Forwarded`() = runTest {
            val dataUrl = "data:application/pdf;base64,SGVsbG8="

            val result = manager.downloadFile(
                url = dataUrl,
                contentDisposition = "",
                mimetype = "application/pdf",
                serverId = 1,
            )

            assertEquals(DownloadResult.Forwarded, result)
            coVerify { dataUriDownloadManager.saveDataUri(url = dataUrl, mimetype = "application/pdf") }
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
        fun `Given blob data when handleBlob called then saves via DataUriDownloadManager and returns Forwarded`() = runTest {
            val data = "data:application/pdf;base64,SGVsbG8="
            val filename = "test.pdf"

            val result = manager.handleBlob(data = data, filename = filename)

            assertEquals(DownloadResult.Forwarded, result)
            coVerify {
                dataUriDownloadManager.saveDataUri(
                    url = data,
                    mimetype = "",
                    filename = filename,
                )
            }
        }
    }
}

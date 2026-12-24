package io.homeassistant.companion.android.frontend.download

import android.app.DownloadManager
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil
import androidx.core.net.toUri
import dagger.hilt.android.scopes.ViewModelScoped
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.HomeAssistantApis
import io.homeassistant.companion.android.common.data.keychain.ClientCertificateManager
import io.homeassistant.companion.android.frontend.EvaluateJavascriptUsage
import io.homeassistant.companion.android.frontend.externalbus.FrontendExternalBusRepository
import io.homeassistant.companion.android.frontend.js.FrontendJsBridge.Companion.externalBusCallback
import io.homeassistant.companion.android.frontend.session.ServerSessionManager
import io.homeassistant.companion.android.util.DownloadFileWriter
import io.homeassistant.companion.android.util.hasSameOrigin
import io.homeassistant.companion.android.util.sensitive
import java.io.IOException
import java.net.HttpURLConnection
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber

/**
 * Manages file downloads triggered by the WebView.
 *
 * Handles four URI schemes:
 * - `blob:` — Injects JavaScript that reads the blob and sends it back as a data URI
 *   via the external bus (arriving as a [io.homeassistant.companion.android.frontend.externalbus.incoming.HandleBlobMessage])
 * - `http/https:` — Uses the app HTTP client for a configured HTTPS server when a client certificate
 *   is available. Other downloads use the system [DownloadManager].
 * - `data:` — Saves the inline data URI to the Downloads directory via [DownloadFileWriter]
 * - Other — Returns [DownloadResult.OpenWithSystem] for the ViewModel to handle
 *
 * The [handleBlob] method is called by the [io.homeassistant.companion.android.frontend.handler.FrontendMessageHandler]
 * when blob data arrives through the external bus.
 */
@ViewModelScoped
class FrontendDownloadManager @Inject constructor(
    private val systemDownloadManager: DownloadManager?,
    private val fileWriter: DownloadFileWriter,
    private val sessionManager: ServerSessionManager,
    private val certificates: ClientCertificateManager,
    private val apis: HomeAssistantApis,
    private val externalBusRepository: FrontendExternalBusRepository,
) {

    /**
     * Dispatches a download request based on the URI scheme.
     *
     * Called by the WebView download listener when the user initiates a download.
     *
     * @param url The URL of the file to download
     * @param contentDisposition The Content-Disposition header value
     * @param mimetype The MIME type of the file
     * @param serverId The current server ID for attaching auth credentials
     * @return The result of the download operation for the ViewModel to act on
     */
    suspend fun downloadFile(url: String, contentDisposition: String, mimetype: String, serverId: Int): DownloadResult {
        val uri = url.toUri()
        return when (uri.scheme?.lowercase()) {
            "blob" -> triggerBlobDownload(url = url, contentDisposition = contentDisposition, mimetype = mimetype)
            "http", "https" -> downloadHttpFile(
                url = url,
                contentDisposition = contentDisposition,
                mimetype = mimetype,
                serverId = serverId,
            )

            "data" -> {
                fileWriter.saveDataUri(url = url, mimetype = mimetype)
                DownloadResult.Forwarded
            }

            else -> DownloadResult.OpenWithSystem(uri = uri)
        }
    }

    /**
     * Handles a blob download that was read by the JavaScript fetch in [triggerBlobDownload].
     *
     * The fetch reads the blob as a data URL and sends it back through the external bus
     * as a [io.homeassistant.companion.android.frontend.externalbus.incoming.HandleBlobMessage].
     * This method saves that data URL to the Downloads directory.
     *
     * @param data The blob content encoded as a data URI
     * @param filename The filename from the anchor element, or null
     * @return The result of the save operation
     */
    suspend fun handleBlob(data: String, filename: String?): DownloadResult {
        fileWriter.saveDataUri(
            url = data,
            mimetype = "",
            filename = filename,
        )
        return DownloadResult.Forwarded
    }

    private suspend fun downloadHttpFile(
        url: String,
        contentDisposition: String,
        mimetype: String,
        serverId: Int,
    ): DownloadResult {
        return try {
            val trusted = sessionManager.canSafelySendCredentials(serverId, url)
            val target = url.toHttpUrlOrNull()
                ?.takeIf { trusted && it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            if (target != null && certificates.getClientCertProvider().certificate != null) {
                downloadViaOkHttp(target, contentDisposition, mimetype, getDownloadAuthorization(serverId))
            } else {
                val authorization = if (trusted) getDownloadAuthorization(serverId) else null
                downloadViaDownloadManager(url, contentDisposition, mimetype, authorization)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Network exceptions can contain the signed download URL.
            Timber.w("HTTP download failed (${e.javaClass.simpleName})")
            DownloadResult.Error(commonR.string.downloads_failed)
        }
    }

    private suspend fun downloadViaOkHttp(
        url: HttpUrl,
        contentDisposition: String,
        mimetype: String,
        authorization: String?,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).apply {
            authorization?.let { header("Authorization", it) }
        }.build()
        val call = apis.getDownloadClient().newCall(request)
        // Cancellation must also interrupt a blocking connect or body read.
        val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful || response.code == HttpURLConnection.HTTP_PARTIAL) {
                    Timber.w("Download rejected with HTTP status ${response.code}")
                    return@withContext reportDownloadFailure(url)
                }
                // An SSO redirect may return a successful login page instead of the requested file.
                if (!url.hasSameOrigin(response.request.url)) {
                    Timber.w("Download rejected after redirect to another origin")
                    return@withContext reportDownloadFailure(url)
                }
                saveResponse(response, contentDisposition, mimetype, url.hashCode())
            }
        } catch (e: IOException) {
            Timber.w("Download interrupted (${e.javaClass.simpleName})")
            reportDownloadFailure(url)
        } finally {
            cancelCall.cancel()
        }
    }

    private suspend fun reportDownloadFailure(url: HttpUrl): DownloadResult {
        currentCoroutineContext().ensureActive()
        val notified = fileWriter.showDownloadNotification(url.hashCode(), null, "", null)
        return if (notified) DownloadResult.Forwarded else DownloadResult.Error(commonR.string.downloads_failed)
    }

    private suspend fun saveResponse(
        response: Response,
        contentDisposition: String,
        mimetype: String,
        notificationId: Int,
    ): DownloadResult {
        val mime = mimetype.ifBlank {
            response.body.contentType()?.let { "${it.type}/${it.subtype}" } ?: "application/octet-stream"
        }
        val disposition = contentDisposition.ifBlank { response.header("Content-Disposition") }
        val filename = URLUtil.guessFileName(response.request.url.toString(), disposition, mime)
        val file = fileWriter.writeDownload(filename, mime) { output ->
            response.body.byteStream().copyTo(output)
        }
        val notified = fileWriter.showDownloadNotification(notificationId, filename, mime, file)
        return if (notified) DownloadResult.Forwarded else DownloadResult.Completed
    }

    private suspend fun downloadViaDownloadManager(
        url: String,
        contentDisposition: String,
        mimetype: String,
        authorization: String?,
    ): DownloadResult {
        if (systemDownloadManager == null) {
            Timber.e("Unable to start download, cannot get DownloadManager")
            return DownloadResult.Error(messageResId = commonR.string.downloads_failed)
        }
        withContext(Dispatchers.IO) {
            val uri = url.toUri()
            val request = DownloadManager.Request(uri)
                .setMimeType(mimetype)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    URLUtil.guessFileName(url, contentDisposition, mimetype),
                )

            authorization?.let { request.addRequestHeader("Authorization", it) }

            try {
                CookieManager.getInstance().getCookie(url)?.let { cookie ->
                    request.addRequestHeader("Cookie", cookie)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Cannot get cookies, probably not relevant
                Timber.w("Cookie header not set for download request (${e.javaClass.simpleName})")
            }

            systemDownloadManager.enqueue(request)
        }
        return DownloadResult.Forwarded
    }

    private suspend fun getDownloadAuthorization(serverId: Int): String? = try {
        sessionManager.getAuthorizationHeader(serverId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The URL may already be signed or the WebView may have an authentication cookie.
        Timber.w("Unable to prepare download authorization (${e.javaClass.simpleName})")
        null
    }

    /**
     * Triggers a blob download by fetching the blob data via the Fetch API and sending it back
     * through the external bus as a data URI for [handleBlob] to process.
     * Requires the blob URL to still be valid (not yet revoked by the frontend).
     *
     * Opts into [EvaluateJavascriptUsage] because we inject a small async function into the
     * frontend and, once it has read the blob as a data URL, we make it call back into
     * the external bus (via `window.externalBus(...)`) so the result is delivered through
     * the normal typed message path (see [handleBlob]). A dedicated externalBus event
     * could have been introduced for this, but the integration predates the
     * [EvaluateJavascriptUsage] policy and we also need it to work against older frontend
     * versions that do not expose such a message type.
     */
    @OptIn(EvaluateJavascriptUsage::class)
    private suspend fun triggerBlobDownload(url: String, contentDisposition: String, mimetype: String): DownloadResult {
        Timber.d("Triggering blob download for ${sensitive(url)}")
        val fallbackFilename = withContext(Dispatchers.IO) {
            URLUtil.guessFileName(url, contentDisposition, mimetype)
        }
        val safeUrl = JsonPrimitive(url)
        val safeFallbackFilename = JsonPrimitive(fallbackFilename)
        val blobCallback = externalBusCallback(
            jsonPayload = "{type:'handleBlob',data:reader.result,filename:$safeFallbackFilename}",
        )
        val jsCode = """
                (async function() {
                    try {
                        const response = await fetch($safeUrl);
                        if (!response.ok) {
                            console.error('Blob download failed: HTTP ' + response.status + ' for ${
            sensitive(safeUrl.toString())
        }');
                            return;
                        }
                        const blob = await response.blob();
                        const reader = new FileReader();
                        reader.onloadend = $blobCallback;
                        reader.readAsDataURL(blob);
                    } catch (e) {
                        console.error('Blob download failed:', e);
                    }
                })();
        """.trimIndent()
        externalBusRepository.evaluateScript(jsCode)
        return DownloadResult.Forwarded
    }
}

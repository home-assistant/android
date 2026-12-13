package io.homeassistant.companion.android.frontend.download

import android.webkit.URLUtil
import androidx.annotation.VisibleForTesting
import dagger.hilt.android.scopes.ViewModelScoped
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.HomeAssistantApis
import io.homeassistant.companion.android.common.data.keychain.ClientCertificateManager
import io.homeassistant.companion.android.util.DataUriDownloadManager
import io.homeassistant.companion.android.util.hasSameOrigin
import java.net.HttpURLConnection
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

/** Streams downloads that need the app's client certificate into public Downloads. */
@ViewModelScoped
internal class ClientCertificateDownloadManager @VisibleForTesting constructor(
    private val apis: HomeAssistantApis,
    private val clientCertificateManager: ClientCertificateManager,
    private val fileManager: DataUriDownloadManager,
    private val ioDispatcher: CoroutineDispatcher,
) {
    @Inject
    constructor(
        apis: HomeAssistantApis,
        clientCertificateManager: ClientCertificateManager,
        fileManager: DataUriDownloadManager,
    ) : this(apis, clientCertificateManager, fileManager, Dispatchers.IO)

    suspend fun getCertificateStatus(): ClientCertificateManager.Status =
        clientCertificateManager.getCertificateStatus()

    suspend fun download(
        url: HttpUrl,
        contentDisposition: String,
        mimetype: String,
        authorization: String?,
    ): DownloadResult = withContext(ioDispatcher) {
        try {
            val client = apis.getDownloadClient()
            var target = url
            repeat(MAX_REQUESTS) {
                val request = Request.Builder().url(target).apply {
                    authorization?.let { header("Authorization", it) }
                }.build()
                when (val result = downloadOrRedirect(client, request, contentDisposition, mimetype, url.hashCode())) {
                    is Attempt.Saved -> {
                        return@withContext if (result.notified) DownloadResult.Forwarded else DownloadResult.Completed
                    }
                    is Attempt.Redirect -> {
                        val redirect = result.target
                        if (!url.hasSameOrigin(redirect) ||
                            redirect.username.isNotEmpty() ||
                            redirect.password.isNotEmpty()
                        ) {
                            throw DownloadRejected("redirect target is outside the allowed origin")
                        }
                        target = redirect
                    }
                }
            }
            throw DownloadRejected("too many redirects")
        } catch (e: DownloadRejected) {
            Timber.w("Client certificate download rejected: ${e.message}")
            DownloadResult.Error(commonR.string.downloads_failed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Network exceptions can contain the signed download URL.
            Timber.w("Client certificate download failed (${e.javaClass.simpleName})")
            DownloadResult.Error(commonR.string.downloads_failed)
        }
    }

    private suspend fun downloadOrRedirect(
        client: OkHttpClient,
        request: Request,
        contentDisposition: String,
        mimetype: String,
        notificationId: Int,
    ): Attempt = coroutineScope {
        val call = client.newCall(request)
        val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                if (response.isRedirect) {
                    val location = response.header("Location")?.let(request.url::resolve)
                        ?: throw DownloadRejected("missing or invalid redirect target")
                    return@coroutineScope Attempt.Redirect(location)
                }
                if (!response.isSuccessful || response.code == HttpURLConnection.HTTP_PARTIAL) {
                    throw DownloadRejected("HTTP status ${response.code}")
                }
                val mime = mimetype.ifBlank { response.body.contentType()?.toString() ?: DEFAULT_MIME_TYPE }
                val disposition = contentDisposition.ifBlank { response.header("Content-Disposition") }
                val filename = URLUtil.guessFileName(request.url.toString(), disposition, mime)
                val file = fileManager.writeDownload(filename, mime) { output ->
                    response.body.byteStream().copyTo(output)
                    ensureActive()
                }
                Attempt.Saved(fileManager.showDownloadNotification(notificationId, filename, mime, file))
            }
        } finally {
            cancelCall.cancel()
        }
    }

    private sealed interface Attempt {
        data class Saved(val notified: Boolean) : Attempt
        data class Redirect(val target: HttpUrl) : Attempt
    }

    // Rejection messages are controlled here and safe to log without the request URL.
    private class DownloadRejected(reason: String) : Exception(reason)

    private companion object {
        const val MAX_REQUESTS = 6
        const val DEFAULT_MIME_TYPE = "application/octet-stream"
    }
}

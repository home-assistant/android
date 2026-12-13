package io.homeassistant.companion.android.common.data.authentication

import androidx.annotation.VisibleForTesting
import io.homeassistant.companion.android.common.util.di.SuspendProvider
import io.homeassistant.companion.android.util.sensitive
import java.io.IOException
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

private val HTTP_REDIRECT_STATUS_CODES = 300..399
private const val HEADER_LOCATION = "Location"

/**
 * Probes a Home Assistant server URL without following redirects to detect whether a reverse
 * proxy (such as Authelia) is intercepting requests with an authentication redirect.
 */
class ProbeProxyAuthRedirectUseCase @VisibleForTesting internal constructor(
    private val okHttpClientProvider: SuspendProvider<OkHttpClient>,
    private val ioDispatcher: CoroutineDispatcher,
) {
    @Inject
    constructor(okHttpClientProvider: SuspendProvider<OkHttpClient>) : this(okHttpClientProvider, Dispatchers.IO)

    /**
     * Issues a non-redirecting GET request to [url] and returns the resolved `Location` target if
     * the server responds with an HTTP redirect, or `null` otherwise.
     *
     * Rejects redirects that downgrade an `https://` [url] to `http://`.
     */
    suspend operator fun invoke(url: String): String? = withContext(ioDispatcher) {
        val requestUrl = url.toHttpUrlOrNull() ?: return@withContext null
        try {
            val client = okHttpClientProvider()
                .newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            val request = Request.Builder()
                .url(requestUrl)
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (response.code !in HTTP_REDIRECT_STATUS_CODES) return@use null
                val location = response.header(HEADER_LOCATION) ?: return@use null
                val resolved = response.request.url.resolve(location) ?: return@use null

                if (requestUrl.isHttps && !resolved.isHttps) {
                    Timber.w("Ignoring https to http redirect from proxy probe for ${sensitive(url)}")
                    return@use null
                }
                Timber.d("Proxy auth redirect detected for ${sensitive(url)}")
                resolved.toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Timber.w(e, "Failed to probe proxy auth redirect for ${sensitive(url)}")
            null
        }
    }
}

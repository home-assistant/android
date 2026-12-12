package io.homeassistant.companion.android.common.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.webkit.CookieManager
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.BuildConfig
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.di.OkHttpConfigurator
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Provides shared HTTP infrastructure for communicating with Home Assistant servers.
 *
 * This class is a singleton to ensure a single [OkHttpClient] and [Retrofit] instance
 * are shared across the app. This enables proper connection pooling, reduces memory usage,
 * and ensures consistent configuration (timeouts, interceptors, TLS) for all API calls.
 */
@Singleton
class HomeAssistantApis @Inject constructor(
    private val tlsHelper: TLSHelper,
    @ApplicationContext private val appContext: Context,
    private val configurators: Set<@JvmSuppressWildcards OkHttpConfigurator>,
) {
    companion object {
        private const val LOCAL_HOST = "http://localhost/"
        const val USER_AGENT = "User-Agent"
        private val ANDROID_DETAILS = "Android ${Build.VERSION.RELEASE}; ${Build.MODEL}"
        val USER_AGENT_STRING = "Home Assistant/${BuildConfig.VERSION_NAME} ($ANDROID_DETAILS)"

        private const val CALL_TIMEOUT = 30L
        private const val READ_TIMEOUT = 30L
    }

    private val okHttpMutex = Mutex()
    private val retrofitMutex = Mutex()

    @Volatile
    private var okHttpClient: OkHttpClient? = null

    @Volatile
    private var retrofit: Retrofit? = null

    suspend fun getOkHttpClient(): OkHttpClient {
        return okHttpClient ?: okHttpMutex.withLock {
            okHttpClient ?: configureOkHttpClient().build().also { okHttpClient = it }
        }
    }

    /**
     * Uses the same certificate validation and cookies as the API client. The caller must verify
     * each redirect before making another request with credentials.
     */
    suspend fun getDownloadClient(): OkHttpClient {
        val builder = getOkHttpClient().newBuilder()
            .callTimeout(0, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
        // BODY logging buffers the whole response and can expose credentials or file contents.
        builder.interceptors().removeAll { it is HttpLoggingInterceptor }
        // API calls may have opened a connection before the user selected their client certificate.
        // Use a fresh socket factory and TLS session cache so the download presents the current identity.
        tlsHelper.setupOkHttpClientSSLSocketFactory(builder)
        return builder.build()
    }

    suspend fun getRetrofit(): Retrofit {
        return retrofit ?: retrofitMutex.withLock {
            retrofit ?: Retrofit
                .Builder()
                .addConverterFactory(
                    kotlinJsonMapper.asConverterFactory(
                        "application/json; charset=UTF-8".toMediaType(),
                    ),
                )
                .client(getOkHttpClient())
                .baseUrl(LOCAL_HOST)
                .build().also { retrofit = it }
        }
    }

    private suspend fun configureOkHttpClient(): OkHttpClient.Builder = withContext(Dispatchers.Default) {
        val builder = OkHttpClient.Builder()
        if (BuildConfig.DEBUG) {
            builder.addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = HttpLoggingInterceptor.Level.BODY
                },
            )
        }
        builder.addNetworkInterceptor {
            it.proceed(
                it.request()
                    .newBuilder()
                    .header(USER_AGENT, USER_AGENT_STRING)
                    .build(),
            )
        }

        val isWear = appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)
        if (!isWear) {
            var cookieManager: CookieManager? = null
            try {
                cookieManager = CookieManager.getInstance()
            } catch (e: Exception) {
                // Noop
            }
            if (cookieManager != null) {
                builder.cookieJar(CookieJarCookieManagerShim())
            }
        }

        builder.callTimeout(CALL_TIMEOUT, TimeUnit.SECONDS)
        builder.readTimeout(READ_TIMEOUT, TimeUnit.SECONDS)

        tlsHelper.setupOkHttpClientSSLSocketFactory(builder)

        configurators.forEach {
            it(builder)
        }

        return@withContext builder
    }
}

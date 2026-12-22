package io.homeassistant.companion.android.common.data

import androidx.annotation.VisibleForTesting
import io.homeassistant.companion.android.common.data.keychain.ClientCertificateManager
import io.homeassistant.companion.android.common.util.FailFast
import java.io.IOException
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import timber.log.Timber

/**
 * Helper to configure an [OkHttpClient] for server-certificate validation (with a
 * user-installed CA fallback) and the client certificate for mutual TLS (mTLS).
 */
class TLSHelper @Inject constructor(private val clientCertificateManager: ClientCertificateManager) {

    /**
     * Configures [builder] to validate server certificates.
     *
     * It uses Android's default trust manager, which honors `network_security_config.xml` (system and
     * user CAs) and can rebuild an incomplete chain itself (see
     * https://github.com/home-assistant/android/issues/6810).
     *
     * Some ROMs (e.g. /e/OS, https://github.com/home-assistant/android/issues/5565) don't honor
     * user-installed CAs through that default path even though their browser and WebView do. To cover
     * them, the handshake also falls back to a trust manager holding only the user-installed CAs
     * whenever the default rejects a certificate (see [withUserInstalledCaFallback]). This relies on
     * the app opting into user CAs via `<certificates src="user"/>` in `network_security_config.xml`.
     *
     * Runs on [Dispatchers.IO] because it may read keystores from disk, and awaits the mTLS client
     * certificate load (see [ClientCertificateManager.getClientCertProvider]) so it is available
     * before the first handshake.
     *
     * @param includeClientCertificate whether to present the mTLS client certificate. Set it to `false` for
     * a client that can connect to hosts other than the Home Assistant server, so the user's client
     * identity is never sent to them.
     */
    suspend fun setupOkHttpClientSSLSocketFactory(
        builder: OkHttpClient.Builder,
        includeClientCertificate: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        val platformTrustManager = defaultX509TrustManager() ?: run {
            FailFast.fail { "No default X509 trust manager available" }
            return@withContext
        }
        val handshakeTrustManager = withUserInstalledCaFallback(platformTrustManager)

        val sslContext = SSLContext.getInstance("TLS")
        val keyManagers = if (includeClientCertificate) arrayOf(getMTLSKeyManagerForOKHTTP()) else null
        sslContext.init(keyManagers, arrayOf(handshakeTrustManager), null)

        builder.sslSocketFactory(sslContext.socketFactory, platformTrustManager)
    }

    /**
     * Wraps [trustManager] so user-installed CAs are honored as a fallback (see
     * https://github.com/home-assistant/android/issues/5565).
     *
     * Returns [trustManager] unchanged when there is nothing to add:
     * - before Android N, where user-installed CAs are already trusted by default;
     * - when [trustManager] is not an [X509ExtendedTrustManager] (the composite needs the
     *   hostname-aware overloads); or
     * - when there are no user-installed CAs.
     */
    private fun withUserInstalledCaFallback(trustManager: X509TrustManager): X509TrustManager {
        val extended = trustManager as? X509ExtendedTrustManager ?: return trustManager
        val userCaTrustManager = userInstalledCaTrustManager() ?: return trustManager
        return CompositeX509ExtendedTrustManager(primary = extended, fallback = userCaTrustManager)
    }

    private fun defaultX509TrustManager(keyStore: KeyStore? = null): X509TrustManager? {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(keyStore)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    }

    /**
     * Builds a trust manager from the user-installed CAs (see [userInstalledCaKeyStore]), or `null`
     * when there are none or AndroidCAStore can't be read.
     */
    private fun userInstalledCaTrustManager(): X509ExtendedTrustManager? = try {
        val androidCaStore = loadKeyStore("AndroidCAStore")
        userInstalledCaKeyStore(androidCaStore)?.let { defaultX509TrustManager(it) as? X509ExtendedTrustManager }
    } catch (e: GeneralSecurityException) {
        Timber.w(e, "Could not read user-installed CAs, user-CA fallback disabled")
        null
    } catch (e: IOException) {
        Timber.w(e, "Could not read user-installed CAs, user-CA fallback disabled")
        null
    }

    @VisibleForTesting
    internal suspend fun getMTLSKeyManagerForOKHTTP(): X509ExtendedKeyManager {
        val clientCertProvider = clientCertificateManager.getClientCertProvider()
        return object : X509ExtendedKeyManager() {
            override fun getClientAliases(p0: String?, p1: Array<out Principal>?): Array<String> {
                return emptyArray()
            }

            override fun chooseClientAlias(p0: Array<out String>?, p1: Array<out Principal>?, p2: Socket?): String {
                return ""
            }

            override fun getServerAliases(p0: String?, p1: Array<out Principal>?): Array<String> {
                return emptyArray()
            }

            override fun chooseServerAlias(p0: String?, p1: Array<out Principal>?, p2: Socket?): String {
                return ""
            }

            override fun getCertificateChain(p0: String?): Array<X509Certificate>? {
                return clientCertProvider.certificate?.chain
            }

            override fun getPrivateKey(p0: String?): PrivateKey? {
                return clientCertProvider.certificate?.privateKey
            }
        }
    }
}

/**
 * Returns a new key store holding only the user-installed CA certificates of [caStore],
 * or `null` if there are none.
 */
@VisibleForTesting
internal fun userInstalledCaKeyStore(caStore: KeyStore): KeyStore? {
    val userCaStore = loadKeyStore()

    for (alias in caStore.aliases()) {
        if (alias.startsWith("user:")) {
            userCaStore.setCertificateEntry(alias, caStore.getCertificate(alias))
        }
    }
    return userCaStore.takeIf { it.size() > 0 }
}

/**
 * Returns a key store of the given [type] initialized with `load(null, null)`.
 */
@VisibleForTesting
internal fun loadKeyStore(type: String = KeyStore.getDefaultType()): KeyStore =
    KeyStore.getInstance(type).apply { load(null, null) }

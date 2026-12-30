package io.homeassistant.companion.android.util

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.security.KeyChain
import android.security.KeyChainAliasCallback
import android.webkit.ClientCertRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.VisibleForTesting
import io.homeassistant.companion.android.common.data.keychain.ClientCertProvider
import io.homeassistant.companion.android.common.data.keychain.ClientCertificate
import io.homeassistant.companion.android.common.data.keychain.KeyChainRepository
import java.lang.ref.WeakReference
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber

internal data class ClientCertEndpoint(val host: String, val port: Int) {
    constructor(request: ClientCertRequest) : this(
        request.host.removeSurrounding("[", "]").lowercase(Locale.ROOT),
        request.port,
    )
}

/**
 * WebView remembers client certificate selections per host and port across loads. Only track the
 * chain by weak reference so a retry can identify it without keeping old credentials alive.
 */
internal typealias ClientCertHistory = ConcurrentHashMap<ClientCertEndpoint, WeakReference<Array<X509Certificate>>>

@SuppressLint("MissingOnRenderProcessGone")
open class TLSWebViewClient internal constructor(
    private val keyChainRepository: KeyChainRepository,
    private val clientCertProvider: ClientCertProvider,
    private val clientCertHistory: ClientCertHistory,
) : WebViewClient() {
    var isTLSClientAuthNeeded = false
        @VisibleForTesting set

    private val requestedEndpoints = mutableSetOf<ClientCertEndpoint>()

    private fun getActivity(context: Context?): Activity? {
        if (context == null) {
            return null
        } else if (context is ContextWrapper) {
            return context as? Activity ?: getActivity(context.baseContext)
        }
        return null
    }

    override fun onReceivedClientCertRequest(view: WebView, request: ClientCertRequest) {
        Timber.d("onReceivedClientCertRequest invoked looking for cert in local storage or ask the user for it")
        // Let the WebViewClient know the endpoint requires TLS Client Auth
        isTLSClientAuthNeeded = true
        // A fresh challenge supersedes any previous selection, even if the user declines it.
        val endpoint = ClientCertEndpoint(request)
        requestedEndpoints += endpoint
        clientCertHistory.remove(endpoint)

        val activity = getActivity(view.context)
        if (activity == null) {
            request.ignore()
            return
        }

        val certificate = clientCertProvider.certificate
        if (certificate != null) {
            proceed(request, certificate)
        } else {
            // If no certificate is available, then the user must be prompted for one
            selectClientCert(activity, request)
        }
    }

    private fun selectClientCert(activity: Activity, request: ClientCertRequest) {
        // prompt the user for a key
        try {
            KeyChain.choosePrivateKeyAlias(
                activity,
                SafeKeyChainAliasCallback(keyChainRepository) { certificate ->
                    if (certificate == null) {
                        request.ignore()
                    } else {
                        proceed(request, certificate)
                    }
                },
                request.keyTypes,
                request.principals,
                request.host,
                request.port,
                null,
            )
        } catch (e: ActivityNotFoundException) {
            // some cut-down ROMs don't have a client TLS certificate chooser activity (com.android.keychain.CHOOSER)
            // cancel the request so the WebView proceeds without presenting a cert
            Timber.w(e, "Client certificate chooser activity not available, proceeding without cert")
            request.ignore()
        }
    }

    private fun proceed(request: ClientCertRequest, certificate: ClientCertificate) {
        val endpoint = ClientCertEndpoint(request)
        clientCertHistory[endpoint] = WeakReference(certificate.chain)
        request.proceed(certificate.privateKey, certificate.chain)
    }

    protected sealed interface ClientCertStatus {
        /** No chain was sent or all certificates passed the date checks. Only HTTP 400 maps to `TlsCertNotFound`. */
        data object Required : ClientCertStatus

        /** A certificate in the chain has expired or is not yet valid. Any HTTP error maps to `TlsCertExpired`. */
        data object Invalid : ClientCertStatus
    }

    /** Returns null if [url] has no matching client certificate request. */
    protected fun clientCertStatus(url: String?): ClientCertStatus? {
        val origin = url?.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        val endpoint = ClientCertEndpoint(origin.host, origin.port)
        val selection = clientCertHistory[endpoint]
        val chain = clientCertProvider.certificate?.chain
        return when {
            // WebView does not cache ignored requests. Only this client can report a missing certificate.
            selection == null -> ClientCertStatus.Required.takeIf { endpoint in requestedEndpoints }
            chain == null || selection.get() !== chain -> null
            else -> checkChainValidity(chain)
        }
    }

    private fun checkChainValidity(chain: Array<X509Certificate>): ClientCertStatus = try {
        chain.forEach { it.checkValidity() }
        ClientCertStatus.Required
    } catch (ex: CertificateException) {
        ClientCertStatus.Invalid
    }
}

/**
 * Addresses a potential memory leak with [KeyChain.choosePrivateKeyAlias].
 *
 * [KeyChain.choosePrivateKeyAlias] holds a strong reference to its callback even after
 * invocation. To prevent this callback from leaking its capturing context (e.g., a WebView),
 * this wrapper stores the actual result consumer ([onResult]) in a [WeakReference].
 *
 * If the consumer (e.g., WebView) is destroyed before the user selects a key,
 * the [WeakReference] will allow it to be garbage collected, and the result will not be
 * delivered to the (now-gone) consumer. The user's selection is still persisted through
 * [KeyChainRepository.select] within this callback's coroutine scope, ensuring the choice
 * survives even if the initial UI component is gone.
 */
private class SafeKeyChainAliasCallback(
    private val keyChainRepository: KeyChainRepository,
    onResult: (certificate: ClientCertificate?) -> Unit,
) : KeyChainAliasCallback {
    private val ioScope: CoroutineScope = CoroutineScope(Dispatchers.IO + Job())
    private val onResult = WeakReference(onResult)

    override fun alias(alias: String?) {
        if (alias != null) {
            ioScope.launch {
                val certificate = keyChainRepository.select(alias)
                onResult.get()?.invoke(certificate)
            }
        } else {
            onResult.get()?.invoke(null)
        }
    }
}

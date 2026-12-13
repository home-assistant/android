package io.homeassistant.companion.android.util

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.annotation.VisibleForTesting
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.keychain.ClientCertProvider
import io.homeassistant.companion.android.common.data.keychain.KeyChainRepository
import io.homeassistant.companion.android.frontend.error.FrontendConnectionError
import java.lang.ref.WeakReference
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber

@VisibleForTesting
internal const val HISTORY_CHANGED_LISTENER = "androidInternalHaHistoryChanged"

/**
 * Notifies once when a new document starts in any frame, then on every same-document history change
 * through the Navigation API.
 *
 * The listener is captured before page scripts run, so a page global with the same name cannot replace it.
 */
private val HISTORY_CHANGED_SCRIPT = """
    (() => {
      const listener = $HISTORY_CHANGED_LISTENER;
      const notify = () => listener.postMessage("");
      window.navigation?.addEventListener("currententrychange", notify);
      notify();
    })();
""".trimIndent()

/**
 * Data passed to [onUrlIntercepted] containing details of a WebView navigation request.
 */
data class WebViewNavigationRequest(
    val uri: Uri,
    val isTLSClientAuthNeeded: Boolean,
    val isForMainFrame: Boolean,
    val isRedirect: Boolean,
    val hasGesture: Boolean,
)

/**
 * Factory for creating [HAWebViewClient] instances dedicated to loading Home Assistant frontend.
 *
 * The created clients handle Home Assistant-specific concerns such as TLS client authentication,
 * error mapping to [FrontendConnectionError], and JavaScript injection into the WebView.
 */
class HAWebViewClientFactory @Inject constructor(private val keyChainRepository: KeyChainRepository) {
    /**
     * Creates a new [HAWebViewClient] with the specified configuration.
     *
     * @param currentUrlFlow StateFlow providing the current URL being loaded.
     *        Used to filter errors; URLs identified by [isTrackedAuthUrl] are also reported.
     * @param onFrontendError Callback when a WebView error is mapped to a [FrontendConnectionError].
     * @param onCrash Optional callback invoked after WebView crash recovery.
     * @param onUrlIntercepted Optional callback to intercept URL navigation.
     *        Receives details of the navigation request. Return `true` to prevent WebView from loading the URL.
     * @param isTrackedAuthUrl Optional callback to identify if a URL is part of an active proxy auth flow.
     * @param onPageFinished Optional callback when a page finishes loading, with the final URL
     *        (after any redirects have resolved).
     * @param onReceivedHttpAuthRequest Optional callback when the server requests HTTP Basic Auth.
     *        Receives the handler, host, the resource URL that triggered the request, and the realm.
     * @param onCanGoBackChanged Optional callback invoked when the WebView back/forward list changes,
     *        reporting whether the WebView can currently navigate back. Covers navigations inside
     *        iframes too, when the WebView supports it.
     * @param onSubresourceSslError Optional callback when an SSL error occurs on a resource other than
     *        the main URL being loaded. Receives the URL of the failing resource. The frontend itself
     *        is unaffected, so this is a notice rather than a connection error.
     * @param onPageStarted Optional callback when a main-frame load starts (including a reload of the
     *        same URL), with the URL being loaded.
     */
    suspend fun create(
        currentUrlFlow: StateFlow<String?>,
        onFrontendError: (FrontendConnectionError) -> Unit,
        onCrash: (() -> Unit)? = null,
        onUrlIntercepted: ((request: WebViewNavigationRequest) -> Boolean)? = null,
        isTrackedAuthUrl: ((url: String?) -> Boolean)? = null,
        onPageFinished: ((url: String?) -> Unit)? = null,
        onReceivedHttpAuthRequest: (
            (
                handler: HttpAuthHandler,
                host: String,
                resource: String,
                realm: String,
            ) -> Unit
        )? = null,
        onCanGoBackChanged: ((canGoBack: Boolean) -> Unit)? = null,
        onSubresourceSslError: ((url: String?) -> Unit)? = null,
        onPageStarted: ((url: String?) -> Unit)? = null,
    ): HAWebViewClient {
        return HAWebViewClient(
            keyChainRepository = keyChainRepository,
            clientCertProvider = keyChainRepository.getClientCertProvider(),
            currentUrlFlow = currentUrlFlow,
            onFrontendError = onFrontendError,
            onCrash = onCrash,
            onUrlIntercepted = onUrlIntercepted,
            isTrackedAuthUrl = isTrackedAuthUrl,
            onPageFinished = onPageFinished,
            onPageStarted = onPageStarted,
            onReceivedHttpAuthRequest = onReceivedHttpAuthRequest,
            onCanGoBackChanged = onCanGoBackChanged,
            onSubresourceSslError = onSubresourceSslError,
        )
    }
}

/**
 * WebViewClient dedicated to loading Home Assistant frontend.
 *
 * Handles error mapping to [FrontendConnectionError], TLS client authentication, and crash recovery.
 * Use [HAWebViewClientFactory] to create instances.
 */
class HAWebViewClient internal constructor(
    keyChainRepository: KeyChainRepository,
    clientCertProvider: ClientCertProvider,
    private val currentUrlFlow: StateFlow<String?>,
    private val onFrontendError: (FrontendConnectionError) -> Unit,
    private val onCrash: (() -> Unit)?,
    private val onUrlIntercepted: ((request: WebViewNavigationRequest) -> Boolean)?,
    private val isTrackedAuthUrl: ((url: String?) -> Boolean)? = null,
    private val onPageFinished: ((url: String?) -> Unit)?,
    private val onPageStarted: ((url: String?) -> Unit)? = null,
    private val onReceivedHttpAuthRequest: (
        (handler: HttpAuthHandler, host: String, resource: String, realm: String) -> Unit
    )?,
    private val onCanGoBackChanged: ((canGoBack: Boolean) -> Unit)? = null,
    private val onSubresourceSslError: ((url: String?) -> Unit)? = null,
) : TLSWebViewClient(keyChainRepository, clientCertProvider) {

    /** Last resource URL loaded by the WebView, used to identify the resource requesting auth. */
    private var lastResourceUrl: String? = null

    /** Reports the history changes of a WebView through `onCanGoBackChanged`, `null` without that callback. */
    val historyObserver: WebViewHistoryObserver? = onCanGoBackChanged?.let(::WebViewHistoryObserver)

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        onPageStarted?.invoke(url)
    }

    override fun onLoadResource(view: WebView?, url: String?) {
        super.onLoadResource(view, url)
        lastResourceUrl = url
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        onPageFinished?.invoke(url)
    }

    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
        super.doUpdateVisitedHistory(view, url, isReload)
        view?.let { onCanGoBackChanged?.invoke(it.canGoBack()) }
    }

    override fun onReceivedHttpAuthRequest(view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?) {
        val lastResourceUrl = lastResourceUrl
        if (handler != null &&
            host != null &&
            realm != null &&
            onReceivedHttpAuthRequest != null &&
            lastResourceUrl != null
        ) {
            onReceivedHttpAuthRequest.invoke(handler, host, lastResourceUrl, realm)
        } else {
            super.onReceivedHttpAuthRequest(view, handler, host, realm)
        }
    }

    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
        super.onReceivedError(view, request, error)

        val requestUrlString = request?.url?.toString()
        val isMainFrame = request?.isForMainFrame ?: true
        val isMatchingUrl =
            requestUrlString == currentUrlFlow.value || isTrackedAuthUrl?.invoke(requestUrlString) == true
        if (!isMainFrame || !isMatchingUrl) return

        val errorDetails = formatErrorDetails(
            view?.context,
            error?.errorCode,
            error?.description?.toString(),
        )
        Timber.e("onReceivedError: $errorDetails")

        val frontendConnectionError = when (error?.errorCode) {
            ERROR_FAILED_SSL_HANDSHAKE -> FrontendConnectionError.SslError(
                message = commonR.string.webview_error_FAILED_SSL_HANDSHAKE,
                errorDetails = errorDetails,
                rawErrorType = WebResourceError::class.toString(),
            )

            ERROR_AUTHENTICATION -> FrontendConnectionError.AuthRevoked(
                message = commonR.string.webview_error_AUTHENTICATION,
                errorDetails = errorDetails,
                rawErrorType = WebResourceError::class.toString(),
            )

            ERROR_PROXY_AUTHENTICATION -> FrontendConnectionError.AuthRevoked(
                message = commonR.string.webview_error_PROXY_AUTHENTICATION,
                errorDetails = errorDetails,
                rawErrorType = WebResourceError::class.toString(),
            )

            ERROR_UNSUPPORTED_AUTH_SCHEME -> FrontendConnectionError.AuthRevoked(
                message = commonR.string.webview_error_AUTH_SCHEME,
                errorDetails = errorDetails,
                rawErrorType = WebResourceError::class.toString(),
            )

            ERROR_HOST_LOOKUP -> FrontendConnectionError.Unreachable(
                message = commonR.string.webview_error_HOST_LOOKUP,
                errorDetails = errorDetails,
                rawErrorType = WebResourceError::class.toString(),
            )

            ERROR_TIMEOUT -> FrontendConnectionError.Timeout(
                errorDetails = errorDetails,
                rawErrorType = WebResourceError::class.toString(),
            )

            ERROR_CONNECT -> FrontendConnectionError.Unreachable(
                message = commonR.string.webview_error_CONNECT,
                errorDetails = errorDetails,
                rawErrorType = WebResourceError::class.toString(),
            )

            else -> FrontendConnectionError.Unknown(
                errorDetails = errorDetails,
                rawErrorType = WebResourceError::class.toString(),
            )
        }
        onFrontendError(frontendConnectionError)
    }

    override fun onReceivedHttpError(
        view: WebView?,
        request: WebResourceRequest?,
        errorResponse: WebResourceResponse?,
    ) {
        super.onReceivedHttpError(view, request, errorResponse)

        val requestUrlString = request?.url?.toString()
        val isMainFrame = request?.isForMainFrame ?: true
        val isMatchingUrl =
            requestUrlString == currentUrlFlow.value || isTrackedAuthUrl?.invoke(requestUrlString) == true
        if (!isMainFrame || !isMatchingUrl) return

        val errorDetails = formatErrorDetails(
            view?.context,
            errorResponse?.statusCode,
            errorResponse?.reasonPhrase,
        )
        Timber.e("onReceivedHttpError: $errorDetails")

        val frontendConnectionError = when {
            isTLSClientAuthNeeded && !isCertificateChainValid -> FrontendConnectionError.TlsCertExpired(
                errorDetails = errorDetails,
                rawErrorType = WebResourceResponse::class.toString(),
            )

            isTLSClientAuthNeeded && errorResponse?.statusCode == 400 -> FrontendConnectionError.TlsCertNotFound(
                errorDetails = errorDetails,
                rawErrorType = WebResourceResponse::class.toString(),
            )

            else -> FrontendConnectionError.Unknown(
                errorDetails = errorDetails,
                rawErrorType = WebResourceResponse::class.toString(),
            )
        }
        onFrontendError(frontendConnectionError)
    }

    override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
        super.onReceivedSslError(view, handler, error)

        val resourceUrl: String? = error?.url
        val isMatchingUrl = resourceUrl == currentUrlFlow.value || isTrackedAuthUrl?.invoke(resourceUrl) == true
        if (error != null && !isMatchingUrl) {
            Timber.w("Ignoring SSL error on subresource ${sensitive(resourceUrl.orEmpty())}: $error")
            onSubresourceSslError?.invoke(resourceUrl)
            return
        }

        Timber.e("onReceivedSslError: $error")

        val messageRes = when (error?.primaryError) {
            SslError.SSL_DATE_INVALID -> commonR.string.webview_error_SSL_DATE_INVALID
            SslError.SSL_EXPIRED -> commonR.string.webview_error_SSL_EXPIRED
            SslError.SSL_IDMISMATCH -> commonR.string.webview_error_SSL_IDMISMATCH
            SslError.SSL_INVALID -> commonR.string.webview_error_SSL_INVALID
            SslError.SSL_NOTYETVALID -> commonR.string.webview_error_SSL_NOTYETVALID
            SslError.SSL_UNTRUSTED -> commonR.string.webview_error_SSL_UNTRUSTED
            else -> commonR.string.error_ssl
        }
        onFrontendError(
            FrontendConnectionError.SslError(
                message = messageRes,
                errorDetails = error.toString(),
                rawErrorType = SslError::class.toString(),
            ),
        )
    }

    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
        Timber.e("onRenderProcessGone: webView crashed")
        onCrash?.invoke()
        return true
    }

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        if (request == null) return false
        val navRequest = WebViewNavigationRequest(
            uri = request.url,
            isTLSClientAuthNeeded = isTLSClientAuthNeeded,
            isForMainFrame = request.isForMainFrame,
            isRedirect = request.isRedirect,
            hasGesture = request.hasGesture(),
        )
        return onUrlIntercepted?.invoke(navRequest) ?: false
    }

    private fun formatErrorDetails(context: Context?, code: Int?, description: String?): String {
        return context?.getString(
            commonR.string.connection_error_more_details_description_content,
            code.toString(),
            description?.takeIf { it.isNotEmpty() }
                ?: context.getString(commonR.string.no_description),
        ) ?: ""
    }
}

/**
 * Reports whether a WebView can navigate back when its back/forward list changes, including the changes
 * inside iframes.
 */
class WebViewHistoryObserver internal constructor(private val onCanGoBackChanged: (canGoBack: Boolean) -> Unit) {

    /**
     * Weak reference to the WebView already observed. This observer outlives the WebViews recreated by the
     * screen, so a new WebView is detected and observed as well.
     */
    private var observedWebView: WeakReference<WebView>? = null

    /**
     * Starts reporting the history changes of [webView]. Does nothing when [webView] is already observed.
     */
    fun observe(webView: WebView) {
        if (observedWebView?.get() === webView) return
        observedWebView = WeakReference(webView)
        webView.registerHistoryChangesListener()
    }

    /**
     * Reports [WebView.canGoBack] through [onCanGoBackChanged] when the history entry of any frame changes.
     *
     * `doUpdateVisitedHistory` only fires for the main frame, so a script injected in every frame posts an
     * empty message whenever the frame's history entry changes, triggering a new read of [WebView.canGoBack].
     * The script only runs in frames that begin loading afterward.
     */
    @SuppressLint("RequiresFeature")
    private fun WebView.registerHistoryChangesListener() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        ) {
            // Frames (e.g. iframe panels) can be on any origin. The message carries no data and
            // because of that are safe to accept from all origins.
            val allowedOriginRules = setOf("*")
            WebViewCompat.addWebMessageListener(this, HISTORY_CHANGED_LISTENER, allowedOriginRules) {
                    webView,
                    _,
                    _,
                    _,
                    _,
                ->
                onCanGoBackChanged(webView.canGoBack())
            }
            WebViewCompat.addDocumentStartJavaScript(this, HISTORY_CHANGED_SCRIPT, allowedOriginRules)
        } else {
            Timber.w("History changes not observable, back navigation inside iframes may be skipped")
        }
    }
}

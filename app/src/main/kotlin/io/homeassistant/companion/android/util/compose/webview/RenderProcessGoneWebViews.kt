package io.homeassistant.companion.android.util.compose.webview

import android.webkit.WebView
import java.util.Collections
import java.util.WeakHashMap

/**
 * Keeps track of the [WebView]s whose renderer process is gone.
 *
 * Once [android.webkit.WebViewClient.onRenderProcessGone] returns `true`, the only call allowed on that
 * [WebView] instance is [WebView.destroy]. Any other call (`loadUrl`, `stopLoading`, `onPause`,
 * `removeJavascriptInterface`, ...) is undefined behavior and can bring the whole app down with a native
 * crash in the WebView library. Code that may still hold such an instance checks [isGone] before touching it.
 *
 * Entries are weakly referenced so a destroyed WebView does not leak through this registry.
 */
internal object RenderProcessGoneWebViews {
    private val goneWebViews: MutableSet<WebView> = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap()),
    )

    /** Records that the renderer process of [webView] is gone; only [WebView.destroy] may be called on it from now on. */
    fun markGone(webView: WebView) {
        goneWebViews.add(webView)
    }

    /** Returns `true` if the renderer process of [webView] is gone and the instance must not be used anymore. */
    fun isGone(webView: WebView): Boolean = webView in goneWebViews
}

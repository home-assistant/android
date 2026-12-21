package io.homeassistant.companion.android.frontend

import android.webkit.WebView

/**
 * WebView settings that must be applied before a page loads and need a [WebView.reload] to reach
 * an already loaded page. A setting added here gets both behaviors from the frontend screen.
 */
internal data class FrontendWebViewSettings(val autoPlayVideo: Boolean)

/**
 * Applies [settings] to this WebView.
 *
 * @return true when a value changed, meaning a loaded page needs a reload to pick it up
 */
internal fun WebView.applyFrontendSettings(settings: FrontendWebViewSettings): Boolean {
    val mediaPlaybackRequiresUserGesture = !settings.autoPlayVideo
    if (this.settings.mediaPlaybackRequiresUserGesture == mediaPlaybackRequiresUserGesture) return false
    this.settings.mediaPlaybackRequiresUserGesture = mediaPlaybackRequiresUserGesture
    return true
}

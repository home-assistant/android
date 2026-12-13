package io.homeassistant.companion.android.util

import android.webkit.CookieManager
import androidx.annotation.VisibleForTesting
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Injectable helper that flushes [CookieManager] state to disk on an IO thread.
 */
@Singleton
open class WebViewCookieFlusher @VisibleForTesting internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
) {
    @Inject
    constructor() : this(Dispatchers.IO)

    /**
     * Synchronizes cookies kept in [CookieManager] to persistent storage.
     */
    open suspend fun flush() = withContext(ioDispatcher) {
        try {
            CookieManager.getInstance()?.flush()
        } catch (e: RuntimeException) {
            Timber.w(e, "Unable to flush CookieManager")
        }
    }
}

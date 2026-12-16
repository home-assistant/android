package io.homeassistant.companion.android

import android.content.Context
import io.sentry.SentryOptions
import io.sentry.SentryOptions.BeforeSendCallback
import io.sentry.android.core.SentryAndroid
import io.sentry.protocol.User
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.jvm.isAccessible
import timber.log.Timber

fun initCrashReporting(context: Context, enabled: Boolean) {
    // Don't init on debug builds or when disabled
    if (!shouldEnableCrashHandling(enabled)) {
        Timber.i("Sentry crash reporting disabled")
        return
    }

    SentryAndroid.init(context) { options ->
        options.isEnableAutoSessionTracking = true

        // We are using Sentry Android core library that doesn't come with the support for NDK.
        options.isEnableNdk = false

        val ignoredEvents = arrayOf(
            ConnectException::class.java,
            SocketTimeoutException::class.java,
            SSLException::class.java,
            SSLHandshakeException::class.java,
            SSLPeerUnverifiedException::class.java,
            SSLProtocolException::class.java,
            UnknownHostException::class.java,
        )

        options.ignoredExceptionsForType.addAll(ignoredEvents)

        options.beforeSend = BeforeSendCallback { event, _ ->
            if (event.user != null) {
                event.user = User().apply {
                    // The only information we want to keep about the user is their ID
                    id = event.user?.id
                }
            }
            event
        }
        options.logObjectDetails()
    }
}

/**
 * This extension is a simple helper that logs all the properties of a given object.
 * In the context of Sentry it is useful to have a better visibility of the options set.
 *
 * We should avoid running this in production since it uses reflection and it is expensive.
 *
 * Currently:
 *
 * anrEnabled: true
 * anrProfilingSampleRate: null
 * anrReportInDebug: false
 * anrTimeoutIntervalMillis: 5000
 * attachAnrThreadDump: false
 * attachRawTombstone: false
 * attachScreenshot: false
 * attachViewHierarchy: false
 * beforeScreenshotCaptureCallback: null
 * beforeViewHierarchyCaptureCallback: null
 * collectAdditionalContext: true
 * collectExternalStorageContext: false
 * debugImagesLoader: io.sentry.android.core.NoOpDebugImagesLoader@a6986d9
 * deviceInfoUtil: null
 * enableActivityLifecycleBreadcrumbs: true
 * enableActivityLifecycleTracingAutoFinish: true
 * enableAnrFingerprinting: true
 * enableAppComponentBreadcrumbs: true
 * enableAppLifecycleBreadcrumbs: true
 * enableAutoActivityLifecycleTracing: true
 * enableAutoTraceIdGeneration: true
 * enableFramesTracking: true
 * enableNdk: false
 * enableNdkAppHangTracking: false
 * enableNetworkEventBreadcrumbs: true
 * enablePerformanceV2: true
 * enableRootCheck: true
 * enableScopeSync: true
 * enableStandaloneAppStartTracing: false
 * enableSystemEventBreadcrumbs: true
 * enableSystemEventBreadcrumbsExtras: false
 * enableTombstone: false
 * frameMetricsCollector: io.sentry.android.core.internal.util.SentryFrameMetricsCollector@417f026
 * memoryLimiterEnabled: false
 * nativeSdkName: null
 * ndkAppHangTimeoutIntervalMillis: 5000
 * ndkHandlerStrategy: SENTRY_HANDLER_STRATEGY_DEFAULT
 * reportHistoricalAnrs: false
 * reportHistoricalMemoryLimiterExits: false
 * reportHistoricalTombstones: false
 * screenshot: io.sentry.android.core.SentryScreenshotOptions@cc10467
 * startupCrashDurationThresholdMillis: 2000
 * startupCrashFlushTimeoutMillis: 5000
 * tombstoneMergeTimeThresholdMillis: 5000
 * webViewTracing: io.sentry.android.core.SentryWebViewTracingOptions@2a9b23d
 */
private fun SentryOptions.logObjectDetails() {
    if (!BuildConfig.DEBUG) return
    val kClass = this::class
    val objectDetail = buildString {
        appendLine("Class: ${kClass.simpleName}")
        kClass.declaredMemberProperties.forEach { property ->
            property.isAccessible = true // Make private properties accessible
            val value = property.getter.call(this@logObjectDetails)
            appendLine("${property.name}: $value")
        }
    }
    Timber.i("Current value of options: $objectDetail")
}

private fun shouldEnableCrashHandling(enabled: Boolean) = !BuildConfig.DEBUG && enabled

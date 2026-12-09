package io.homeassistant.companion.android.util.compose.webview

import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.util.FailFast
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class HAWebViewTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val webView = mockk<WebView>(relaxed = true)
    private val manager = mockk<WebViewTimersManager>(relaxed = true)

    @After
    fun tearDown() {
        unmockkAll()
    }

    // region Debugging toggle

    @Test
    fun `Given debugging enabled when the WebView is created then contents debugging is enabled first`() {
        mockkStatic(WebView::class)
        every { WebView.setWebContentsDebuggingEnabled(any()) } just runs
        var failure: Throwable? = null

        composeTestRule.setContent {
            HAWebView(onWebViewCreationFailed = { failure = it }, debuggingEnabled = true)
        }
        composeTestRule.waitForIdle()

        assertNull(failure)
        verify { WebView.setWebContentsDebuggingEnabled(true) }
    }

    @Test
    fun `Given debugging unknown when the WebView is created then contents debugging is never disabled`() {
        mockkStatic(WebView::class)
        every { WebView.setWebContentsDebuggingEnabled(any()) } just runs

        composeTestRule.setContent {
            HAWebView(onWebViewCreationFailed = {}, debuggingEnabled = null)
        }
        composeTestRule.waitForIdle()

        verify(exactly = 0) { WebView.setWebContentsDebuggingEnabled(false) }
    }

    @Test
    fun `Given the WebView provider fails to start when the WebView is created then the failure is reported`() {
        // Chromium refuses to start when another process of the app still holds the data-directory lock
        mockkStatic(WebView::class)
        every { WebView.setWebContentsDebuggingEnabled(any()) } throws RuntimeException("lock owner unknown")
        var failure: Throwable? = null

        composeTestRule.setContent {
            HAWebView(onWebViewCreationFailed = { failure = it }, debuggingEnabled = true)
        }
        composeTestRule.waitForIdle()

        assertEquals("lock owner unknown", failure?.message)
    }

    // endregion

    // region Release

    @Test
    fun `Given a WebView whose renderer is gone when it leaves composition then it is destroyed`() {
        val showWebView = mutableStateOf(true)
        var createdWebView: WebView? = null
        composeTestRule.setContent {
            val show by showWebView
            if (show) {
                HAWebView(
                    onWebViewCreationFailed = {},
                    debuggingEnabled = null,
                    factory = { WebView(composeTestRule.activity).also { createdWebView = it } },
                )
            }
        }
        val webView = composeTestRule.runOnIdle { checkNotNull(createdWebView) }
        RenderProcessGoneWebViews.markGone(webView)

        showWebView.value = false
        composeTestRule.waitForIdle()

        assertTrue(shadowOf(webView).wasDestroyCalled())
    }

    @Test
    fun `Given a WebView whose renderer is alive when it leaves composition then it is not destroyed`() {
        val showWebView = mutableStateOf(true)
        var createdWebView: WebView? = null
        composeTestRule.setContent {
            val show by showWebView
            if (show) {
                HAWebView(
                    onWebViewCreationFailed = {},
                    debuggingEnabled = null,
                    factory = { WebView(composeTestRule.activity).also { createdWebView = it } },
                )
            }
        }
        val webView = composeTestRule.runOnIdle { checkNotNull(createdWebView) }

        showWebView.value = false
        composeTestRule.waitForIdle()

        assertFalse(shadowOf(webView).wasDestroyCalled())
    }

    // endregion

    // region WebViewTimersManager

    @Test
    fun `Given no started WebView when a WebView starts then timers resume`() {
        val timersManager = WebViewTimersManager()

        timersManager.onWebViewStarted(webView)

        verify(exactly = 1) { webView.resumeTimers() }
        verify(exactly = 0) { webView.pauseTimers() }
    }

    @Test
    fun `Given a started WebView when a second WebView starts then timers are not resumed again`() {
        val timersManager = WebViewTimersManager()
        val otherWebView = mockk<WebView>(relaxed = true)
        timersManager.onWebViewStarted(webView)

        timersManager.onWebViewStarted(otherWebView)

        verify(exactly = 0) { otherWebView.resumeTimers() }
    }

    @Test
    fun `Given a started WebView when it stops then timers pause`() {
        val timersManager = WebViewTimersManager()
        timersManager.onWebViewStarted(webView)

        timersManager.onWebViewStopped(webView)

        verify(exactly = 1) { webView.pauseTimers() }
    }

    @Test
    fun `Given two started WebViews when only one stops then timers are not paused`() {
        val timersManager = WebViewTimersManager()
        val otherWebView = mockk<WebView>(relaxed = true)
        timersManager.onWebViewStarted(webView)
        timersManager.onWebViewStarted(otherWebView)

        timersManager.onWebViewStopped(webView)

        verify(exactly = 0) { webView.pauseTimers() }
        verify(exactly = 0) { otherWebView.pauseTimers() }
    }

    @Test
    fun `Given a screen transition where the new WebView starts before the old one stops then timers are never paused`() {
        val timersManager = WebViewTimersManager()
        val newWebView = mockk<WebView>(relaxed = true)
        timersManager.onWebViewStarted(webView)

        // Android starts the new activity before stopping the old one (B.onStart before A.onStop).
        timersManager.onWebViewStarted(newWebView)
        timersManager.onWebViewStopped(webView)

        verify(exactly = 0) { webView.pauseTimers() }
        verify(exactly = 0) { newWebView.pauseTimers() }
    }

    @Test
    fun `Given a started WebView whose renderer is gone when it stops then the WebView is not used`() {
        val timersManager = WebViewTimersManager()
        timersManager.onWebViewStarted(webView)
        RenderProcessGoneWebViews.markGone(webView)

        timersManager.onWebViewStopped(webView)

        verify(exactly = 0) { webView.pauseTimers() }
    }

    @Test
    fun `Given a WebView whose renderer is gone stopped when a new WebView starts then timers resume`() {
        val timersManager = WebViewTimersManager()
        val newWebView = mockk<WebView>(relaxed = true)
        timersManager.onWebViewStarted(webView)
        RenderProcessGoneWebViews.markGone(webView)
        timersManager.onWebViewStopped(webView)

        timersManager.onWebViewStarted(newWebView)

        verify(exactly = 1) { newWebView.resumeTimers() }
    }

    @Test
    fun `Given all WebViews stopped when a WebView starts again then timers resume again`() {
        val timersManager = WebViewTimersManager()
        timersManager.onWebViewStarted(webView)
        timersManager.onWebViewStopped(webView)

        timersManager.onWebViewStarted(webView)

        verify(exactly = 2) { webView.resumeTimers() }
    }

    @Test
    fun `Given no started WebView when a WebView stops then it fails fast without pausing timers`() {
        val timersManager = WebViewTimersManager()
        var failFastTriggered = false
        FailFast.setHandler { _, _ -> failFastTriggered = true }

        timersManager.onWebViewStopped(webView)

        assertTrue(failFastTriggered)
        verify(exactly = 0) { webView.pauseTimers() }
    }

    // endregion

    // region WebViewLifecycleEffect

    @Test
    fun `Given webview when host activity starts and stops then it resumes and pauses with the timers`() {
        composeTestRule.setContent {
            WebViewLifecycleEffect(webView = webView, manager = manager)
        }
        composeTestRule.waitForIdle()
        verifyOrder {
            manager.onWebViewStarted(webView)
            webView.onResume()
        }

        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        verifyOrder {
            webView.onPause()
            manager.onWebViewStopped(webView)
        }

        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        verify(exactly = 2) { manager.onWebViewStarted(webView) }
        verify(exactly = 2) { webView.onResume() }
    }

    @Test
    fun `Given webview when effect leaves composition then it pauses and unregisters from the timers`() {
        val showEffect = mutableStateOf(true)
        composeTestRule.setContent {
            val show by showEffect
            if (show) {
                WebViewLifecycleEffect(webView = webView, manager = manager)
            }
        }
        composeTestRule.waitForIdle()
        verify(exactly = 1) { manager.onWebViewStarted(webView) }

        showEffect.value = false
        composeTestRule.waitForIdle()
        verifyOrder {
            webView.onPause()
            manager.onWebViewStopped(webView)
        }
    }

    @Test
    fun `Given webview whose renderer is gone when host activity stops then it is not paused but unregisters from the timers`() {
        composeTestRule.setContent {
            WebViewLifecycleEffect(webView = webView, manager = manager)
        }
        composeTestRule.waitForIdle()
        RenderProcessGoneWebViews.markGone(webView)

        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)

        verify(exactly = 0) { webView.onPause() }
        verify(exactly = 1) { manager.onWebViewStopped(webView) }
    }

    @Test
    fun `Given webview whose renderer is gone when effect leaves composition then it is not paused`() {
        val showEffect = mutableStateOf(true)
        composeTestRule.setContent {
            val show by showEffect
            if (show) {
                WebViewLifecycleEffect(webView = webView, manager = manager)
            }
        }
        composeTestRule.waitForIdle()
        RenderProcessGoneWebViews.markGone(webView)

        showEffect.value = false
        composeTestRule.waitForIdle()

        verify(exactly = 0) { webView.onPause() }
        verify(exactly = 1) { manager.onWebViewStopped(webView) }
    }

    @Test
    fun `Given null webview when host starts then nothing is notified`() {
        composeTestRule.setContent {
            WebViewLifecycleEffect(webView = null, manager = manager)
        }
        composeTestRule.waitForIdle()

        verify(exactly = 0) { manager.onWebViewStarted(any()) }
    }

    // endregion
}

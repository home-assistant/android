package io.homeassistant.companion.android.frontend

import android.os.SystemClock
import android.util.DisplayMetrics
import android.webkit.ValueCallback
import android.webkit.WebView
import io.homeassistant.companion.android.frontend.WebViewAction.ApplySafeAreaInsets.Companion.SafeAreaInsets
import io.homeassistant.companion.android.frontend.externalbus.incoming.HapticType
import io.homeassistant.companion.android.frontend.haptic.HapticFeedbackPerformer
import io.homeassistant.companion.android.util.compose.webview.BLANK_URL
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

private const val TEST_URL = "https://example.com/manifest.json"

/** [TEST_URL] as the JSON-encoded value evaluateJavascript reports for the completion variable. */
private const val TEST_URL_JSON = "\"$TEST_URL\""

@OptIn(EvaluateJavascriptUsage::class)
class WebViewActionTest {

    private val webView: WebView = mockk(relaxed = true)

    @Nested
    inner class Forward {

        @Test
        fun `Given canGoForward is true when run then goForward is called and result completes`() = runTest {
            every { webView.canGoForward() } returns true
            val action = WebViewAction.Forward()

            action.run(webView)

            verify { webView.goForward() }
            assertTrue(action.result.isCompleted)
        }

        @Test
        fun `Given canGoForward is false when run then goForward is not called but result completes`() = runTest {
            every { webView.canGoForward() } returns false
            val action = WebViewAction.Forward()

            action.run(webView)

            verify(exactly = 0) { webView.goForward() }
            assertTrue(action.result.isCompleted)
        }
    }

    @Nested
    inner class Reload {

        @Test
        fun `Given Reload when run then reload is called and result completes`() = runTest {
            val action = WebViewAction.Reload()

            action.run(webView)

            verify { webView.reload() }
            assertTrue(action.result.isCompleted)
        }
    }

    @Nested
    inner class Haptic {

        @BeforeEach
        fun setup() {
            mockkObject(HapticFeedbackPerformer)
            every { HapticFeedbackPerformer.perform(any(), any()) } just Runs
        }

        @AfterEach
        fun tearDown() {
            unmockkObject(HapticFeedbackPerformer)
        }

        @Test
        fun `Given Haptic when run then HapticFeedbackPerformer is invoked with the type and result completes`() = runTest {
            val action = WebViewAction.Haptic(HapticType.Success)

            action.run(webView)

            verify { HapticFeedbackPerformer.perform(webView, HapticType.Success) }
            assertTrue(action.result.isCompleted)
        }
    }

    @Nested
    inner class ClearHistory {

        @Test
        fun `Given ClearHistory when run then clearHistory is called and result completes`() = runTest {
            val action = WebViewAction.ClearHistory()

            action.run(webView)

            verify { webView.clearHistory() }
            assertTrue(action.result.isCompleted)
        }
    }

    @Nested
    inner class NavigateToDefaultPanelViaSidebar {

        @Suppress("DEPRECATION")
        @Test
        fun `Given NavigateToDefaultPanelViaSidebar when run then evaluateJavascript is called and result completes`() = runTest {
            val callbackSlot = slot<ValueCallback<String>>()
            every { webView.evaluateJavascript(any(), capture(callbackSlot)) } just Runs
            val action = WebViewAction.NavigateToDefaultPanelViaSidebar()

            action.run(webView)

            verify {
                webView.evaluateJavascript(
                    match { it.contains("defaultPanel") && it.contains("ha-sidebar") },
                    any(),
                )
            }
            callbackSlot.captured.onReceiveValue(null)
            assertTrue(action.result.isCompleted)
        }
    }

    @Nested
    inner class EvaluateScript {

        @Test
        fun `Given EvaluateScript when run then evaluateJavascript is called and result completes with callback value`() = runTest {
            val callbackSlot = slot<ValueCallback<String>>()
            every { webView.evaluateJavascript(any(), capture(callbackSlot)) } just Runs
            val action = WebViewAction.EvaluateScript(script = "doThing()")

            action.run(webView)

            verify { webView.evaluateJavascript("doThing()", any()) }
            // Simulate the WebView invoking the callback with a result
            callbackSlot.captured.onReceiveValue("\"ok\"")
            assertTrue(action.result.isCompleted)
            assertEquals("\"ok\"", action.await())
        }

        @Test
        fun `Given the callback returns null when run then result completes with null`() = runTest {
            val callbackSlot = slot<ValueCallback<String>>()
            every { webView.evaluateJavascript(any(), capture(callbackSlot)) } just Runs
            val action = WebViewAction.EvaluateScript(script = "void(0)")

            action.run(webView)

            callbackSlot.captured.onReceiveValue(null)
            assertEquals(null, action.await())
        }
    }

    @Nested
    inner class OpenMoreInfo {

        @Test
        fun `Given OpenMoreInfo when run then it dispatches hass-more-info for the entity`() = runTest {
            val scriptSlot = slot<String>()
            every { webView.evaluateJavascript(capture(scriptSlot), any()) } just Runs

            WebViewAction.OpenMoreInfo("light.kitchen").run(webView)

            val script = scriptSlot.captured
            assertTrue(script.contains("hass-more-info"))
            assertTrue(script.contains("\"light.kitchen\""))
        }

        @Test
        fun `Given a hostile entity id when run then the value is JSON-escaped and cannot break out`() = runTest {
            val scriptSlot = slot<String>()
            every { webView.evaluateJavascript(capture(scriptSlot), any()) } just Runs

            // Crafted to close the string/object and inject code if interpolated raw.
            WebViewAction.OpenMoreInfo("""x"}});alert(1);//""").run(webView)

            val script = scriptSlot.captured
            // The embedded double quote must be backslash-escaped (proof of JSON encoding), so the
            // payload stays inside the entityId string literal instead of becoming executable code.
            assertTrue(script.contains("\\\""))
        }
    }

    @Nested
    inner class ApplySafeAreaInsets {

        @Test
        fun `Given ApplySafeAreaInsets when run then the safe area CSS properties are set`() = runTest {
            val action = WebViewAction.ApplySafeAreaInsets(SafeAreaInsets(top = 10f, bottom = 20f, left = 5f, right = 8f))

            action.run(webView)

            verify {
                webView.evaluateJavascript(
                    match {
                        it.contains("--app-safe-area-inset-top', '10.0px'") &&
                            it.contains("--app-safe-area-inset-bottom', '20.0px'") &&
                            it.contains("--app-safe-area-inset-left', '5.0px'") &&
                            it.contains("--app-safe-area-inset-right', '8.0px'")
                    },
                    null,
                )
            }
        }
    }

    @Nested
    inner class ApplyZoom {

        @Test
        fun `Given pinchToZoomEnabled true when run then supportZoom and builtInZoomControls are enabled and viewport allows scaling`() = runTest {
            every { webView.resources.displayMetrics } returns DisplayMetrics().apply { density = 1.0f }
            val scriptSlot = slot<String>()
            every { webView.evaluateJavascript(capture(scriptSlot), any()) } just Runs
            val action = WebViewAction.ApplyZoom(zoomLevel = 100, pinchToZoomEnabled = true)

            action.run(webView)

            verify { webView.settings.setSupportZoom(true) }
            verify { webView.settings.builtInZoomControls = true }
            assertTrue(scriptSlot.captured.contains("let overrideZoom = true;"))
        }

        @Test
        fun `Given pinchToZoomEnabled false when run then supportZoom and builtInZoomControls are disabled and viewport is restored`() = runTest {
            every { webView.resources.displayMetrics } returns DisplayMetrics().apply { density = 1.0f }
            val scriptSlot = slot<String>()
            every { webView.evaluateJavascript(capture(scriptSlot), any()) } just Runs
            val action = WebViewAction.ApplyZoom(zoomLevel = 100, pinchToZoomEnabled = false)

            action.run(webView)

            verify { webView.settings.setSupportZoom(false) }
            verify { webView.settings.builtInZoomControls = false }
            assertTrue(scriptSlot.captured.contains("let overrideZoom = false;"))
        }
    }

    /**
     * Tests [WebViewAction.PingUrl] by capturing the scripts it evaluates and feeding results back
     * through the captured callbacks, standing in for the WebView.
     */
    @Nested
    inner class PingUrl {

        /** Callbacks of the evaluated scripts: none for the ping script first, then one per completion poll. */
        private val evaluateCallbacks = mutableListOf<ValueCallback<String>?>()
        private val evaluatedScripts = mutableListOf<String>()
        private val delayedRunnables = mutableListOf<Runnable>()

        /** Fake [SystemClock.uptimeMillis], advanced by [tick]. */
        private var now = 0L

        @BeforeEach
        fun setup() {
            mockkStatic(SystemClock::class)
            every { SystemClock.uptimeMillis() } answers { now }
            every { webView.evaluateJavascript(any(), any()) } answers {
                evaluatedScripts += firstArg<String>()
                evaluateCallbacks += secondArg<ValueCallback<String>?>()
            }
            every { webView.postDelayed(any(), any()) } answers {
                delayedRunnables += firstArg<Runnable>()
                true
            }
        }

        @AfterEach
        fun tearDown() {
            unmockkStatic(SystemClock::class)
        }

        /** Advances the clock by [elapsedMs] and runs the next scheduled poll tick. */
        private fun tick(elapsedMs: Long = 15) {
            now += elapsedMs
            delayedRunnables.removeFirst().run()
        }

        @Test
        fun `Given PingUrl when run then a HEAD request bypassing the caches is sent for the url`() = runTest {
            WebViewAction.PingUrl(TEST_URL).run(webView)

            val script = evaluatedScripts.first()
            assertTrue(script.contains(TEST_URL_JSON), "the script should fetch the JSON-encoded url")
            assertTrue(script.contains("method: 'HEAD'"), "the request should be a HEAD request")
            assertTrue(script.contains("cache: 'no-store'"), "the request should bypass the HTTP cache")
        }

        @Test
        fun `Given a hostile url when run then the url is JSON-escaped and cannot break out`() = runTest {
            // Crafted to close the string literal and inject code if interpolated raw.
            WebViewAction.PingUrl("""x");alert(1);//""").run(webView)

            // The embedded double quote must be backslash-escaped (proof of JSON encoding), so the
            // payload stays inside the url string literal instead of becoming executable code.
            assertTrue(evaluatedScripts.first().contains("\\\""))
        }

        @Test
        fun `Given the request completes when awaited then await returns and polling stops`() = runTest {
            val action = WebViewAction.PingUrl(TEST_URL)
            action.run(webView)

            // First completion poll reports the completed url.
            evaluateCallbacks[1]!!.onReceiveValue(TEST_URL_JSON)

            action.await()
            tick()
            assertEquals(2, evaluatedScripts.size, "no poll should be sent once completed")
            assertEquals(0, delayedRunnables.size, "no tick should be scheduled once completed")
        }

        @Test
        fun `Given the request is still running then polling retries until it completes`() = runTest {
            val action = WebViewAction.PingUrl(TEST_URL)
            action.run(webView)

            // The completion variable is still null: the next tick polls again.
            evaluateCallbacks[1]!!.onReceiveValue("null")
            tick()
            evaluateCallbacks[2]!!.onReceiveValue(TEST_URL_JSON)

            action.await()
        }

        @Test
        fun `Given a poll is still unanswered when the next ticks run then no other poll is sent`() = runTest {
            WebViewAction.PingUrl(TEST_URL).run(webView)

            repeat(3) { tick() }

            assertEquals(2, evaluatedScripts.size, "only one poll should be outstanding")
        }

        @Test
        fun `Given a poll answer is lost when its page is replaced then polling continues and completes`() = runTest {
            val action = WebViewAction.PingUrl(TEST_URL)
            action.run(webView)

            // The first poll never answers. It counts as lost once 300 ms have passed since it was
            // sent, however few ticks ran in that time.
            tick(elapsedMs = 299)
            assertEquals(2, evaluatedScripts.size, "an unanswered poll should not be sent again before 300 ms")
            tick(elapsedMs = 1)
            assertEquals(3, evaluatedScripts.size, "a lost poll should be sent again")
            evaluateCallbacks[2]!!.onReceiveValue(TEST_URL_JSON)

            action.await()
        }

        @Test
        fun `Given a lost poll answers late when the next tick runs then no extra poll is sent`() = runTest {
            WebViewAction.PingUrl(TEST_URL).run(webView)
            // The first poll counts as lost: the tick sends a second one.
            tick(elapsedMs = 300)
            assertEquals(3, evaluatedScripts.size)

            // The first poll's answer arrives late; the second poll is still the awaited one.
            evaluateCallbacks[1]!!.onReceiveValue("null")
            tick()

            assertEquals(3, evaluatedScripts.size, "a late answer must not let another poll pile up")
        }

        @Test
        fun `Given a page without the completion variable when polling then the poll script restarts the request`() = runTest {
            val action = WebViewAction.PingUrl(TEST_URL)
            action.run(webView)
            val variable = evaluatedScripts[0].substringAfter("window.").substringBefore(" =")

            // The poll starts the request only where the ping script did not run, then reads the variable.
            val pollScript = evaluatedScripts[1]
            assertTrue(pollScript.startsWith("if (window.$variable === undefined) {"))
            assertTrue(
                pollScript.contains("fetch($TEST_URL_JSON, { method: 'HEAD'"),
                "the poll should start the request",
            )
            assertTrue(pollScript.trimEnd().endsWith("window.$variable;"), "the poll should return the variable")

            // The new page's request is still running: polling continues until it completes.
            evaluateCallbacks[1]!!.onReceiveValue("null")
            tick()
            evaluateCallbacks[2]!!.onReceiveValue(TEST_URL_JSON)

            action.await()
        }

        @Test
        fun `Given two pings then each uses its own completion variable so a superseded ping cannot overwrite the other`() = runTest {
            WebViewAction.PingUrl(TEST_URL).run(webView)
            WebViewAction.PingUrl(TEST_URL).run(webView)

            // Each run evaluates its ping script and a first poll.
            val firstVariable = evaluatedScripts[0].substringAfter("window.").substringBefore(" =")
            val secondVariable = evaluatedScripts[2].substringAfter("window.").substringBefore(" =")
            assertNotEquals(firstVariable, secondVariable)
        }

        @Test
        fun `Given a completion for another url then it is ignored and polling continues`() = runTest {
            val action = WebViewAction.PingUrl(TEST_URL)
            action.run(webView)

            evaluateCallbacks[1]!!.onReceiveValue("\"https://other.example/manifest.json\"")

            assertFalse(action.result.isCompleted, "a stale completion must not complete this ping")
            tick()
            assertEquals(3, evaluatedScripts.size, "polling should continue")
        }

        @Test
        fun `Given the request never completes when awaited then await throws after the timeout and stops the polling`() = runTest {
            val action = WebViewAction.PingUrl(TEST_URL)
            action.run(webView)
            evaluateCallbacks[1]!!.onReceiveValue("null")

            val awaitResult = async { runCatching { action.await() } }
            advanceTimeBy(WebViewAction.PingUrl.PING_TIMEOUT + 1.seconds)
            runCurrent()

            assertInstanceOf(TimeoutCancellationException::class.java, awaitResult.await().exceptionOrNull())

            // The pending tick must stop polling instead of scheduling another one.
            val evaluateCount = evaluatedScripts.size
            tick()
            assertEquals(evaluateCount, evaluatedScripts.size, "polling should stop once await gave up")
            assertEquals(0, delayedRunnables.size, "no tick should be scheduled once await gave up")
        }
    }

    @Nested
    inner class ReadCurrentUriForExternal {

        @Test
        fun `Given ReadCurrentUriForExternal when webview has no URL then returns null`() = runTest {
            every { webView.url } returns null

            val action = WebViewAction.ReadCurrentUriForExternal()
            action.run(webView)
            val result = action.await()

            assertEquals(null, result)
        }

        @Test
        fun `Given ReadCurrentUriForExternal when webview has blank URL then returns null`() = runTest {
            every { webView.url } returns BLANK_URL

            val action = WebViewAction.ReadCurrentUriForExternal()
            action.run(webView)
            val result = action.await()

            assertEquals(null, result)
        }
    }
}

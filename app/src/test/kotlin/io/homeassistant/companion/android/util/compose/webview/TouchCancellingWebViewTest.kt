package io.homeassistant.companion.android.util.compose.webview

import android.view.MotionEvent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Larger than the screen so that every touch is inside the WebView. */
private const val WEB_VIEW_SIZE = 10_000

/** Sends the touches through [HAWebView], since Compose is the one dropping the pointers of a cancelled gesture. */
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class TouchCancellingWebViewTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val touches = mutableListOf<Touch>()

    @Before
    fun setUp() {
        var failure: Throwable? = null
        composeTestRule.setContent {
            HAWebView(
                onWebViewCreationFailed = { failure = it },
                debuggingEnabled = null,
                modifier = Modifier.fillMaxSize(),
                configure = {
                    // Robolectric does not lay out a WebView, without a size it would not receive the touches
                    right = WEB_VIEW_SIZE
                    bottom = WEB_VIEW_SIZE
                    setOnTouchListener { _, event ->
                        touches += Touch(event.actionMasked, List(event.pointerCount) { event.getPointerId(it) })
                        true
                    }
                },
            )
        }
        composeTestRule.waitForIdle()
        assertNull(failure)
    }

    @Test
    fun `Given three fingers down when the gesture is cancelled then the WebView releases all of them`() {
        touchWebView {
            down(0, center)
            down(1, centerLeft)
            down(2, centerRight)
            cancel()
        }

        assertCancelledPointers(0, 1, 2)
    }

    @Test
    fun `Given a finger already lifted when the gesture is cancelled then only the remaining one is released`() {
        touchWebView {
            down(0, center)
            down(1, centerLeft)
            up(0)
            cancel()
        }

        assertCancelledPointers(1)
    }

    @Test
    fun `Given a finished gesture when the next one is cancelled then only its pointer is released`() {
        touchWebView {
            down(0, center)
            down(1, centerLeft)
            up(1)
            up(0)
            down(0, center)
            cancel()
        }

        assertCancelledPointers(0)
    }

    private fun touchWebView(block: TouchInjectionScope.() -> Unit) {
        composeTestRule.onNodeWithTag(HA_WEBVIEW_TAG).performTouchInput(block)
        composeTestRule.waitForIdle()
    }

    private fun assertCancelledPointers(vararg pointerIds: Int) {
        assertEquals(Touch(MotionEvent.ACTION_CANCEL, pointerIds.toList()), touches.lastOrNull())
    }

    private data class Touch(val action: Int, val pointerIds: List<Int>)
}

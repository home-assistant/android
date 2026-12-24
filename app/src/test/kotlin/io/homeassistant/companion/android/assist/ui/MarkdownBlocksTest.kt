package io.homeassistant.companion.android.assist.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Native graphics measure text as a device does, which the width of table columns depends on.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class MarkdownBlocksTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val openedLinks = mutableListOf<String>()

    @Test
    fun `Given table with long text when displayed then every column fits in the space`() {
        val width = 320.dp
        setContent(
            """
            | Room | State | Power |
            |---|:-:|--:|
            | Living room with the big corner sofa and the reading lamp by the window | On | 12 W |
            | Kitchen | Off | 0 W |
            """.trimIndent(),
            width = width,
        )

        with(composeTestRule) {
            // Unlike its displayed bounds, the position and size of the cell are not cut off at the edge.
            val cell = onNodeWithText("12 W").assertIsDisplayed().fetchSemanticsNode()
            val right = cell.positionInRoot.x + cell.size.width
            val available = with(density) { width.toPx() }
            assertTrue("Last column ends at $right px, beyond $available px", right <= available)
        }
    }

    @Test
    fun `Given table of which the words do not fit when displayed then it scrolls to its last column`() {
        setContent(
            """
            | Temperature | Humidity | Illuminance | Battery |
            |---|---|---|---|
            | Twentyone | Fortyfive | Threehundred | Ninetyeight |
            """.trimIndent(),
            width = 160.dp,
        )

        with(composeTestRule) {
            onNodeWithText("Ninetyeight").assertIsNotDisplayed()
            onNodeWithText("Ninetyeight").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun `Given right-aligned column in a right-to-left language when displayed then its text is on the right`() {
        setContent("| Room | Power |\n|---|---:|\n| Kitchen | 5 W |", layoutDirection = LayoutDirection.Rtl)

        val cell = composeTestRule.onNodeWithText("5 W").fetchSemanticsNode()
        val layout = mutableListOf<TextLayoutResult>()
        cell.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
        val line = layout.single()
        assertTrue("Text ends at ${line.getLineRight(0)} of ${line.size.width}", line.getLineRight(0) >= line.size.width - 1)
    }

    @Test
    fun `Given web link when tapped then it is opened`() {
        setContent("[Oslo](https://en.wikipedia.org/wiki/Oslo)")

        composeTestRule.onNodeWithText("Oslo").performClick()

        assertEquals(listOf("https://en.wikipedia.org/wiki/Oslo"), openedLinks)
    }

    @Test
    fun `Given link that is not a web link when tapped then nothing is opened`() {
        setContent("[Oslo](intent://open#Intent;end)")

        composeTestRule.onNodeWithText("Oslo").performClick()

        assertEquals(emptyList<String>(), openedLinks)
    }

    @Test
    fun `Given icon element when displayed then screen readers read the name of the icon`() {
        setContent("""<ha-icon icon="mdi:weather-cloudy"></ha-icon> Oslo""")

        composeTestRule.onNodeWithText("weather cloudy", substring = true).assertIsDisplayed()
    }

    private fun setContent(
        markdown: String,
        width: Dp = 360.dp,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        val content = parseMarkdown(markdown, TextLinkStyles())
        val uriHandler = object : UriHandler {
            override fun openUri(uri: String) {
                openedLinks += uri
            }
        }
        composeTestRule.setContent {
            HAThemeForPreview {
                CompositionLocalProvider(
                    LocalUriHandler provides uriHandler,
                    LocalLayoutDirection provides layoutDirection,
                ) {
                    Box(Modifier.width(width)) { MarkdownBlocks(content = content, color = Color.Black) }
                }
            }
        }
    }
}

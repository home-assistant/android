package io.homeassistant.companion.android.assist.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class DisplayedMessageTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val dispatcher = StandardTestDispatcher()
    private val conversation = mutableStateListOf(
        AssistMessage("Are **any** on?", isInput = true),
        AssistMessage("No **connection**", isInput = false, isError = true),
        AssistMessage("**Two** are", isInput = false),
    )
    private var displayedMessages = emptyList<DisplayedMessage>()

    @Before
    fun setUp() {
        composeTestRule.setContent {
            HAThemeForPreview { displayedMessages = rememberDisplayedMessages(conversation, dispatcher) }
        }
    }

    @Test
    fun `Given a conversation when it is parsed then only the answers are formatted`() {
        parseConversation()

        assertEquals(listOf("Are **any** on?", "No **connection**", "Two are"), displayedTexts())
        assertEquals(conversation.toList(), displayedMessages.map { it.message })
    }

    @Test
    fun `Given an answer being streamed when its next part arrives then it is never displayed unformatted`() {
        parseConversation()

        conversation[2] = conversation[2].copy(message = "**Two** are *on*")
        composeTestRule.waitForIdle()
        assertEquals("Two are", displayedTexts().last())

        parseConversation()
        assertEquals("Two are on", displayedTexts().last())
    }

    @Test
    fun `Given an answer ending like an icon when it is complete then the end is no longer left out`() {
        parseConversation()

        conversation[2] = AssistMessage("Two <ha-icon", isInput = false, isStreaming = true)
        parseConversation()
        assertEquals("Two", displayedTexts().last())

        conversation[2] = conversation[2].copy(isStreaming = false)
        parseConversation()
        assertEquals("Two <ha-icon", displayedTexts().last())
    }

    @Test
    fun `Given the conversation is cleared while it is being parsed then its messages are no longer displayed`() {
        parseConversation()
        conversation[2] = conversation[2].copy(message = "**Two** are *on*")
        composeTestRule.waitForIdle()

        conversation.clear()
        conversation += AssistMessage("How can I *assist*?", isInput = false)
        composeTestRule.waitForIdle()
        assertEquals(listOf("How can I *assist*?"), displayedTexts())

        // The parsing of the cleared conversation finishes first
        dispatcher.scheduler.runCurrent()
        composeTestRule.waitForIdle()
        assertEquals(conversation.toList(), displayedMessages.map { it.message })

        parseConversation()
        assertEquals(listOf("How can I assist?"), displayedTexts())
    }

    @Test
    fun `Given a new question when it is parsed then it is added to the messages`() {
        parseConversation()

        conversation += AssistMessage("Thanks", isInput = true)
        parseConversation()

        assertEquals(listOf("Two are", "Thanks"), displayedTexts().takeLast(2))
    }

    private fun parseConversation() {
        composeTestRule.waitForIdle()
        dispatcher.scheduler.advanceUntilIdle()
        composeTestRule.waitForIdle()
    }

    private fun displayedTexts() = displayedMessages.map { (it.content.blocks.single() as MarkdownBlock.Paragraphs).text.text }
}

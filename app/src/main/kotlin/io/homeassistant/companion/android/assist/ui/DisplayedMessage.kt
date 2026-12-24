package io.homeassistant.companion.android.assist.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A [message] and its [content], ready to be displayed. */
internal data class DisplayedMessage(val message: AssistMessage, val content: MarkdownContent)

/**
 * Remembers the messages of the [conversation] with the Markdown that agents use in their responses
 * parsed on the [dispatcher].
 *
 * Only the messages of the [conversation] are ever returned, also while the parsing of messages that
 * were removed from it is still going. A message that has not been parsed yet is displayed like the
 * earlier part of it that was displayed before, so a response that is being streamed never appears
 * unformatted in between, or as plain text otherwise.
 *
 * This is not part of the ViewModel because the result has Compose types and depends on the theme.
 */
@Composable
internal fun rememberDisplayedMessages(
    conversation: List<AssistMessage>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): List<DisplayedMessage> {
    // [HATextStyle.Link] has a fixed size, which does not match the text around it
    val linkStyles = TextLinkStyles(
        style = SpanStyle(
            color = LocalHAColorScheme.current.colorTextLink,
            textDecoration = TextDecoration.Underline,
        ),
    )
    val currentConversation by rememberUpdatedState(conversation)
    val parsed by produceState(initialValue = emptyMap<AssistMessage, MarkdownContent>(), linkStyles) {
        // Unlike a key, this does not cancel parsing when the next part of a response is received.
        // Copying the list also observes changes inside a snapshot state list.
        snapshotFlow { currentConversation.toList() }.collect { messages ->
            val previous = value
            value = withContext(dispatcher) { messages.associateWith { previous[it] ?: it.parse(linkStyles) } }
        }
    }
    // Effects don't run in inspection mode (previews and screenshot tests)
    val isInspecting = LocalInspectionMode.current
    val displayed = remember { DisplayedMessages() }
    val messages = conversation.mapIndexed { index, message ->
        val content = parsed[message]
            ?: displayed.messages.getOrNull(index)?.takeIf { it.message.isEarlierPartOf(message) }?.content
            ?: if (isInspecting) message.parse(linkStyles) else message.asPlainText()
        DisplayedMessage(message, content)
    }
    SideEffect { displayed.messages = messages }
    return messages
}

/** The messages that were displayed last. */
private class DisplayedMessages {
    var messages = emptyList<DisplayedMessage>()
}

/** Whether this message is displayed before [other] replaces it, while it is being received. */
private fun AssistMessage.isEarlierPartOf(other: AssistMessage): Boolean =
    isInput == other.isInput && (isPlaceholder || other.message.trim().startsWith(message.trim()))

private fun AssistMessage.parse(linkStyles: TextLinkStyles): MarkdownContent =
    if (isInput || isError) asPlainText() else parseMarkdown(message, linkStyles, isStreaming = isStreaming)

private fun AssistMessage.asPlainText() = MarkdownContent(AnnotatedString(message))

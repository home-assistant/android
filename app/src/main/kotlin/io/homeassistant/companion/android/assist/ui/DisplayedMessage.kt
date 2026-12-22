package io.homeassistant.companion.android.assist.ui

import androidx.compose.runtime.Composable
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
 * The list as a whole follows the [conversation], shortly after it changes, so a response that is
 * being streamed never appears unformatted in between. Only the first frame, before anything has
 * been parsed, shows the messages as plain text.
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
    // Effects don't run in inspection mode (previews and screenshot tests)
    val isInspecting = LocalInspectionMode.current
    val messages by produceState(
        initialValue = remember {
            conversation.map { message ->
                DisplayedMessage(message, if (isInspecting) message.parse(linkStyles) else message.asPlainText())
            }
        },
        linkStyles,
    ) {
        var parsed = emptyMap<AssistMessage, MarkdownContent>()
        // Unlike a key, this does not cancel parsing when the next part of a response is received.
        // Copying the list also observes changes inside a snapshot state list.
        snapshotFlow { currentConversation.toList() }.collect { messages ->
            parsed = withContext(dispatcher) {
                messages.associateWith { parsed[it] ?: it.parse(linkStyles) }
            }
            value = messages.map { DisplayedMessage(it, parsed.getValue(it)) }
        }
    }
    return messages
}

private fun AssistMessage.parse(linkStyles: TextLinkStyles): MarkdownContent =
    if (isInput || isError) asPlainText() else parseMarkdown(message, linkStyles, isStreaming = isStreaming)

private fun AssistMessage.asPlainText() = MarkdownContent(AnnotatedString(message))

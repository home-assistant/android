package io.homeassistant.companion.android.assist.ui

private const val PLACEHOLDER = "…"

/**
 * A message in the Assist conversation.
 *
 * @property isStreaming whether more of the [message] is still being received
 */
data class AssistMessage(
    val message: String,
    val isInput: Boolean,
    val isError: Boolean = false,
    val isStreaming: Boolean = false,
) {
    val isPlaceholder: Boolean
        get() = message == PLACEHOLDER

    companion object {
        fun placeholder(isInput: Boolean): AssistMessage = AssistMessage(PLACEHOLDER, isInput)
    }
}

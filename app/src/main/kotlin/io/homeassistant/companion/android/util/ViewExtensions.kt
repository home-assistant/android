package io.homeassistant.companion.android.util

import android.view.ViewGroup

/**
 * Takes the focus away from a text field inside this view: an input method writes into the focused one directly,
 * so what is typed never passes the activity as keys. Any other view keeps the focus.
 */
fun ViewGroup.endTextInput() {
    val textField = findFocus()?.takeIf { it.onCheckIsTextEditor() } ?: return
    // Outside touch mode, clearing the focus hands it to the first view that takes it, which can be this one
    val focusability = descendantFocusability
    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    textField.clearFocus()
    descendantFocusability = focusability
}

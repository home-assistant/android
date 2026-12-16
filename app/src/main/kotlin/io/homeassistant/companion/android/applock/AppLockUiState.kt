package io.homeassistant.companion.android.applock

import android.view.View
import android.view.ViewGroup
import io.homeassistant.companion.android.util.endTextInput

/** Whether the app content must be covered and whether to request authentication. */
internal sealed interface AppLockUiState {

    /** The content is visible and interactive. */
    data object Unlocked : AppLockUiState

    /** Cover the content until the lock check completes, without prompting yet. */
    data object Unknown : AppLockUiState

    /** Cover the content and ask the user to authenticate. */
    data object Locked : AppLockUiState

    /** Whether the lock overlay must cover the content. */
    val isCovered: Boolean get() = this != Unlocked
}

/**
 * Hides covered content from accessibility services and ends text input. When uncovered, restores automatic
 * accessibility handling. The activity is responsible for the visual overlay and blocking dispatched input.
 */
internal fun ViewGroup.applyAppLockState(state: AppLockUiState) {
    importantForAccessibility = if (state.isCovered) {
        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    } else {
        View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }
    if (state.isCovered) endTextInput()
}

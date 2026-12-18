package io.homeassistant.companion.android.applock

import android.view.View
import android.view.ViewGroup
import io.homeassistant.companion.android.util.endTextInput

/**
 * Whether the app content must be covered while app lock is on.
 *
 * Distinguishes being covered from being prompted: when a screen becomes visible again the lock
 * state is not known yet, so the content is covered without asking the user to authenticate until
 * the check resolves.
 */
internal sealed interface AppLockUiState {

    /** The content is visible and interactive. */
    data object Unlocked : AppLockUiState

    /** The lock state is not known yet: cover the content, but do not prompt. */
    data object Unknown : AppLockUiState

    /** The content is locked: cover it and ask the user to authenticate. */
    data object Locked : AppLockUiState

    /** Whether the lock overlay must cover the content. */
    val isCovered: Boolean get() = this != Unlocked
}

/**
 * Hides covered content from accessibility services and ends text input, restoring automatic
 * accessibility handling when uncovered. The activity handles the visual overlay and input dispatch.
 */
internal fun ViewGroup.applyAppLockState(state: AppLockUiState) {
    importantForAccessibility = if (state.isCovered) {
        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    } else {
        View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }
    if (state.isCovered) endTextInput()
}

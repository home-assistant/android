package io.homeassistant.companion.android.settings

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceDialogFragmentCompat
import io.homeassistant.companion.android.applock.AppLockUiState
import io.homeassistant.companion.android.settings.server.ServerChooserFragment
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/** Dialog windows receive input independently of the activity's covered content. */
internal class SettingsDialogs(stateProvider: () -> StateFlow<AppLockUiState>) :
    FragmentManager.FragmentLifecycleCallbacks() {
    private val state by lazy(stateProvider)

    override fun onFragmentCreated(fm: FragmentManager, f: Fragment, savedInstanceState: Bundle?) {
        if (f !is DialogFragment) return
        // A biometric challenge can own a dialog too. Close only Settings editors and choosers.
        if (f !is PreferenceDialogFragmentCompat && f !is ServerChooserFragment) return
        f.lifecycleScope.launch {
            f.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val dialog = f.dialog ?: return@repeatOnLifecycle
                // A pause or recreation can temporarily cover an unlocked editor. Keep its draft
                // hidden until the check finishes, and discard it only on a confirmed lock.
                // The chooser keeps no draft, and its sheet is a window that hiding this dialog leaves usable.
                val keepWhileCovered = f is PreferenceDialogFragmentCompat
                val open = state.takeWhile { it !is AppLockUiState.Locked && (keepWhileCovered || !it.isCovered) }
                open.collect { lock ->
                    if (lock.isCovered) dialog.hide() else dialog.show()
                }
                f.dismissAllowingStateLoss()
            }
        }
    }

    /** Show a fragment's ordinary confirmation dialog only while its window is unlocked. */
    fun show(fragment: Fragment, dialog: Dialog) {
        if (fragment.view == null || state.value.isCovered) return
        val watcher = fragment.viewLifecycleOwner.lifecycleScope.launch {
            try {
                state.first { it.isCovered }
            } finally {
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener { watcher.cancel() }
        dialog.show()
    }

    /** Show a result as soon as its window is in reach, for example after the check that follows a return. */
    fun showWhenInReach(fragment: Fragment, dialog: Dialog) {
        val owner = fragment.viewLifecycleOwnerLiveData.value ?: return
        owner.lifecycleScope.launch {
            state.first { !it.isCovered }
            show(fragment, dialog)
        }
    }
}

/** Keep the host activity's lock policy for confirmations launched from reusable fragments. */
internal fun Fragment.showSettingsDialog(dialog: Dialog) {
    val host = activity ?: return
    if (host is SettingsActivity) host.settingsDialogs.show(this, dialog) else dialog.show()
}

/** Like [showSettingsDialog], but wait for covered Settings to become usable instead of dropping the dialog. */
internal fun Fragment.showSettingsResult(dialog: Dialog) {
    val host = activity ?: return
    if (host is SettingsActivity) host.settingsDialogs.showWhenInReach(this, dialog) else dialog.show()
}

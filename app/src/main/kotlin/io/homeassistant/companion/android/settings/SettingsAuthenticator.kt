package io.homeassistant.companion.android.settings

import androidx.biometric.registerForAuthenticationResult
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
import io.homeassistant.companion.android.authenticator.Authenticator
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult
import io.homeassistant.companion.android.authenticator.AuthenticatorCallback

/** Give each challenge its own AndroidX prompt state and callback, even if cancellation arrives late. */
internal class SettingsAuthenticator(
    private val fragments: FragmentManager,
    private val callback: (AuthenticationResult) -> Unit,
) {
    private var prompt: SettingsPromptFragment? = null

    fun authenticate(title: String) {
        val request = SettingsPromptFragment()
        prompt = request
        request.start(title) { result ->
            if (prompt === request) {
                if (result != AuthenticationResult.FAILED) prompt = null
                callback(result)
            }
        }
        fragments.commit { add(request, null) }
    }

    /** Drop a queued transaction's request on pause, but allow a launched credential to return. */
    fun cancelPending(): Boolean {
        if (prompt?.launched != false) return false
        cancel()
        return true
    }

    fun cancel() {
        val old = prompt
        prompt = null
        old?.cancel()
    }
}

/** A single-use owner for AndroidX's retained biometric state. Restored requests have no live caller. */
internal class SettingsPromptFragment : Fragment() {
    var launched = false
        private set

    private var title: String? = null
    private var callback: ((AuthenticationResult) -> Unit)? = null
    private val launcher = registerForAuthenticationResult(
        AuthenticatorCallback { result ->
            val notify = callback
            if (result != AuthenticationResult.FAILED) detachRequest()
            notify?.invoke(result)
        },
    )

    fun start(title: String, callback: (AuthenticationResult) -> Unit) {
        this.title = title
        this.callback = callback
    }

    override fun onResume() {
        super.onResume()
        if (callback == null) {
            detachRequest()
        } else {
            title?.let {
                launched = true
                title = null
                Authenticator(launcher).authenticate(it)
            }
        }
    }

    fun cancel() {
        detachRequest()
        if (launched) launcher.cancel()
    }

    private fun detachRequest() {
        callback = null
        title = null
        if (isAdded && !parentFragmentManager.isStateSaved) {
            parentFragmentManager.commit { remove(this@SettingsPromptFragment) }
        }
    }
}

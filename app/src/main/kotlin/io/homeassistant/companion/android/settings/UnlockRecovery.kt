package io.homeassistant.companion.android.settings

import android.view.ViewGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import io.homeassistant.companion.android.authenticator.Authenticator
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAPlainButton
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HATheme

/** Use a separate dialog window so retry and cancel remain accessible while Settings blocks input. */
internal class UnlockRecovery(
    private val root: ViewGroup,
    private val cancel: () -> Unit,
    private val retry: () -> Unit,
) {
    private var host: ComposeView? = null

    val showing: Boolean get() = host != null

    fun show() {
        if (showing) return
        val unavailable = !Authenticator.canAuthenticate(root.context)
        host = ComposeView(root.context).apply {
            setContent {
                HATheme {
                    AlertDialog(
                        onDismissRequest = cancel,
                        properties = DialogProperties(dismissOnClickOutside = false),
                        title = {
                            Text(stringResource(commonR.string.biometric_title), style = HATextStyle.HeadlineMedium)
                        },
                        text = if (unavailable) {
                            { Text(stringResource(commonR.string.set_lock_message), style = HATextStyle.Body) }
                        } else {
                            null
                        },
                        confirmButton = {
                            HAPlainButton(stringResource(commonR.string.retry), {
                                dismiss()
                                retry()
                            })
                        },
                        dismissButton = { HAPlainButton(stringResource(commonR.string.cancel), cancel) },
                    )
                }
            }
            root.addView(this)
        }
    }

    fun dismiss() {
        host?.let { root.removeView(it) }
        host = null
    }
}

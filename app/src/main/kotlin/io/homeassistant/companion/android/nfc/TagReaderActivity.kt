package io.homeassistant.companion.android.nfc

import android.content.Intent
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.BaseActivity
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.nfc.views.TagReaderScreen
import timber.log.Timber

@AndroidEntryPoint
class TagReaderActivity : BaseActivity() {

    private val viewModel: TagReaderViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            HATheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()

                TagReaderScreen(
                    state = state,
                    onAllowOnce = viewModel::onAllowOnce,
                    onAllowAlways = viewModel::onAllowAlways,
                    onDismissed = viewModel::onDismissed,
                    onErrorAcknowledged = viewModel::onErrorAcknowledged,
                    onFinished = ::finishIfDone,
                )
            }
        }

        if (!dispatchTagIntent(intent, viewModel::onIntentReceived)) {
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!dispatchTagIntent(intent, viewModel::onNewIntentReceived)) {
            Timber.w("Ignoring new intent that is not a tag, action=${intent.action}")
        }
    }

    /** Hands the tag of [intent] to [onTag], returns `false` if the intent does not carry a tag. */
    private fun dispatchTagIntent(intent: Intent, onTag: (url: Uri?, isNfcTag: Boolean) -> Unit): Boolean {
        val isNfcTag = intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED
        val isQrTag = intent.action == Intent.ACTION_VIEW
        if (!isNfcTag && !isQrTag) return false

        val url = if (isNfcTag) NFCUtil.extractUrlFromNFCIntent(intent) else intent.data
        onTag(url, isNfcTag)
        return true
    }

    /** A tag scanned while the screen was closing takes the state out of Done, keep the reader for it. */
    private fun finishIfDone() {
        if (viewModel.uiState.value is TagReaderUiState.Done) finish()
    }
}

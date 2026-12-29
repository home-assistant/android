package io.homeassistant.companion.android.nfc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.BaseActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.nfc.navigation.NfcWelcomeRoute
import io.homeassistant.companion.android.nfc.navigation.NfcWriteRoute
import io.homeassistant.companion.android.nfc.views.NfcSetupScreen
import io.homeassistant.companion.android.util.UrlUtil
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch
import timber.log.Timber

@AndroidEntryPoint
class NfcSetupActivity : BaseActivity() {

    private val viewModel: NfcViewModel by viewModels()
    private var mNfcAdapter: NfcAdapter? = null
    private var simpleWrite = false
    private var messageId: Int = -1

    private val nfcStateChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == NfcAdapter.ACTION_ADAPTER_STATE_CHANGED) updateNfcState()
        }
    }

    companion object {
        private const val EXTRA_TAG_VALUE = "tag_value"

        private const val EXTRA_MESSAGE_ID = "io.homeassistant.companion.android.extra.MESSAGE_ID"

        fun newInstance(context: Context, tagId: String? = null, messageId: Int = -1): Intent {
            return Intent(context, NfcSetupActivity::class.java).apply {
                putExtra(EXTRA_MESSAGE_ID, messageId)
                if (tagId != null) {
                    putExtra(EXTRA_TAG_VALUE, tagId)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val simpleWriteIdentifier = intent.getStringExtra(EXTRA_TAG_VALUE)
        simpleWrite = simpleWriteIdentifier != null

        setContent {
            HATheme {
                NfcSetupScreen(
                    viewModel = viewModel,
                    startDestination = simpleWriteIdentifier
                        ?.let { NfcWriteRoute(identifier = it, isIdentifierEditable = false) }
                        ?: NfcWelcomeRoute,
                    pressedUpAtRoot = { finish() },
                )
            }
        }

        mNfcAdapter = NfcAdapter.getDefaultAdapter(this)

        messageId = intent.getIntExtra(EXTRA_MESSAGE_ID, -1)
    }

    override fun onResume() {
        super.onResume()
        updateNfcState()
        mNfcAdapter?.let {
            NFCUtil.enableNFCInForeground(it, this, javaClass)
        }
        ContextCompat.registerReceiver(
            this,
            nfcStateChangedReceiver,
            IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    override fun onPause() {
        super.onPause()
        mNfcAdapter?.let {
            NFCUtil.disableNFCInForeground(it, this)
        }
        unregisterReceiver(nfcStateChangedReceiver)
    }

    private fun updateNfcState() {
        val adapter = mNfcAdapter
        viewModel.onNfcStateChanged(
            when {
                adapter == null -> NfcState.Unavailable
                adapter.isEnabled -> NfcState.Enabled
                else -> NfcState.Disabled
            },
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        if (intent.action == NfcAdapter.ACTION_TECH_DISCOVERED) {
            when (val operation = viewModel.tagOperation) {
                NfcTagOperation.Read -> readTag(intent)
                is NfcTagOperation.Write -> lifecycleScope.launch { writeTag(intent, operation.identifier) }
            }
        }
    }

    private fun readTag(intent: Intent) {
        val url = NFCUtil.extractUrlFromNFCIntent(intent)
        val nfcTagId = UrlUtil.splitNfcTagId(url)
        if (nfcTagId == null) {
            viewModel.onNfcReadEmpty()
        } else {
            viewModel.onNfcReadSuccess(nfcTagId)
        }
    }

    private suspend fun writeTag(intent: Intent, tagIdentifier: String) {
        try {
            val nfcTagUrl = NFCUtil.createTagUrl(tagIdentifier)
            NFCUtil.createNFCMessage(nfcTagUrl, intent)
            Timber.d("Wrote nfc tag with url: $nfcTagUrl")

            // If we are a simple write it means the frontend asked us to write. This means
            // we should return the user as fast as possible back to the UI to continue what
            // they were doing!
            if (simpleWrite) {
                val message = commonR.string.nfc_write_tag_success
                Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()

                setResult(messageId)
                finish()
            } else {
                viewModel.onNfcWriteSuccess(tagIdentifier)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            viewModel.onNfcWriteFailure()
            Timber.e(e, "Unable to write tag.")
        }
    }
}

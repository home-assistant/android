package io.homeassistant.companion.android.nfc

import android.app.Application
import android.nfc.NfcAdapter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.util.Navigator
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import timber.log.Timber

/** Availability of NFC on the device. */
sealed interface NfcState {
    /** NFC is turned on and ready to read or write tags. */
    data object Enabled : NfcState

    /** The device has NFC but it is turned off. */
    data object Disabled : NfcState

    /** The device has no NFC adapter. */
    data object Unavailable : NfcState
}

@HiltViewModel
class NfcViewModel @Inject constructor(private val serverManager: ServerManager, application: Application) :
    AndroidViewModel(application) {

    var nfcState by mutableStateOf<NfcState>(NfcState.Disabled)
        private set
    var usesAndroidDeviceId by mutableStateOf(false)
        private set
    var nfcTagIdentifier by mutableStateOf<String?>(null)
        private set
    var nfcIdentifierIsEditable by mutableStateOf(true)
        private set
    var nfcEventShouldWrite = false
        private set

    val navigator = Navigator()

    private val _nfcResultSnackbar = Channel<Int>(Channel.BUFFERED)
    val nfcResultSnackbar = _nfcResultSnackbar.receiveAsFlow()

    init {
        viewModelScope.launch {
            usesAndroidDeviceId = serverManager.getServer()?.version?.isAtLeast(2022, 12, 0) == false
        }
    }

    fun setDestination(destination: String?) {
        nfcEventShouldWrite = nfcTagIdentifier != null && destination == NfcSetupActivity.NAV_WRITE
    }

    fun checkNfcEnabled() {
        val adapter = NfcAdapter.getDefaultAdapter(getApplication())
        nfcState = when {
            adapter == null -> NfcState.Unavailable
            adapter.isEnabled -> NfcState.Enabled
            else -> NfcState.Disabled
        }
    }

    fun setTagIdentifier(value: String) {
        if (nfcIdentifierIsEditable && value.trim().isNotEmpty()) nfcTagIdentifier = value
    }

    fun writeNewTagSimple(value: String) {
        nfcTagIdentifier = value
        nfcIdentifierIsEditable = false
        // We don't need to perform navigation here because it will be set as the startDestination
    }

    fun writeNewTag() {
        nfcTagIdentifier = UUID.randomUUID().toString()
        nfcIdentifierIsEditable = true
        navigator.navigateTo(NfcSetupActivity.NAV_WRITE)
    }

    fun onNfcReadSuccess(identifier: String) {
        nfcTagIdentifier = identifier

        navigator.navigateTo(
            Navigator.NavigatorItem(
                id = NfcSetupActivity.NAV_EDIT,
                popBackstackTo = NfcSetupActivity.NAV_WELCOME,
            ),
        )
    }

    suspend fun onNfcReadEmpty() = _nfcResultSnackbar.send(commonR.string.nfc_invalid_tag)

    suspend fun onNfcWriteSuccess(identifier: String) {
        _nfcResultSnackbar.send(commonR.string.nfc_write_tag_success)
        nfcTagIdentifier = identifier

        navigator.navigateTo(
            Navigator.NavigatorItem(
                id = NfcSetupActivity.NAV_EDIT,
                popBackstackTo = NfcSetupActivity.NAV_WELCOME,
            ),
        )
    }

    suspend fun onNfcWriteFailure() = _nfcResultSnackbar.send(commonR.string.nfc_write_tag_error)

    fun duplicateNfcTag() {
        nfcIdentifierIsEditable = false
        navigator.navigateTo(NfcSetupActivity.NAV_WRITE)
    }

    fun fireNfcTagEvent() {
        viewModelScope.launch {
            nfcTagIdentifier?.let {
                val results = serverManager.servers().map { server ->
                    async {
                        try {
                            serverManager.integrationRepository(server.id).scanTag(hashMapOf("tag_id" to it))
                            true
                        } catch (e: Exception) {
                            Timber.e(e, "Unable to send tag to Home Assistant.")
                            false
                        }
                    }
                }
                if (results.awaitAll().any { it }) {
                    _nfcResultSnackbar.send(commonR.string.nfc_event_fired_success)
                } else {
                    _nfcResultSnackbar.send(commonR.string.nfc_event_fired_fail)
                }
            } ?: _nfcResultSnackbar.send(commonR.string.nfc_event_fired_fail)
        }
    }
}

package io.homeassistant.companion.android.nfc

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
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

/**
 * State shared by the NFC setup screens.
 *
 * @property showDeviceSample whether the trigger examples include the one scoped to this device
 */
data class NfcSetupUiState(val nfcState: NfcState = NfcState.Disabled, val showDeviceSample: Boolean = false)

/** What to do with the next discovered tag. */
sealed interface NfcTagOperation {
    /** The identifier held by the tag is read. */
    data object Read : NfcTagOperation

    /** [identifier] is written on the tag. */
    data class Write(val identifier: String) : NfcTagOperation
}

/** One-shot events of the NFC setup. */
sealed interface NfcSetupEvent {
    /** The details of the tag holding [identifier] should be displayed. */
    data class ShowTag(val identifier: String) : NfcSetupEvent

    /** A tag should be written with [identifier], which the user can still change. */
    data class WriteTag(val identifier: String) : NfcSetupEvent

    /** A message should be displayed to the user. */
    data class ShowMessage(@StringRes val messageRes: Int) : NfcSetupEvent
}

@HiltViewModel
class NfcViewModel @Inject constructor(private val serverManager: ServerManager) : ViewModel() {

    private val _uiState = MutableStateFlow(NfcSetupUiState())
    val uiState: StateFlow<NfcSetupUiState> = _uiState.asStateFlow()

    private val _events = Channel<NfcSetupEvent>(Channel.BUFFERED)
    val events: Flow<NfcSetupEvent> = _events.receiveAsFlow()

    /** What to do with the next discovered tag. */
    var tagOperation: NfcTagOperation = NfcTagOperation.Read
        private set

    init {
        viewModelScope.launch {
            val showDeviceSample = serverManager.getServer()?.version?.isAtLeast(2022, 12, 0) == false
            _uiState.update { it.copy(showDeviceSample = showDeviceSample) }
        }
    }

    /** Updates the availability of NFC on the device. */
    fun onNfcStateChanged(nfcState: NfcState) {
        _uiState.update { it.copy(nfcState = nfcState) }
    }

    /** Sets what to do with the next discovered tag. */
    fun onTagOperationChanged(operation: NfcTagOperation) {
        tagOperation = operation
    }

    /** Requests the write of a new tag with a generated identifier. */
    fun writeNewTag() {
        _events.trySend(NfcSetupEvent.WriteTag(UUID.randomUUID().toString()))
    }

    /** Requests the write of a new tag with the identifier chosen by the user, ignored when blank. */
    fun setTagIdentifier(value: String) {
        if (value.isNotBlank()) _events.trySend(NfcSetupEvent.WriteTag(value))
    }

    /** Shows the tag that has been read. */
    fun onNfcReadSuccess(identifier: String) {
        _events.trySend(NfcSetupEvent.ShowTag(identifier))
    }

    /** Tells the user that the tag that has been read holds no identifier. */
    fun onNfcReadEmpty() {
        _events.trySend(NfcSetupEvent.ShowMessage(commonR.string.nfc_invalid_tag))
    }

    /** Shows the tag that has been written. */
    fun onNfcWriteSuccess(identifier: String) {
        _events.trySend(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_success))
        _events.trySend(NfcSetupEvent.ShowTag(identifier))
    }

    /** Tells the user that the tag could not be written. */
    fun onNfcWriteFailure() {
        _events.trySend(NfcSetupEvent.ShowMessage(commonR.string.nfc_write_tag_error))
    }

    /** Sends the tag holding [identifier] to every server as if it had been scanned. */
    fun fireNfcTagEvent(identifier: String) {
        viewModelScope.launch {
            val fired = serverManager.scanTagOnAllServers(identifier)
            _events.send(
                NfcSetupEvent.ShowMessage(
                    if (fired) commonR.string.nfc_event_fired_success else commonR.string.nfc_event_fired_fail,
                ),
            )
        }
    }
}

/** @return `true` when at least one server accepted the tag */
private suspend fun ServerManager.scanTagOnAllServers(identifier: String): Boolean = coroutineScope {
    servers().map { server ->
        async {
            try {
                integrationRepository(server.id).scanTag(hashMapOf("tag_id" to identifier))
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Unable to send tag to Home Assistant.")
                false
            }
        }
    }.awaitAll().any { it }
}

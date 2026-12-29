package io.homeassistant.companion.android.matter

import android.app.Application
import android.content.IntentSender
import androidx.activity.result.ActivityResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.frontend.externalbus.outgoing.MatterAddDeviceMessage
import io.homeassistant.companion.android.settings.server.ServerChooserItem
import io.homeassistant.companion.android.settings.server.ServerChooserItemsUseCase
import io.homeassistant.companion.android.thread.ThreadManager
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import timber.log.Timber

@HiltViewModel
class MatterCommissioningViewModel @Inject constructor(
    private val matterManager: MatterManager,
    private val threadManager: ThreadManager,
    private val serverManager: ServerManager,
    private val serverChooserItemsUseCase: ServerChooserItemsUseCase,
    private val matterDeviceHandover: MatterDeviceHandover,
    application: Application,
) : AndroidViewModel(application) {

    sealed class CommissioningFlowStep {
        object NotStarted : CommissioningFlowStep()
        object NotRegistered : CommissioningFlowStep()
        object SelectServer : CommissioningFlowStep()
        object CheckingCore : CommissioningFlowStep()
        object NotSupported : CommissioningFlowStep()
        object OpeningFrontend : CommissioningFlowStep()
        object Confirmation : CommissioningFlowStep()
        object Working : CommissioningFlowStep()
        object Success : CommissioningFlowStep()
        class Failure(val errorCode: Int? = null) : CommissioningFlowStep()
    }

    /** One-shot actions for the activity while the device is handed over to the frontend. */
    enum class HandoverEvent {
        /** Open the frontend, which takes over the device once it is loaded. */
        OPEN_FRONTEND,

        /** The frontend took over, nothing is left to do here. */
        FINISH,

        /** The frontend did not take over, continue here. */
        RETURN,
    }

    private val _handoverEvents = Channel<HandoverEvent>(Channel.BUFFERED)
    val handoverEvents: Flow<HandoverEvent> = _handoverEvents.receiveAsFlow()

    private var sharedDevice: MatterSharedDevice? = null
    private var handoverJob: Job? = null

    var step by mutableStateOf<CommissioningFlowStep>(CommissioningFlowStep.NotStarted)
        private set

    var serverId by mutableIntStateOf(0)
        private set

    var serverChooserItems by mutableStateOf<List<ServerChooserItem>>(emptyList())
        private set

    /**
     * Starts the flow for [device], or keeps the one in progress unless [isNewDevice].
     */
    fun checkSetup(isNewDevice: Boolean, device: MatterSharedDevice) {
        if (isNewDevice) handoverJob?.cancel()
        sharedDevice = device
        viewModelScope.launch {
            if (!isNewDevice && step != CommissioningFlowStep.NotStarted) {
                return@launch
            } else {
                step = CommissioningFlowStep.NotStarted
            }

            if (!serverManager.isRegistered()) {
                step = CommissioningFlowStep.NotRegistered
                return@launch
            }
            val servers = serverManager.servers()
            if (servers.size > 1) {
                step = CommissioningFlowStep.SelectServer
                serverChooserItemsUseCase(servers).collect { serverChooserItems = it }
            } else {
                serverManager.getServer()?.id?.let {
                    checkSupport(it)
                } ?: run {
                    step = CommissioningFlowStep.NotSupported
                }
            }
        }
    }

    fun checkSupport(id: Int) {
        viewModelScope.launch {
            val server = serverManager.getServer(id)
            if (server == null) {
                step = CommissioningFlowStep.NotSupported
                return@launch
            }

            serverId = id
            step = CommissioningFlowStep.CheckingCore

            val coreSupport = matterManager.coreSupportsCommissioning(id)
            val device = sharedDevice
            when {
                !coreSupport -> step = CommissioningFlowStep.NotSupported
                device != null && MatterAddDeviceMessage.isAvailable(server.version) -> handOver(id, device)
                else -> step = CommissioningFlowStep.Confirmation
            }
        }
    }

    /** Lets the frontend add the [device], falling back to the confirmation here if it does not take over. */
    private fun handOver(serverId: Int, device: MatterSharedDevice) {
        step = CommissioningFlowStep.OpeningFrontend
        handoverJob?.cancel()
        handoverJob = viewModelScope.launch {
            _handoverEvents.send(HandoverEvent.OPEN_FRONTEND)
            if (matterDeviceHandover.offer(serverId, device)) {
                _handoverEvents.send(HandoverEvent.FINISH)
            } else {
                Timber.w("The frontend did not take over the Matter device")
                step = CommissioningFlowStep.Confirmation
                _handoverEvents.send(HandoverEvent.RETURN)
            }
        }
    }

    fun syncThreadIfNecessary(): IntentSender? {
        step = CommissioningFlowStep.Working
        // The app used to sync Thread credentials here until commit 26a472a, but it was
        // (temporarily?) removed due to slowing down the Matter commissioning flow for the user
        // and limited usefulness of the result (because of API limitations)
        return null
    }

    fun onThreadPermissionResult(result: ActivityResult, code: String) {
        viewModelScope.launch {
            threadManager.sendThreadDatasetExportResult(result, serverId)
            commissionDeviceWithCode(code)
        }
    }

    fun commissionDeviceWithCode(code: String) {
        viewModelScope.launch {
            step = CommissioningFlowStep.Working

            val result = matterManager.commissionDevice(code, serverId)
            step =
                if (result?.success == true) {
                    CommissioningFlowStep.Success
                } else {
                    CommissioningFlowStep.Failure(result?.errorCode)
                }
        }
    }
}

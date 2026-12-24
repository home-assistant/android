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
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.settings.server.ServerChooserItem
import io.homeassistant.companion.android.settings.server.ServerChooserItemsUseCase
import io.homeassistant.companion.android.thread.ThreadManager
import javax.inject.Inject
import kotlinx.coroutines.launch

private const val DEVICE_PAGE_PATH = "/config/devices/device/"

@HiltViewModel
class MatterCommissioningViewModel @Inject constructor(
    private val matterManager: MatterManager,
    private val threadManager: ThreadManager,
    private val serverManager: ServerManager,
    private val serverChooserItemsUseCase: ServerChooserItemsUseCase,
    application: Application,
) : AndroidViewModel(application) {

    sealed class CommissioningFlowStep {
        object NotStarted : CommissioningFlowStep()
        object NotRegistered : CommissioningFlowStep()
        object SelectServer : CommissioningFlowStep()
        object CheckingCore : CommissioningFlowStep()
        object NotSupported : CommissioningFlowStep()
        object Confirmation : CommissioningFlowStep()
        object Working : CommissioningFlowStep()

        /** The device was commissioned. [deviceId] is `null` when the server did not return it. */
        data class Success(val deviceId: String? = null) : CommissioningFlowStep()
        class Failure(val errorCode: Int? = null) : CommissioningFlowStep()
    }

    var step by mutableStateOf<CommissioningFlowStep>(CommissioningFlowStep.NotStarted)
        private set

    var serverId by mutableIntStateOf(0)
        private set

    var serverChooserItems by mutableStateOf<List<ServerChooserItem>>(emptyList())
        private set

    /**
     * The frontend destination to open when leaving the flow: the page of the commissioned device
     * if known, otherwise the default dashboard.
     */
    val continueTarget: FrontendTarget
        get() = (step as? CommissioningFlowStep.Success)?.deviceId
            ?.let { FrontendTarget.Path("$DEVICE_PAGE_PATH$it") }
            ?: FrontendTarget.Default

    fun checkSetup(isNewDevice: Boolean) {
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
            step =
                if (coreSupport) {
                    CommissioningFlowStep.Confirmation
                } else {
                    CommissioningFlowStep.NotSupported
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
                    CommissioningFlowStep.Success(deviceId = result.deviceId)
                } else {
                    CommissioningFlowStep.Failure(result?.errorCode)
                }
        }
    }
}

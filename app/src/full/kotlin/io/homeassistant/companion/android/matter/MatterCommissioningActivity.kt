package io.homeassistant.companion.android.matter

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.home.matter.Matter
import com.google.android.gms.home.matter.commissioning.SharedDeviceData
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.launch.intentLaunchWithNavigateTo
import io.homeassistant.companion.android.util.enableEdgeToEdgeCompat
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.launch
import timber.log.Timber

/** Name Play Services uses for a device it has no name for. */
private const val GENERIC_DEVICE_NAME = "Matter Device"

/** Value of the numeric fields in [SharedDeviceData] that are not known. */
private const val UNSPECIFIED_ID = 0

@AndroidEntryPoint
class MatterCommissioningActivity : AppCompatActivity() {
    private val viewModel: MatterCommissioningViewModel by viewModels()
    private var deviceCode: String? = null
    private var deviceName by mutableStateOf<String?>(null)
    private var newMatterDevice = false

    private val threadPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            deviceCode?.let { viewModel.onThreadPermissionResult(result, it) }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdgeCompat()

        // Not bound to the started state, the frontend covers this activity while it takes over the device
        lifecycleScope.launch { viewModel.handoverEvents.collect(::onHandoverEvent) }

        setContent {
            HATheme {
                MatterCommissioningScreen(
                    step = viewModel.step,
                    deviceName = deviceName,
                    serverChooserItems = viewModel.serverChooserItems,
                    onSelectServer = viewModel::checkSupport,
                    onConfirmCommissioning = { startCommissioning() },
                    onClose = { finish() },
                    onContinue = { continueToApp(false) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (intent?.action == Matter.ACTION_COMMISSION_DEVICE) {
            try {
                val data = SharedDeviceData.fromIntent(intent)
                Timber.d(
                    """
                    Matter commissioning data:
                    device name: ${data.deviceName}
                    room name: ${data.roomName}
                    product id: ${data.productId}
                    vendor id: ${data.vendorId}
                    window expires: ${data.commissioningWindowExpirationMillis}
                    """.trimIndent(),
                )

                deviceName = data.deviceName
                deviceCode = data.manualPairingCode
                viewModel.checkSetup(newMatterDevice, data.toMatterSharedDevice())
                newMatterDevice = false
            } catch (e: SharedDeviceData.InvalidSharedDeviceDataException) {
                Timber.e("Received incomplete Matter commissioning data, launching webview")
                if (!newMatterDevice) continueToApp(true)
            }
        } else {
            Timber.d("No Matter commissioning data, launching webview")
            if (!newMatterDevice) continueToApp(true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Sent by this activity to return to the front, keep the device
        if (intent.action != Matter.ACTION_COMMISSION_DEVICE) return
        this.intent = intent // Data is handled by check in onResume()
        newMatterDevice = true
    }

    private fun startCommissioning() {
        lifecycleScope.launch {
            val threadIntent = viewModel.syncThreadIfNecessary()
            if (threadIntent != null) {
                threadPermissionLauncher.launch(IntentSenderRequest.Builder(threadIntent).build())
            } else {
                deviceCode?.let {
                    viewModel.commissionDeviceWithCode(it)
                }
            }
        }
    }

    private fun onHandoverEvent(event: MatterCommissioningViewModel.HandoverEvent) {
        when (event) {
            MatterCommissioningViewModel.HandoverEvent.OPEN_FRONTEND -> openApp()
            MatterCommissioningViewModel.HandoverEvent.FINISH -> finish()
            MatterCommissioningViewModel.HandoverEvent.RETURN -> startActivity(
                Intent(this, MatterCommissioningActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
    }

    private fun SharedDeviceData.toMatterSharedDevice(): MatterSharedDevice {
        // The expiration is based on the time since boot
        val remaining = (commissioningWindowExpirationMillis - SystemClock.elapsedRealtime()).milliseconds
        return MatterSharedDevice(
            code = manualPairingCode,
            name = deviceName.takeUnless { it.isBlank() || it == GENERIC_DEVICE_NAME },
            windowExpiration = TimeSource.Monotonic.markNow() + remaining,
            roomName = roomName?.takeUnless { it.isBlank() },
            vendorId = vendorId.takeUnless { it == UNSPECIFIED_ID },
            productId = productId.takeUnless { it == UNSPECIFIED_ID },
        )
    }

    private fun openApp() {
        // This activity has its own task, so NEW_TASK is needed to open the frontend in the main app task.
        // CLEAR_TOP makes sure the intent is delivered instead of only bringing that task to the front.
        startActivity(
            intentLaunchWithNavigateTo(FrontendTarget.Default, viewModel.serverId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    private fun continueToApp(hideTransition: Boolean) {
        openApp()
        finish()
        if (hideTransition) { // Disable activity start/stop animation
            overridePendingTransition(0, 0)
        }
    }
}

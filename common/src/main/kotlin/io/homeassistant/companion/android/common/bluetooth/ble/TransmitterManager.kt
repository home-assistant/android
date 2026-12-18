package io.homeassistant.companion.android.common.bluetooth.ble

import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.core.content.getSystemService
import io.homeassistant.companion.android.common.sensors.BluetoothSensorManager
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.altbeacon.beacon.Beacon
import org.altbeacon.beacon.BeaconParser
import org.altbeacon.beacon.BeaconTransmitter

object TransmitterManager {
    private val ADVERTISE_START_TIMEOUT = 10.seconds

    private var physicalTransmitter: BeaconTransmitter? = null
    private lateinit var beacon: Beacon

    /**
     * Test seam for the singleton's physical transmitter: lets tests install a fake
     * [BeaconTransmitter] and restore the previous one afterwards.
     */
    @VisibleForTesting
    internal var physicalTransmitterForTesting: BeaconTransmitter?
        get() = physicalTransmitter
        set(value) {
            physicalTransmitter = value
        }

    // Advertising callbacks arrive on binder threads and can fire long after the attempt
    // that submitted them timed out, was cancelled, or was stopped. Each submitted attempt
    // gets a generation; invalidating an attempt raises invalidatedThroughGeneration so its
    // late callback is recognised as stale and cannot resurrect transmitter state (or stop
    // a newer attempt's advertising). Guarded by this object's monitor: every access is
    // from a @Synchronized function.
    private var submittedGeneration = 0
    private var invalidatedThroughGeneration = 0

    private fun buildBeacon(haTransmitterI: IBeaconTransmitter): Beacon {
        val builder = Beacon.Builder()
        builder.setTxPower(haTransmitterI.measuredPowerSetting)
        builder.setId1(haTransmitterI.uuid)
        builder.setId2(haTransmitterI.major)
        builder.setId3(haTransmitterI.minor)
        builder.setManufacturer(haTransmitterI.manufacturer)
        beacon = builder.build()
        return beacon
    }

    private fun shouldStartTransmitting(haTransmitter: IBeaconTransmitter): Boolean {
        return validateInputs(haTransmitter) &&
            (
                physicalTransmitter?.isStarted != true ||
                    haTransmitter.restartRequired
                )
    }

    private fun validateInputs(haTransmitter: IBeaconTransmitter): Boolean {
        try {
            UUID.fromString(haTransmitter.uuid)
            if (haTransmitter.major.toInt() < 0 ||
                haTransmitter.major.toInt() > 65535 ||
                haTransmitter.minor.toInt() < 0 ||
                haTransmitter.minor.toInt() > 65535 ||
                haTransmitter.measuredPowerSetting >= 0
            ) {
                throw IllegalArgumentException("Invalid Major or Minor")
            }
        } catch (e: IllegalArgumentException) {
            stopTransmitting(haTransmitter)
            haTransmitter.state = "Invalid parameters, check UUID, Major and Minor, and Measured Power settings."
            return false
        }
        return true
    }

    @Synchronized
    fun startTransmitting(context: Context, haTransmitter: IBeaconTransmitter) {
        startTransmitting(context, haTransmitter, onResult = null)
    }

    /**
     * Starts transmitting and suspends until the advertising callback reports success or failure.
     *
     * Returns true if advertising started (or was already started), false otherwise. When the
     * transmitter is already started and no restart is required, or Bluetooth is off, there is
     * no new advertising request to wait for and this returns immediately. AltBeacon can return
     * from [BeaconTransmitter.startAdvertising] without ever invoking the [AdvertiseCallback]
     * when the BLE advertiser is unavailable, so the wait is bounded: on timeout the attempt
     * is invalidated, the transmitter is cleaned up and marked as unable to transmit, and
     * this returns false instead of suspending indefinitely while the caller holds its
     * restart lock. Invalidating the attempt (on timeout, cancellation, or
     * [stopTransmitting]) also means a callback that arrives late for it cannot change
     * transmitter state or stop a newer attempt's advertising.
     */
    suspend fun startTransmittingAndAwait(context: Context, haTransmitter: IBeaconTransmitter): Boolean {
        var generation: Int? = null
        val result = withTimeoutOrNull(ADVERTISE_START_TIMEOUT) {
            suspendCancellableCoroutine { continuation ->
                generation = startTransmitting(context, haTransmitter) { success ->
                    if (continuation.isActive) {
                        continuation.resume(success, null)
                    }
                }
                val submitted = generation
                if (submitted == null) {
                    if (continuation.isActive) {
                        // Already transmitting or Bluetooth off: no callback will fire.
                        continuation.resume(haTransmitter.transmitting, null)
                    }
                } else {
                    continuation.invokeOnCancellation {
                        invalidateAttempt(submitted, haTransmitter)
                    }
                }
            }
        }
        if (result != null) {
            return result
        }
        // The advertising callback never fired. Invalidate the attempt so a late callback
        // cannot resurrect the transmitter, clean up any advertising that did start, and
        // report a failed start.
        generation?.let { failAttempt(it, haTransmitter) }
        return false
    }

    /**
     * Invalidates the attempt with [generation] so its callback, if it ever arrives, is
     * ignored. Stops advertising only when no newer attempt has been submitted since, so a
     * newer attempt is never stopped. [stopTransmitting] only stops when the transmitter is
     * marked as transmitting, which a not-yet-started attempt is not, so stop directly here.
     */
    @Synchronized
    private fun invalidateAttempt(generation: Int, haTransmitter: IBeaconTransmitter) {
        invalidateAttemptLocked(generation, haTransmitter)
    }

    /**
     * Timeout cleanup, under the same monitor as the advertising callbacks so the state
     * write cannot interleave with a callback or clobber a newer attempt: the failed
     * state is only written when no newer attempt has been submitted since.
     */
    @Synchronized
    private fun failAttempt(generation: Int, haTransmitter: IBeaconTransmitter) {
        invalidateAttemptLocked(generation, haTransmitter)
        if (generation == submittedGeneration) {
            haTransmitter.transmitting = false
            haTransmitter.state = "Unable to transmit"
        }
    }

    private fun invalidateAttemptLocked(generation: Int, haTransmitter: IBeaconTransmitter) {
        if (generation > invalidatedThroughGeneration) {
            invalidatedThroughGeneration = generation
        }
        if (generation == submittedGeneration && physicalTransmitter?.isStarted == true) {
            physicalTransmitter?.stopAdvertising()
            haTransmitter.transmitting = false
        }
    }

    /**
     * Advertising success callback, serialized with timeout/cancellation/stop cleanup on
     * this object's monitor: the generation check and the state update are atomic, so a
     * callback that was current when checked cannot write state after cleanup ran. A
     * stale callback (its attempt timed out, was cancelled, or was stopped) changes no
     * state; it only cleans up advertising when no newer attempt has superseded it.
     */
    @Synchronized
    private fun onAdvertiseStartSuccess(
        generation: Int,
        haTransmitter: IBeaconTransmitter,
        onResult: ((Boolean) -> Unit)?,
    ) {
        if (!isCurrentAttemptLocked(generation)) return
        haTransmitter.transmitting = true
        haTransmitter.state = "Transmitting"
        onResult?.invoke(true)
    }

    /** Advertising failure callback; serialized like [onAdvertiseStartSuccess]. */
    @Synchronized
    private fun onAdvertiseStartFailure(
        generation: Int,
        errorCode: Int,
        haTransmitter: IBeaconTransmitter,
        onResult: ((Boolean) -> Unit)?,
    ) {
        if (!isCurrentAttemptLocked(generation)) return
        if (errorCode != AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED) {
            haTransmitter.uuid = ""
            haTransmitter.major = ""
            haTransmitter.minor = ""
            haTransmitter.state = "Unable to transmit"
            haTransmitter.transmitting = false
            onResult?.invoke(false)
        } else {
            haTransmitter.transmitting = true
            haTransmitter.state = "Transmitting"
            onResult?.invoke(true)
        }
    }

    private fun isCurrentAttemptLocked(generation: Int): Boolean {
        if (generation > invalidatedThroughGeneration) {
            return true
        }
        if (generation == submittedGeneration && physicalTransmitter?.isStarted == true) {
            physicalTransmitter?.stopAdvertising()
        }
        return false
    }

    /**
     * Starts transmitting. Returns the generation of the submitted advertising request (so
     * [onResult] will be invoked with the outcome unless the attempt is invalidated first),
     * or null when nothing was submitted because the transmitter is already started,
     * Bluetooth is off, or the inputs are invalid.
     */
    @Synchronized
    private fun startTransmitting(
        context: Context,
        haTransmitter: IBeaconTransmitter,
        onResult: ((Boolean) -> Unit)?,
    ): Int? {
        if (!shouldStartTransmitting(haTransmitter)) {
            return null
        }
        if (haTransmitter.restartRequired && physicalTransmitter != null) {
            stopTransmitting(haTransmitter)
        }
        val transmitter = physicalTransmitter ?: run {
            val parser = BeaconParser().setBeaconLayout(haTransmitter.beaconLayout)
            BeaconTransmitter(context, parser).also { physicalTransmitter = it }
        }
        val bluetoothAdapter = context.getSystemService<BluetoothManager>()?.adapter
        val bluetoothOn = bluetoothAdapter?.isEnabled == true
        return if (bluetoothOn && !transmitter.isStarted) {
            val beacon = buildBeacon(haTransmitter)
            transmitter.advertiseTxPowerLevel = getPowerLevel(haTransmitter)
            transmitter.advertiseMode = getAdvertiseMode(haTransmitter)
            val generation = ++submittedGeneration
            transmitter.startAdvertising(
                beacon,
                object : AdvertiseCallback() {
                    override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                        onAdvertiseStartSuccess(generation, haTransmitter, onResult)
                    }

                    override fun onStartFailure(errorCode: Int) {
                        onAdvertiseStartFailure(generation, errorCode, haTransmitter, onResult)
                    }
                },
            )
            generation
        } else {
            if (!bluetoothOn) {
                stopTransmitting(haTransmitter)
            }
            null
        }
    }

    private fun getAdvertiseMode(haTransmitter: IBeaconTransmitter) = when (haTransmitter.advertiseModeSetting) {
        BluetoothSensorManager.BLE_ADVERTISE_LOW_LATENCY -> AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
        BluetoothSensorManager.BLE_ADVERTISE_BALANCED -> AdvertiseSettings.ADVERTISE_MODE_BALANCED
        // explicit for code readability
        BluetoothSensorManager.BLE_ADVERTISE_LOW_POWER -> AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
        else -> AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
    }

    private fun getPowerLevel(haTransmitter: IBeaconTransmitter) = when (haTransmitter.transmitPowerSetting) {
        BluetoothSensorManager.BLE_TRANSMIT_HIGH -> AdvertiseSettings.ADVERTISE_TX_POWER_HIGH
        BluetoothSensorManager.BLE_TRANSMIT_MEDIUM -> AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM
        BluetoothSensorManager.BLE_TRANSMIT_LOW -> AdvertiseSettings.ADVERTISE_TX_POWER_LOW
        else -> AdvertiseSettings.ADVERTISE_TX_POWER_ULTRA_LOW
    }

    @Synchronized
    fun stopTransmitting(haTransmitter: IBeaconTransmitter) {
        // Invalidate any in-flight attempt so its late callback cannot resurrect state
        // after this stop.
        invalidatedThroughGeneration = submittedGeneration
        if (haTransmitter.transmitting && physicalTransmitter?.isStarted == true) {
            physicalTransmitter?.stopAdvertising()
        }
        haTransmitter.transmitting = false
        haTransmitter.state = "Stopped"
    }
}

package io.homeassistant.companion.android.common.bluetooth.ble

import android.bluetooth.le.AdvertiseCallback

/**
 * Coordinates in-flight BLE advertising attempts for [TransmitterManager].
 *
 * Advertising callbacks arrive on binder threads and can fire long after the attempt
 * that submitted them timed out, was cancelled, or was stopped. Each submitted attempt
 * gets a generation; invalidating an attempt raises the invalidated watermark so its
 * late callback is recognised as stale and cannot resurrect transmitter state (or stop
 * a newer attempt's advertising).
 *
 * The generation check and the resulting state update run under this object's monitor,
 * serialized with invalidation, so a callback that was current when checked cannot
 * write state after cleanup ran. Monitor locking is deliberate here: the callbacks are
 * non-suspending platform callbacks, so a coroutine Mutex cannot be acquired in them.
 */
internal class AdvertiseAttemptCoordinator {
    private var submittedGeneration = 0
    private var invalidatedThroughGeneration = 0

    /** Returns the generation for a newly submitted advertising attempt. */
    @Synchronized
    fun nextGeneration(): Int = ++submittedGeneration

    /**
     * Invalidates the attempt with [generation] so its callback, if it ever arrives, is
     * ignored. [ifLatest] runs under the monitor only when no newer attempt has been
     * submitted since, so cleanup and state writes never clobber a newer attempt.
     */
    @Synchronized
    fun invalidate(generation: Int, ifLatest: () -> Unit) {
        if (generation > invalidatedThroughGeneration) {
            invalidatedThroughGeneration = generation
        }
        if (generation == submittedGeneration) {
            ifLatest()
        }
    }

    /** Invalidates every attempt submitted so far, e.g. when transmitting is stopped. */
    @Synchronized
    fun invalidateAll() {
        invalidatedThroughGeneration = submittedGeneration
    }

    /**
     * Advertising success callback for the attempt with [generation]. A stale callback
     * changes no state, but [stopAdvertising] always runs for it: the attempt's own
     * advertiser may have started late and must not keep broadcasting, even when a
     * newer attempt has superseded it.
     */
    @Synchronized
    fun onStartSuccess(
        generation: Int,
        haTransmitter: IBeaconTransmitter,
        onResult: ((Boolean) -> Unit)?,
        stopAdvertising: () -> Unit,
    ) {
        if (!isCurrentLocked(generation, stopAdvertising)) return
        haTransmitter.transmitting = true
        haTransmitter.state = "Transmitting"
        onResult?.invoke(true)
    }

    /** Advertising failure callback; serialized like [onStartSuccess]. */
    @Synchronized
    fun onStartFailure(
        generation: Int,
        errorCode: Int,
        haTransmitter: IBeaconTransmitter,
        onResult: ((Boolean) -> Unit)?,
        stopAdvertising: () -> Unit,
    ) {
        if (!isCurrentLocked(generation, stopAdvertising)) return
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

    private fun isCurrentLocked(generation: Int, stopAdvertising: () -> Unit): Boolean {
        if (generation > invalidatedThroughGeneration) {
            return true
        }
        stopAdvertising()
        return false
    }
}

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
 * This class holds no lock of its own: every method must be called while holding
 * [TransmitterManager]'s monitor, the single lock that also serializes transmitter
 * creation, replacement, and cleanup. That keeps the generation check, the state
 * update, and the physical transmitter reference atomic with each other. Monitor
 * locking is deliberate: the callbacks are non-suspending platform callbacks, so a
 * coroutine Mutex cannot be acquired in them.
 */
internal class AdvertiseAttemptCoordinator {
    private var submittedGeneration = 0
    private var invalidatedThroughGeneration = 0
    private var pendingGeneration: Int? = null

    /** Whether a submitted attempt is still awaiting its advertising callback. */
    fun hasPendingAttempt(): Boolean = pendingGeneration != null

    /**
     * Returns the generation for a newly submitted advertising attempt. A previous
     * attempt that is still pending is invalidated first, so a caller that submits
     * twice without invalidating cannot leave two attempts able to write state.
     */
    fun nextGeneration(): Int {
        pendingGeneration?.let { pending ->
            if (pending > invalidatedThroughGeneration) {
                invalidatedThroughGeneration = pending
            }
        }
        submittedGeneration++
        pendingGeneration = submittedGeneration
        return submittedGeneration
    }

    /**
     * Invalidates the attempt with [generation] so its callback, if it ever arrives, is
     * ignored. [ifLatest] runs only when no newer attempt has been
     * submitted since, so cleanup and state writes never clobber a newer attempt.
     */
    fun invalidate(generation: Int, ifLatest: () -> Unit) {
        if (generation > invalidatedThroughGeneration) {
            invalidatedThroughGeneration = generation
        }
        if (pendingGeneration == generation) {
            pendingGeneration = null
        }
        if (generation == submittedGeneration) {
            ifLatest()
        }
    }

    /** Invalidates every attempt submitted so far, e.g. when transmitting is stopped. */
    fun invalidateAll() {
        invalidatedThroughGeneration = submittedGeneration
        pendingGeneration = null
    }

    /**
     * Advertising success callback for the attempt with [generation]. A stale callback
     * changes no state, but [stopAdvertising] always runs for it: the attempt's own
     * advertiser may have started late and must not keep broadcasting, even when a
     * newer attempt has superseded it.
     */
    fun onStartSuccess(
        generation: Int,
        haTransmitter: IBeaconTransmitter,
        onResult: ((Boolean) -> Unit)?,
        stopAdvertising: () -> Unit,
    ) {
        if (!isCurrent(generation, stopAdvertising)) return
        pendingGeneration = null
        haTransmitter.transmitting = true
        haTransmitter.state = "Transmitting"
        onResult?.invoke(true)
    }

    /** Advertising failure callback; serialized like [onStartSuccess]. */
    fun onStartFailure(
        generation: Int,
        errorCode: Int,
        haTransmitter: IBeaconTransmitter,
        onResult: ((Boolean) -> Unit)?,
        stopAdvertising: () -> Unit,
    ) {
        if (!isCurrent(generation, stopAdvertising)) return
        pendingGeneration = null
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

    private fun isCurrent(generation: Int, stopAdvertising: () -> Unit): Boolean {
        if (generation > invalidatedThroughGeneration) {
            return true
        }
        stopAdvertising()
        return false
    }
}

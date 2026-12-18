package io.homeassistant.companion.android.common.bluetooth.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.content.Context
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.test.runTest
import org.altbeacon.beacon.BeaconTransmitter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class TransmitterManagerTest {

    @Test
    fun `Given a start that times out when success arrives after a stop then state stays stopped`() = runTest {
        val callbackSlot = slot<AdvertiseCallback>()
        val physicalTransmitter = mockk<BeaconTransmitter>(relaxed = true) {
            every { isStarted } returns false
            every { startAdvertising(any(), capture(callbackSlot)) } just Runs
        }
        val context = mockk<Context>(relaxed = true) {
            every { getSystemService(BluetoothManager::class.java) } returns mockk<BluetoothManager> {
                every { adapter } returns mockk<BluetoothAdapter> {
                    every { isEnabled } returns true
                }
            }
        }
        val haTransmitter = IBeaconTransmitter(
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            major = "1",
            minor = "2",
            state = "",
            transmitPowerSetting = "low",
            measuredPowerSetting = -59,
            advertiseModeSetting = "lowPower",
        )

        val original = TransmitterManager.physicalTransmitterForTesting
        TransmitterManager.physicalTransmitterForTesting = physicalTransmitter
        try {
            // The advertising callback is never delivered, so the bounded wait times out
            // (runTest advances virtual time past the timeout).
            val started = TransmitterManager.startTransmittingAndAwait(context, haTransmitter)

            assertFalse(started)
            assertFalse(haTransmitter.transmitting)
            assertEquals("Unable to transmit", haTransmitter.state)

            // A subsequent reconciliation stops the transmitter, then the timed-out
            // attempt's success callback finally arrives. It must not resurrect state.
            TransmitterManager.stopTransmitting(haTransmitter)
            callbackSlot.captured.onStartSuccess(mockk(relaxed = true))

            assertFalse(haTransmitter.transmitting)
            assertEquals("Stopped", haTransmitter.state)
        } finally {
            TransmitterManager.physicalTransmitterForTesting = original
        }
    }

    @Test
    fun `Given a success callback racing a stop then state is never half-updated`() {
        val callbackSlot = slot<AdvertiseCallback>()
        val physicalTransmitter = mockk<BeaconTransmitter>(relaxed = true) {
            every { isStarted } returns false
            every { startAdvertising(any(), capture(callbackSlot)) } just Runs
        }
        val context = mockk<Context>(relaxed = true) {
            every { getSystemService(BluetoothManager::class.java) } returns mockk<BluetoothManager> {
                every { adapter } returns mockk<BluetoothAdapter> {
                    every { isEnabled } returns true
                }
            }
        }
        val original = TransmitterManager.physicalTransmitterForTesting
        TransmitterManager.physicalTransmitterForTesting = physicalTransmitter
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(50) {
                val haTransmitter = IBeaconTransmitter(
                    uuid = "123e4567-e89b-12d3-a456-426614174000",
                    major = "1",
                    minor = "2",
                    state = "",
                    transmitPowerSetting = "low",
                    measuredPowerSetting = -59,
                    advertiseModeSetting = "lowPower",
                )
                TransmitterManager.startTransmitting(context, haTransmitter)
                val callback = callbackSlot.captured

                // Release the advertising success callback and a stop at the same time.
                // Whichever wins, the generation check and the state update must be
                // atomic with the stop cleanup: never transmitting-but-Stopped or
                // stopped-but-Transmitting.
                val gate = CountDownLatch(1)
                val success = executor.submit {
                    gate.await()
                    callback.onStartSuccess(mockk(relaxed = true))
                }
                val stop = executor.submit {
                    gate.await()
                    TransmitterManager.stopTransmitting(haTransmitter)
                }
                gate.countDown()
                success.get()
                stop.get()

                assertEquals(haTransmitter.transmitting, haTransmitter.state == "Transmitting")
            }
        } finally {
            executor.shutdownNow()
            TransmitterManager.physicalTransmitterForTesting = original
        }
    }
}

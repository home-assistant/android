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

        // TransmitterManager is a singleton with a lateinit physical transmitter; swap in
        // the mock for this test and restore whatever was there afterwards.
        val field = TransmitterManager::class.java.getDeclaredField("physicalTransmitter")
        field.isAccessible = true
        val original = field.get(TransmitterManager)
        field.set(TransmitterManager, physicalTransmitter)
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
            field.set(TransmitterManager, original)
        }
    }
}

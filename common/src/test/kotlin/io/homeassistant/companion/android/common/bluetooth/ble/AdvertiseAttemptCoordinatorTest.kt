package io.homeassistant.companion.android.common.bluetooth.ble

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdvertiseAttemptCoordinatorTest {

    private fun haTransmitter() = IBeaconTransmitter(
        uuid = "123e4567-e89b-12d3-a456-426614174000",
        major = "1",
        minor = "2",
        state = "",
        transmitPowerSetting = "low",
        measuredPowerSetting = -59,
        advertiseModeSetting = "lowPower",
    )

    @Test
    fun `Given a pending attempt when a second is submitted then the first is stale`() {
        val coordinator = AdvertiseAttemptCoordinator()
        val haTransmitter = haTransmitter()
        var staleStops = 0

        val first = coordinator.nextGeneration()
        assertTrue(coordinator.hasPendingAttempt())

        // Double-submit without invalidating the first attempt.
        val second = coordinator.nextGeneration()
        assertTrue(coordinator.hasPendingAttempt())

        // The superseded attempt's late success changes no state and stops only
        // its own advertiser.
        coordinator.onStartSuccess(first, haTransmitter, onResult = null) { staleStops++ }
        assertEquals(1, staleStops)
        assertFalse(haTransmitter.transmitting)
        assertEquals("", haTransmitter.state)
        assertTrue(coordinator.hasPendingAttempt())

        // The current attempt still applies and clears the pending state.
        coordinator.onStartSuccess(second, haTransmitter, onResult = null) { staleStops++ }
        assertEquals(1, staleStops)
        assertTrue(haTransmitter.transmitting)
        assertEquals("Transmitting", haTransmitter.state)
        assertFalse(coordinator.hasPendingAttempt())
    }

    @Test
    fun `Given a completed attempt when a second is submitted then nothing is pending between`() {
        val coordinator = AdvertiseAttemptCoordinator()
        val haTransmitter = haTransmitter()

        val first = coordinator.nextGeneration()
        coordinator.onStartSuccess(first, haTransmitter, onResult = null) {}
        assertFalse(coordinator.hasPendingAttempt())

        coordinator.nextGeneration()
        assertTrue(coordinator.hasPendingAttempt())

        coordinator.invalidateAll()
        assertFalse(coordinator.hasPendingAttempt())
    }
}

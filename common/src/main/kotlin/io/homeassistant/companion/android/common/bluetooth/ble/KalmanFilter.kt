package io.homeassistant.companion.android.common.bluetooth.ble

import androidx.annotation.Keep
import kotlin.math.pow
import org.altbeacon.beacon.service.RssiFilter

/**
 * RSSI filter given to the beacon library through `BeaconManager.setRssiFilterImplClass`.
 *
 * The library instantiates it by reflection, so the constructor has no caller R8 can see and needs
 * [Keep]. Without it the library silently falls back to its own filter.
 */
internal class KalmanFilter @Keep constructor() : RssiFilter {
    companion object {
        var maxIterations = 10
        var rssiMultiplier: Double = 1.05
    }

    private var predictedValue: Double = 0.0
    private var numIterations: Int = 0

    override fun addMeasurement(rssi: Int) {
        if (numIterations == 0) {
            predictedValue = rssi.toDouble()
        }
        if (numIterations < maxIterations) {
            numIterations++
        } else {
            numIterations = maxIterations
        }

        val delta: Double = rssi.toDouble() - predictedValue
        val gain: Double = 1.0 / (rssiMultiplier.pow(kotlin.math.abs(rssi.toDouble())) + numIterations)
        predictedValue += gain * delta
    }

    override fun noMeasurementsAvailable(): Boolean {
        return numIterations == 0
    }

    override fun calculateRssi(): Double {
        return predictedValue
    }

    override fun getMeasurementCount(): Int {
        return numIterations
    }
}

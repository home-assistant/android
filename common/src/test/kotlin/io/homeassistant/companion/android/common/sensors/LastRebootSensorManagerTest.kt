package io.homeassistant.companion.android.common.sensors

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.database.sensor.Sensor
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.mockk
import io.mockk.slot
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val ISO_8601_UTC = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$")
private const val SERVER_ID = 1

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class LastRebootSensorManagerTest {

    private val sensorRepository: SensorRepository = mockk()
    private val updatedSensor = slot<Sensor>()
    private val defaultLocale = Locale.getDefault()

    @Before
    fun setUp() {
        val sensorId = LastRebootSensorManager.lastRebootSensor.id
        coEvery { sensorRepository.get(sensorId) } returns listOf(
            Sensor(id = sensorId, serverId = SERVER_ID, enabled = true, state = ""),
        )
        coEvery { sensorRepository.getFull(sensorId) } returns emptyMap()
        coEvery { sensorRepository.getSettings(sensorId) } returns
            LastRebootSensorManager.lastRebootSensor.settings.map {
                SensorSetting(sensorId = sensorId, name = it.name, value = it.defaultValue, valueType = it.type)
            }
        coJustRun { sensorRepository.update(capture(updatedSensor)) }
        coJustRun { sensorRepository.replaceAllAttributes(any(), any()) }
    }

    @After
    fun tearDown() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun `Given a locale with non latin digits when updating the last reboot then the timestamp uses ISO 8601 digits`() = runTest {
        Locale.setDefault(Locale.forLanguageTag("fa-IR"))

        LastRebootSensorManager(ApplicationProvider.getApplicationContext(), sensorRepository, mockk())
            .requestSensorUpdate()

        val state = updatedSensor.captured.state
        assertTrue("Unexpected timestamp $state", ISO_8601_UTC.matches(state))
    }
}

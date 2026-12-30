package io.homeassistant.companion.android.common.sensors

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.database.sensor.Attribute
import io.homeassistant.companion.android.database.sensor.Sensor
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.mockk
import io.mockk.slot
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val SERVER_ID = 1
private const val TIME_MILLISECONDS_ATTRIBUTE = "Time in Milliseconds"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class LastRebootSensorManagerTest {

    private val sensorRepository: SensorRepository = mockk()
    private val updatedSensor = slot<Sensor>()
    private val updatedAttributes = slot<List<Attribute>>()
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
        coJustRun { sensorRepository.replaceAllAttributes(any(), capture(updatedAttributes)) }
    }

    @After
    fun tearDown() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun `Given a locale with latin digits when updating the last reboot then the timestamp is ISO 8601`() = runTest {
        assertLastRebootStateInLocale(Locale.US)
    }

    @Test
    fun `Given a non English locale with latin digits when updating the last reboot then the timestamp is ISO 8601`() = runTest {
        assertLastRebootStateInLocale(Locale.GERMANY)
    }

    @Test
    fun `Given a locale with non latin digits when updating the last reboot then the timestamp uses ISO 8601 digits`() = runTest {
        assertLastRebootStateInLocale(Locale.forLanguageTag("fa-IR"))
    }

    @Test
    fun `Given a Thai locale with Thai digits when updating the last reboot then the timestamp uses ISO 8601 digits and the Gregorian year`() = runTest {
        assertLastRebootStateInLocale(Locale.forLanguageTag("th-TH-u-nu-thai"))
    }

    private suspend fun assertLastRebootStateInLocale(locale: Locale) {
        Locale.setDefault(locale)

        LastRebootSensorManager(ApplicationProvider.getApplicationContext(), sensorRepository, mockk())
            .requestSensorUpdate()

        // The sensor reads the wall clock, so compare with the reboot time it reports as an attribute
        val rebootMillis = updatedAttributes.captured.single { it.name == TIME_MILLISECONDS_ATTRIBUTE }.value.toLong()
        val expected = Instant.ofEpochMilli(rebootMillis).truncatedTo(ChronoUnit.SECONDS).toString()
        assertEquals(expected, updatedSensor.captured.state)
    }
}

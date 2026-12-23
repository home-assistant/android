package io.homeassistant.companion.android.common.sensors

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 2023-11-14T22:13:20Z
private const val TRIGGER_TIME_MILLIS = 1_700_000_000_000L
private const val SERVER_ID = 1

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class NextAlarmManagerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sensorRepository: SensorRepository = mockk()
    private val updatedSensor = slot<Sensor>()
    private val defaultLocale = Locale.getDefault()

    @Before
    fun setUp() {
        coEvery { sensorRepository.get(NextAlarmManager.nextAlarm.id) } returns listOf(
            Sensor(id = NextAlarmManager.nextAlarm.id, serverId = SERVER_ID, enabled = true, state = ""),
        )
        coEvery { sensorRepository.getSettings(NextAlarmManager.nextAlarm.id) } returns
            NextAlarmManager.nextAlarm.settings.map {
                SensorSetting(
                    sensorId = NextAlarmManager.nextAlarm.id,
                    name = it.name,
                    value = it.defaultValue,
                    valueType = it.type,
                )
            }
        coJustRun { sensorRepository.update(capture(updatedSensor)) }
        coJustRun { sensorRepository.replaceAllAttributes(any(), any()) }
    }

    @After
    fun tearDown() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun `Given a locale with latin digits when updating the next alarm then the timestamp is ISO 8601`() = runTest {
        assertNextAlarmStateInLocale(Locale.US)
    }

    @Test
    fun `Given a non English locale with latin digits when updating the next alarm then the timestamp is ISO 8601`() = runTest {
        assertNextAlarmStateInLocale(Locale.GERMANY)
    }

    @Test
    fun `Given a locale with non latin digits when updating the next alarm then the timestamp uses ISO 8601 digits`() = runTest {
        assertNextAlarmStateInLocale(Locale.forLanguageTag("ar-EG"))
    }

    @Test
    fun `Given a Thai locale with Thai digits when updating the next alarm then the timestamp uses ISO 8601 digits and the Gregorian year`() = runTest {
        assertNextAlarmStateInLocale(Locale.forLanguageTag("th-TH-u-nu-thai"))
    }

    private suspend fun assertNextAlarmStateInLocale(locale: Locale) {
        Locale.setDefault(locale)
        scheduleAlarm(TRIGGER_TIME_MILLIS)

        NextAlarmManager(context, sensorRepository, mockk()).requestSensorUpdate()

        assertEquals("2023-11-14T22:13:20.000Z", updatedSensor.captured.state)
    }

    private fun scheduleAlarm(triggerTime: Long) {
        val showIntent = PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        context.getSystemService(AlarmManager::class.java).setAlarmClock(
            AlarmManager.AlarmClockInfo(triggerTime, showIntent),
            showIntent,
        )
    }
}

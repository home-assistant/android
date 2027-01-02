package io.homeassistant.companion.android.sensors

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.gms.location.LocationServices
import io.homeassistant.companion.android.common.notifications.DeviceCommandData
import io.homeassistant.companion.android.common.sensors.SensorManager.BasicSensor.Setting
import io.homeassistant.companion.android.common.sensors.SensorRepository
import io.homeassistant.companion.android.common.util.DisabledLocationHandler
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.database.sensor.Sensor
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.homeassistant.companion.android.database.sensor.SensorSettingType
import io.homeassistant.companion.android.location.HighAccuracyLocationService
import io.homeassistant.companion.android.notifications.MessagingManager
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LocationSensorManagerTest {

    @Test
    fun `Given background location sensor when inspected then its settings are declared`() {
        assertEquals(
            listOf(
                Setting.Options("location_send_as", "exact", entries = listOf("exact", "zone_only")),
                Setting.Number("location_minimum_accuracy", 200),
                Setting.Toggle("location_ham_enabled", default = false),
                Setting.Number("location_ham_update_interval", 5),
                Setting.BluetoothDevices("location_ham_only_bt_dev"),
                Setting.Zones("location_ham_only_enter_zone"),
                Setting.Toggle("location_ham_zone_bt_combined", default = false),
                Setting.Number("location_ham_trigger_range", 300),
            ),
            LocationSensorManager.backgroundLocation.settings,
        )
    }

    @Test
    fun `Given zone location sensor when inspected then minimum accuracy setting is declared`() {
        assertEquals(
            listOf(Setting.Number("location_minimum_accuracy", 200)),
            LocationSensorManager.zoneLocation.settings,
        )
    }

    @Test
    fun `Given accurate location sensor when inspected then its settings are declared`() {
        assertEquals(
            listOf(
                Setting.Number("location_minimum_accuracy", 200),
                Setting.Number("location_minimum_time_updates", 60000),
                Setting.Toggle("location_include_sensor_update", default = false),
            ),
            LocationSensorManager.singleAccurateLocation.settings,
        )
    }

    private val settingValues = ConcurrentHashMap(mapOf("location_ham_enabled" to "true"))

    @AfterEach
    fun tearDown() {
        unmockkObject(HighAccuracyLocationService.Companion, SensorReceiver.Companion, DisabledLocationHandler)
        unmockkStatic(PendingIntent::class, LocationServices::class)
    }

    @Test
    fun `Given high accuracy mode without location when sensors update then service restarts only after the grace period`() = runTest {
        mockHighAccuracyService(isLocationEnabled = true)
        val clock = FakeClock()
        val manager = createManagerWithHighAccuracyMode(clock)

        manager.requestSensorUpdate()
        clock.currentInstant += 30.seconds
        manager.requestSensorUpdate()

        verify(exactly = 1) { HighAccuracyLocationService.startService(any(), any()) }

        clock.currentInstant += 1.minutes
        manager.requestSensorUpdate()

        verify(exactly = 2) { HighAccuracyLocationService.startService(any(), any()) }
    }

    @Test
    fun `Given location turned off when sensors update then service starts only once location is back on`() = runTest {
        mockHighAccuracyService(isLocationEnabled = false)
        val manager = createManagerWithHighAccuracyMode(FakeClock())

        manager.requestSensorUpdate()

        verify(exactly = 0) { HighAccuracyLocationService.startService(any(), any()) }
        val highAccuracyId = LocationSensorManager.highAccuracyMode.id
        coVerify { manager.sensorRepository.update(match { it.id == highAccuracyId && it.state == "false" }) }
        coVerify(exactly = 0) {
            manager.sensorRepository.update(match { it.id == highAccuracyId && it.state == "true" })
        }

        every { DisabledLocationHandler.isLocationEnabled(any()) } returns true
        manager.requestSensorUpdate()

        verify(exactly = 1) { HighAccuracyLocationService.startService(any(), any()) }
    }

    @Test
    fun `Given service just started when location is turned off and on then service follows without waiting`() = runTest {
        mockHighAccuracyService(isLocationEnabled = true)
        val manager = createManagerWithHighAccuracyMode(FakeClock())
        manager.requestSensorUpdate()
        clearMocks(HighAccuracyLocationService.Companion, SensorReceiver.Companion, answers = false)

        every { DisabledLocationHandler.isLocationEnabled(any()) } returns false
        repeat(2) { manager.requestSensorUpdate() }

        verify(exactly = 1) { HighAccuracyLocationService.stopService(any()) }
        // Sends the new state of the sensor, only when it changes
        verify(exactly = 1) { SensorReceiver.updateAllSensors(any()) }

        every { DisabledLocationHandler.isLocationEnabled(any()) } returns true
        manager.requestSensorUpdate()

        verify(exactly = 1) { HighAccuracyLocationService.startService(any(), any()) }
    }

    @Test
    fun `Given location turned off when update interval changes then service is stopped instead of restarted`() = runTest {
        mockHighAccuracyService(isLocationEnabled = true)
        val manager = createManagerWithHighAccuracyMode(FakeClock())
        manager.requestSensorUpdate()
        clearMocks(HighAccuracyLocationService.Companion, answers = false)

        every { DisabledLocationHandler.isLocationEnabled(any()) } returns false
        settingValues["location_ham_update_interval"] = "10"
        manager.requestSensorUpdate()

        verify(exactly = 0) { HighAccuracyLocationService.restartService(any(), any()) }
        verify(exactly = 1) { HighAccuracyLocationService.stopService(any()) }
    }

    @Test
    fun `Given service being restarted when sensors update again then the update waits for the restart`() = runTest {
        mockHighAccuracyService(isLocationEnabled = true)
        val clock = FakeClock()
        val manager = createManagerWithHighAccuracyMode(clock)
        manager.requestSensorUpdate()
        clearMocks(HighAccuracyLocationService.Companion, DisabledLocationHandler, answers = false)
        val stopping = CompletableDeferred<Unit>()
        val finishStop = CompletableDeferred<Unit>()
        coEvery { manager.sensorRepository.update(match { it.state == "false" }) } coAnswers {
            stopping.complete(Unit)
            finishStop.await()
        }

        clock.currentInstant += 2.minutes
        val restart = launch { manager.requestSensorUpdate() }
        stopping.await()
        val overlappingUpdate = launch { manager.requestSensorUpdate() }
        runCurrent()

        // Checked when deciding whether to start the service
        verify(exactly = 0) { DisabledLocationHandler.isLocationEnabled(any()) }

        finishStop.complete(Unit)
        joinAll(restart, overlappingUpdate)

        verifyOrder {
            HighAccuracyLocationService.stopService(any())
            HighAccuracyLocationService.startService(any(), any())
        }
        verify(exactly = 1) { HighAccuracyLocationService.startService(any(), any()) }
    }

    @Test
    fun `Given restart ignored when update interval changed then it is retried at the next updates until accepted`() = runTest {
        mockHighAccuracyService(isLocationEnabled = true)
        val manager = createManagerWithHighAccuracyMode(FakeClock())
        manager.requestSensorUpdate()
        clearMocks(SensorReceiver.Companion, answers = false)

        every { HighAccuracyLocationService.restartService(any(), any()) } returns false
        settingValues["location_ham_update_interval"] = "10"
        manager.requestSensorUpdate()

        verify(exactly = 1) { HighAccuracyLocationService.restartService(any(), 10) }
        // It would trigger a retry right away, over and over until the service is ready
        verify(exactly = 0) { SensorReceiver.updateAllSensors(any()) }

        every { HighAccuracyLocationService.restartService(any(), any()) } returns true
        repeat(2) { manager.requestSensorUpdate() }

        verify(exactly = 2) { HighAccuracyLocationService.restartService(any(), 10) }
    }

    @Test
    fun `Given interval command when received then service restarts only if the interval changed`() = runTest {
        mockHighAccuracyService(isLocationEnabled = true)
        val manager = createManagerWithHighAccuracyMode(FakeClock(), sensorWorkerScope = this)
        manager.requestSensorUpdate()

        manager.receiveCommand(MessagingManager.HIGH_ACCURACY_SET_UPDATE_INTERVAL).join()
        verify(exactly = 0) { HighAccuracyLocationService.restartService(any(), any()) }

        settingValues["location_ham_update_interval"] = "10"
        manager.receiveCommand(MessagingManager.HIGH_ACCURACY_SET_UPDATE_INTERVAL).join()
        verify(exactly = 1) { HighAccuracyLocationService.restartService(any(), 10) }
    }

    @Test
    fun `Given location turned off when interval command received then service is stopped instead of restarted`() = runTest {
        mockHighAccuracyService(isLocationEnabled = true)
        val manager = createManagerWithHighAccuracyMode(FakeClock(), sensorWorkerScope = this)
        manager.requestSensorUpdate()
        clearMocks(HighAccuracyLocationService.Companion, answers = false)

        every { DisabledLocationHandler.isLocationEnabled(any()) } returns false
        settingValues["location_ham_update_interval"] = "10"
        manager.receiveCommand(MessagingManager.HIGH_ACCURACY_SET_UPDATE_INTERVAL).join()

        verify(exactly = 0) { HighAccuracyLocationService.restartService(any(), any()) }
        verify(exactly = 1) { HighAccuracyLocationService.stopService(any()) }
    }

    @Test
    fun `Given service being turned off when interval command received then service is not restarted`() = runTest {
        mockHighAccuracyService(isLocationEnabled = true)
        val manager = createManagerWithHighAccuracyMode(FakeClock(), sensorWorkerScope = this)
        manager.requestSensorUpdate()
        clearMocks(HighAccuracyLocationService.Companion, answers = false)
        val stopping = CompletableDeferred<Unit>()
        val finishStop = CompletableDeferred<Unit>()
        val sensorRepository = manager.sensorRepository
        coEvery { sensorRepository.update(match { it.state == "false" }) } coAnswers {
            stopping.complete(Unit)
            finishStop.await()
        }

        val turnOff = manager.receiveCommand(DeviceCommandData.TURN_OFF)
        stopping.await()
        settingValues["location_ham_update_interval"] = "10"
        val changeInterval = manager.receiveCommand(MessagingManager.HIGH_ACCURACY_SET_UPDATE_INTERVAL)
        runCurrent()
        finishStop.complete(Unit)
        joinAll(turnOff, changeInterval)

        verify { HighAccuracyLocationService.stopService(any()) }
        verify(exactly = 0) { HighAccuracyLocationService.restartService(any(), any()) }
        verify(exactly = 0) { HighAccuracyLocationService.startService(any(), any()) }
    }

    /** Returns the [Job] handling the command in the [LocationSensorManager.sensorWorkerScope]. */
    private fun LocationSensorManager.receiveCommand(command: String): Job {
        val intent = mockk<Intent> {
            every { action } returns LocationSensorManager.ACTION_FORCE_HIGH_ACCURACY
            every { extras } returns mockk { every { getString("command") } returns command }
        }
        onReceive(intent)
        return sensorWorkerScope.coroutineContext.job.children.last()
    }

    private fun mockHighAccuracyService(isLocationEnabled: Boolean) {
        SdkVersion.sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        mockkObject(HighAccuracyLocationService.Companion, SensorReceiver.Companion, DisabledLocationHandler)
        every { HighAccuracyLocationService.startService(any(), any()) } just runs
        every { HighAccuracyLocationService.stopService(any()) } just runs
        every { HighAccuracyLocationService.restartService(any(), any()) } returns true
        every { SensorReceiver.updateAllSensors(any()) } just runs
        every { DisabledLocationHandler.isLocationEnabled(any()) } returns isLocationEnabled

        mockkStatic(PendingIntent::class, LocationServices::class)
        every { PendingIntent.getBroadcast(any(), any(), any(), any()) } returns mockk()
        every { LocationServices.getFusedLocationProviderClient(any<Context>()) } returns mockk(relaxed = true)
    }

    private fun createManagerWithHighAccuracyMode(
        clock: FakeClock,
        sensorWorkerScope: CoroutineScope? = null,
    ): LocationSensorManager {
        val context = mockk<Context>(relaxed = true) {
            every { checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_GRANTED
        }
        val backgroundId = LocationSensorManager.backgroundLocation.id
        val sensorRepository = mockk<SensorRepository>(relaxed = true) {
            coEvery { this@mockk.get(any()) } returns emptyList()
            coEvery { this@mockk.get(backgroundId) } returns
                listOf(Sensor(id = backgroundId, serverId = 1, enabled = true, state = ""))
            val highAccuracyId = LocationSensorManager.highAccuracyMode.id
            coEvery { this@mockk.get(highAccuracyId) } returns
                listOf(Sensor(id = highAccuracyId, serverId = 1, enabled = true, state = ""))
            coEvery { updateSettingValue(any(), any(), any()) } answers { settingValues[secondArg()] = thirdArg() }
            coEvery { getSettings(any()) } answers {
                (LocationSensorManager.backgroundLocation.settings + LocationSensorManager.singleAccurateLocation.settings)
                    .distinctBy { it.name }
                    .map { setting ->
                        val value = settingValues[setting.name] ?: when (setting) {
                            is Setting.Number -> setting.default.toString()
                            is Setting.Toggle -> setting.default.toString()
                            else -> ""
                        }
                        SensorSetting(firstArg(), setting.name, value, SensorSettingType.STRING)
                    }
            }
        }
        val manager = LocationSensorManager(
            applicationContext = context,
            sensorRepository = sensorRepository,
            serverManager = mockk(relaxed = true),
            prefsRepository = mockk(relaxed = true),
            locationHistoryDao = mockk(relaxed = true),
            clock = clock,
        )
        if (sensorWorkerScope == null) return manager
        return spyk(manager) { every { this@spyk.sensorWorkerScope } returns sensorWorkerScope }
    }
}

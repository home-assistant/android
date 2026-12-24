package io.homeassistant.companion.android.common.sensors

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import dagger.Lazy
import io.homeassistant.companion.android.common.bluetooth.ble.TransmitterManager
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.database.sensor.Sensor
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.homeassistant.companion.android.database.sensor.SensorSettingType
import io.homeassistant.companion.android.database.server.Server
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val ANDROID_12_SDK = 31

@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothSensorManagerTest {

    private val context = mockk<Context>(relaxed = true) {
        every { checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_DENIED
    }
    private val sensorRepository = mockk<SensorRepository>(relaxed = true)

    @Test
    fun `Given no Bluetooth UUID when updating twice then generated UUID is persisted once and reused`() = runTest {
        SdkVersion.sdkInt = ANDROID_12_SDK
        val manager = createManager(StandardTestDispatcher(testScheduler))
        var persistedUuid = ""
        coEvery { sensorRepository.getSettings(BluetoothSensorManager.bleTransmitter.id) } answers {
            BluetoothSensorManager.bleTransmitter.settings.map { setting ->
                setting.toSensorSetting(
                    BluetoothSensorManager.bleTransmitter.id,
                    value = if (setting.name == BluetoothSensorManager.SETTING_BLE_ID1) {
                        persistedUuid
                    } else {
                        setting.defaultValue
                    },
                )
            }
        }
        coEvery { sensorRepository.getSettings(BluetoothSensorManager.beaconMonitor.id) } returns
            BluetoothSensorManager.beaconMonitor.settings.map {
                it.toSensorSetting(BluetoothSensorManager.beaconMonitor.id)
            }
        coEvery {
            sensorRepository.getOrInitializeSettingValue(
                BluetoothSensorManager.bleTransmitter.id,
                BluetoothSensorManager.SETTING_BLE_ID1,
                any(),
            )
        } answers {
            persistedUuid = thirdArg()
            persistedUuid
        }

        manager.requestSensorUpdate()
        manager.requestSensorUpdate()
        advanceUntilIdle()

        assertTrue(runCatching { java.util.UUID.fromString(persistedUuid) }.isSuccess)
        coVerify(exactly = 1) {
            sensorRepository.getOrInitializeSettingValue(
                BluetoothSensorManager.bleTransmitter.id,
                BluetoothSensorManager.SETTING_BLE_ID1,
                persistedUuid,
            )
        }
    }

    @Test
    fun `Given the transmitter is enabled when restarting then it does not contact the server`() = runTest {
        SdkVersion.sdkInt = ANDROID_12_SDK
        // A strict mock fails the test if the restart touches the server at all:
        // the boot / package-replaced path must stay local-only.
        val strictServerManager = mockk<ServerManager>()
        val grantedContext = mockk<Context>(relaxed = true) {
            every { checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_GRANTED
            every { applicationContext } returns this
            every { getSystemService(BluetoothManager::class.java) } returns mockk<BluetoothManager> {
                every { adapter } returns null
            }
        }
        val localManager = BluetoothSensorManager(
            grantedContext,
            sensorRepository,
            strictServerManager,
            mockk<Lazy<SensorUpdater>>(relaxed = true),
            StandardTestDispatcher(testScheduler),
        )
        coEvery { sensorRepository.getSettings(BluetoothSensorManager.bleTransmitter.id) } returns
            BluetoothSensorManager.bleTransmitter.settings.map { setting ->
                setting.toSensorSetting(
                    BluetoothSensorManager.bleTransmitter.id,
                    value = if (setting.name == BluetoothSensorManager.SETTING_BLE_ID1) {
                        "123e4567-e89b-12d3-a456-426614174000"
                    } else {
                        setting.defaultValue
                    },
                )
            }
        coEvery { sensorRepository.get(BluetoothSensorManager.bleTransmitter.id) } returns
            listOf(
                Sensor(
                    id = BluetoothSensorManager.bleTransmitter.id,
                    serverId = 0,
                    enabled = true,
                    state = "",
                ),
            )

        localManager.restartTransmitterIfNeeded()
        confirmVerified(strictServerManager)
    }

    @Test
    fun `Given Bluetooth is on when restarting then it starts advertising and does not contact the server`() = runTest {
        SdkVersion.sdkInt = ANDROID_12_SDK
        // A strict mock fails the test if the restart touches the server at all:
        // the boot / package-replaced path must stay local-only.
        val strictServerManager = mockk<ServerManager>()
        val grantedContext = mockk<Context>(relaxed = true) {
            every { checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_GRANTED
            every { applicationContext } returns this
            every { getSystemService(BluetoothManager::class.java) } returns mockk<BluetoothManager> {
                every { adapter } returns mockk<BluetoothAdapter> {
                    every { isEnabled } returns true
                }
            }
        }
        val localManager = BluetoothSensorManager(
            grantedContext,
            sensorRepository,
            strictServerManager,
            mockk<Lazy<SensorUpdater>>(relaxed = true),
            StandardTestDispatcher(testScheduler),
        )
        stubTransmitterSettings()
        coEvery { sensorRepository.get(BluetoothSensorManager.bleTransmitter.id) } returns
            listOf(
                Sensor(
                    id = BluetoothSensorManager.bleTransmitter.id,
                    serverId = 0,
                    enabled = true,
                    state = "",
                ),
            )

        mockkObject(TransmitterManager)
        try {
            coEvery { TransmitterManager.startTransmittingAndAwait(any(), any()) } returns true

            localManager.restartTransmitterIfNeeded()

            coVerify(exactly = 1) { TransmitterManager.startTransmittingAndAwait(any(), any()) }
            confirmVerified(strictServerManager)
        } finally {
            unmockkObject(TransmitterManager)
        }
    }

    @Test
    fun `Given Bluetooth is on but home Wi-Fi only when restarting off the home network then it stops transmitting`() = runTest {
        SdkVersion.sdkInt = ANDROID_12_SDK
        val strictServerManager = mockk<ServerManager>()
        val grantedContext = mockk<Context>(relaxed = true) {
            every { checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_GRANTED
            every { applicationContext } returns this
            every { getSystemService(BluetoothManager::class.java) } returns mockk<BluetoothManager> {
                every { adapter } returns mockk<BluetoothAdapter> {
                    every { isEnabled } returns true
                }
            }
        }
        val localManager = BluetoothSensorManager(
            grantedContext,
            sensorRepository,
            strictServerManager,
            mockk<Lazy<SensorUpdater>>(relaxed = true),
            StandardTestDispatcher(testScheduler),
        )
        // Home Wi-Fi only is on, and the device is not on the home network.
        stubTransmitterSettings(homeWifiOnly = true)
        coEvery { sensorRepository.get(BluetoothSensorManager.bleTransmitter.id) } returns
            listOf(
                Sensor(
                    id = BluetoothSensorManager.bleTransmitter.id,
                    serverId = 0,
                    enabled = true,
                    state = "",
                ),
            )
        val server = mockk<Server> { every { id } returns 1 }
        val connectionStateProvider = mockk<ServerConnectionStateProvider> {
            coEvery { isInternal(requiresUrl = false) } returns false
        }
        coEvery { strictServerManager.servers() } returns listOf(server)
        coEvery { strictServerManager.connectionStateProvider(1) } returns connectionStateProvider

        mockkObject(TransmitterManager)
        try {
            coEvery { TransmitterManager.startTransmittingAndAwait(any(), any()) } returns true

            localManager.restartTransmitterIfNeeded()

            // Not permitted on this network: advertising must not start.
            coVerify(exactly = 0) { TransmitterManager.startTransmittingAndAwait(any(), any()) }
            verify(exactly = 1) { TransmitterManager.stopTransmitting(any()) }
            // Only the local connection-state reads are allowed; nothing else may touch the server.
            // (The network check runs once for the start decision and once for the stop decision.)
            coVerify(atLeast = 1) { strictServerManager.servers() }
            coVerify(atLeast = 1) { strictServerManager.connectionStateProvider(1) }
            coVerify(atLeast = 1) { connectionStateProvider.isInternal(requiresUrl = false) }
            confirmVerified(strictServerManager)
        } finally {
            unmockkObject(TransmitterManager)
        }
    }

    @Test
    fun `Given a stored number when reading it as a number then returns the stored value`() = runTest {
        val manager = createManager(StandardTestDispatcher(testScheduler))
        storedSetting(BluetoothSensorManager.SETTING_BLE_MEASURED_POWER, "-70")

        assertEquals(
            -70,
            manager.getNumberSetting(
                BluetoothSensorManager.bleTransmitter,
                BluetoothSensorManager.SETTING_BLE_MEASURED_POWER,
            ),
        )
    }

    @Test
    fun `Given an unparsable number when reading it as a number then returns the declared default`() = runTest {
        val manager = createManager(StandardTestDispatcher(testScheduler))
        storedSetting(BluetoothSensorManager.SETTING_BLE_MEASURED_POWER, "")

        assertEquals(
            BluetoothSensorManager.DEFAULT_MEASURED_POWER_AT_1M,
            manager.getNumberSetting(
                BluetoothSensorManager.bleTransmitter,
                BluetoothSensorManager.SETTING_BLE_MEASURED_POWER,
            ),
        )
    }

    @Test
    fun `Given a toggle setting when reading it as a number then fails fast`() = runTest {
        val manager = createManager(StandardTestDispatcher(testScheduler))
        var throwableCaptured: Throwable? = null
        FailFast.setHandler { throwable, _ -> throwableCaptured = throwable }
        storedSetting(BluetoothSensorManager.SETTING_BLE_HOME_WIFI_ONLY, "true")

        val result = manager.getNumberSetting(
            BluetoothSensorManager.bleTransmitter,
            BluetoothSensorManager.SETTING_BLE_HOME_WIFI_ONLY,
        )

        assertEquals(0, result)
        assertNotNull(throwableCaptured)
    }

    @Test
    fun `Given beacon monitor when inspected then only RSSI multiplier is declared as decimal setting`() {
        val decimals = BluetoothSensorManager.beaconMonitor.settings
            .filterIsInstance<SensorManager.BasicSensor.Setting.Decimal>()

        assertEquals(1, decimals.size)
        assertEquals(1.05, decimals.single().default)
        assertEquals(SensorSettingType.NUMBER, decimals.single().type)
    }

    private fun createManager(ioDispatcher: CoroutineDispatcher) = BluetoothSensorManager(
        applicationContext = context,
        sensorRepository = sensorRepository,
        serverManager = mockk<ServerManager>(relaxed = true),
        sensorUpdater = mockk<Lazy<SensorUpdater>>(relaxed = true),
        ioDispatcher = ioDispatcher,
    )

    private fun stubTransmitterSettings(homeWifiOnly: Boolean = false) {
        coEvery { sensorRepository.getSettings(BluetoothSensorManager.bleTransmitter.id) } returns
            BluetoothSensorManager.bleTransmitter.settings.map { setting ->
                setting.toSensorSetting(
                    BluetoothSensorManager.bleTransmitter.id,
                    value = when (setting.name) {
                        BluetoothSensorManager.SETTING_BLE_ID1 -> "123e4567-e89b-12d3-a456-426614174000"
                        BluetoothSensorManager.SETTING_BLE_HOME_WIFI_ONLY -> homeWifiOnly.toString()
                        else -> setting.defaultValue
                    },
                )
            }
    }

    private fun storedSetting(name: String, value: String) {
        coEvery { sensorRepository.getSettings(BluetoothSensorManager.bleTransmitter.id) } returns
            BluetoothSensorManager.bleTransmitter.settings.map {
                it.toSensorSetting(
                    BluetoothSensorManager.bleTransmitter.id,
                    value = if (it.name == name) value else it.defaultValue,
                )
            }
    }

    private fun SensorManager.BasicSensor.Setting.toSensorSetting(
        sensorId: String,
        value: String = defaultValue,
    ) = SensorSetting(
        sensorId = sensorId,
        name = name,
        value = value,
        valueType = type,
        enabled = enabledByDefault,
        entries = if (this is SensorManager.BasicSensor.Setting.Options) entries else emptyList(),
    )
}

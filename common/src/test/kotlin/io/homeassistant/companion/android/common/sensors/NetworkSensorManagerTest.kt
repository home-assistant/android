package io.homeassistant.companion.android.common.sensors

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.common.util.mdiName
import io.homeassistant.companion.android.database.sensor.Attribute
import io.homeassistant.companion.android.database.sensor.Sensor
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.unmockkAll
import java.net.InetAddress
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val IPV6_LINK_LOCAL = "fe80::1"
private const val IPV6_TEMP_OLD = "2001:db8::1"
private const val IPV6_TEMP_NEW = "2001:db8::2"
private const val IPV4_ADDR = "192.168.1.10"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [28]) // Build.VERSION_CODES.P
class NetworkSensorManagerTest {

    private lateinit var sensorManager: NetworkSensorManager
    private lateinit var context: Context
    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var activeNetwork: Network
    private lateinit var linkProperties: LinkProperties
    private lateinit var sensorRepository: SensorRepository
    private lateinit var serverManager: ServerManager

    private val ip6Sensor = Sensor(
        id = NetworkSensorManager.ip6Addresses.id,
        serverId = 1,
        enabled = true,
        state = "2",
        lastSentState = "2",
        lastSentIcon = NetworkSensorManager.ip6Addresses.statelessIcon.mdiName,
        icon = NetworkSensorManager.ip6Addresses.statelessIcon.mdiName,
        stateType = "int",
    )

    @Before
    fun setUp() {
        context = mockk(relaxed = true)
        connectivityManager = mockk(relaxed = true)
        activeNetwork = mockk()
        linkProperties = mockk()
        sensorRepository = mockk()
        serverManager = mockk()
        sensorManager = NetworkSensorManager(context, sensorRepository, serverManager)

        every { context.getSystemService(ConnectivityManager::class.java) } returns connectivityManager
        every { context.getSystemService(Context.CONNECTIVITY_SERVICE) } returns connectivityManager
        every { context.checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_GRANTED
        every { connectivityManager.activeNetwork } returns activeNetwork
        every { connectivityManager.getLinkProperties(activeNetwork) } returns linkProperties

        coEvery { serverManager.servers() } returns listOf(mockk(relaxed = true))
        coEvery { sensorRepository.get(any()) } returns emptyList()
        coEvery { sensorRepository.get(any(), any()) } returns null
        coEvery { sensorRepository.get(NetworkSensorManager.ip6Addresses.id) } returns listOf(ip6Sensor)
        coEvery { sensorRepository.get(NetworkSensorManager.ip6Addresses.id, any()) } returns ip6Sensor

        coJustRun { sensorRepository.update(any()) }
        coJustRun { sensorRepository.replaceAllAttributes(any(), any()) }
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `Given rotated IPv6 address with same count when requesting update then force update with new addresses`() = runTest {
        val updatedSensor = slot<Sensor>()
        val updatedAttributes = slot<List<Attribute>>()
        val previousAddresses = listOf("$IPV6_LINK_LOCAL/64", "$IPV6_TEMP_OLD/64")
        val rotatedAddresses = listOf("$IPV6_LINK_LOCAL/64", "$IPV6_TEMP_NEW/64")

        every { linkProperties.linkAddresses } returns listOf(
            mockLinkAddress(IPV4_ADDR, 24),
            mockLinkAddress(IPV6_LINK_LOCAL),
            mockLinkAddress(IPV6_TEMP_NEW),
        )
        coEvery { sensorRepository.getFull(NetworkSensorManager.ip6Addresses.id) } returns mapOf(
            ip6Sensor to listOf(storedIp6Attribute(previousAddresses)),
        )
        coJustRun { sensorRepository.update(capture(updatedSensor)) }
        coJustRun { sensorRepository.replaceAllAttributes(NetworkSensorManager.ip6Addresses.id, capture(updatedAttributes)) }

        sensorManager.requestSensorUpdate()

        assertEquals("2", updatedSensor.captured.state)
        assertNull("Expected lastSentState to be null (force update)", updatedSensor.captured.lastSentState)
        assertEquals(
            kotlinJsonMapper.encodeToString(rotatedAddresses),
            updatedAttributes.captured.first { it.name == "ip6_addresses" }.value,
        )
    }

    @Test
    fun `Given unchanged IPv6 addresses when requesting update then do not force update`() = runTest {
        val updatedSensor = slot<Sensor>()
        val addresses = listOf("$IPV6_LINK_LOCAL/64", "$IPV6_TEMP_OLD/64")

        every { linkProperties.linkAddresses } returns listOf(
            mockLinkAddress(IPV6_LINK_LOCAL),
            mockLinkAddress(IPV6_TEMP_OLD),
        )
        coEvery { sensorRepository.getFull(NetworkSensorManager.ip6Addresses.id) } returns mapOf(
            ip6Sensor to listOf(storedIp6Attribute(addresses)),
        )
        coJustRun { sensorRepository.update(capture(updatedSensor)) }

        sensorManager.requestSensorUpdate()

        assertEquals("2", updatedSensor.captured.state)
        assertEquals("2", updatedSensor.captured.lastSentState)
    }

    @Test
    fun `Given reordered identical IPv6 addresses when requesting update then do not force update`() = runTest {
        val updatedSensor = slot<Sensor>()
        val storedAddresses = listOf("$IPV6_LINK_LOCAL/64", "$IPV6_TEMP_OLD/64")

        every { linkProperties.linkAddresses } returns listOf(
            mockLinkAddress(IPV6_TEMP_OLD),
            mockLinkAddress(IPV6_LINK_LOCAL),
        )
        coEvery { sensorRepository.getFull(NetworkSensorManager.ip6Addresses.id) } returns mapOf(
            ip6Sensor to listOf(storedIp6Attribute(storedAddresses)),
        )
        coJustRun { sensorRepository.update(capture(updatedSensor)) }

        sensorManager.requestSensorUpdate()

        assertEquals("2", updatedSensor.captured.lastSentState)
    }

    @Test
    fun `Given missing stored IPv6 attribute when requesting update then force update`() = runTest {
        val updatedSensor = slot<Sensor>()

        every { linkProperties.linkAddresses } returns listOf(
            mockLinkAddress(IPV6_LINK_LOCAL),
            mockLinkAddress(IPV6_TEMP_OLD),
        )
        coEvery { sensorRepository.getFull(NetworkSensorManager.ip6Addresses.id) } returns mapOf(
            ip6Sensor to emptyList(),
        )
        coJustRun { sensorRepository.update(capture(updatedSensor)) }

        sensorManager.requestSensorUpdate()

        assertNull("Expected lastSentState to be null (force update)", updatedSensor.captured.lastSentState)
    }

    @Test
    fun `Given empty IPv6 addresses remaining empty when requesting update then do not force update`() = runTest {
        val emptyIp6Sensor = ip6Sensor.copy(state = "0", lastSentState = "0")
        val updatedSensor = slot<Sensor>()

        every { linkProperties.linkAddresses } returns listOf(mockLinkAddress(IPV4_ADDR, 24))
        coEvery { sensorRepository.get(NetworkSensorManager.ip6Addresses.id) } returns listOf(emptyIp6Sensor)
        coEvery { sensorRepository.get(NetworkSensorManager.ip6Addresses.id, any()) } returns emptyIp6Sensor
        coEvery { sensorRepository.getFull(NetworkSensorManager.ip6Addresses.id) } returns mapOf(
            emptyIp6Sensor to listOf(storedIp6Attribute(emptyList())),
        )
        coJustRun { sensorRepository.update(capture(updatedSensor)) }

        sensorManager.requestSensorUpdate()

        assertEquals("0", updatedSensor.captured.state)
        assertEquals("0", updatedSensor.captured.lastSentState)
    }

    @Test
    fun `Given malformed stored IPv6 attribute when requesting update then force update`() = runTest {
        val updatedSensor = slot<Sensor>()

        every { linkProperties.linkAddresses } returns listOf(
            mockLinkAddress(IPV6_LINK_LOCAL),
            mockLinkAddress(IPV6_TEMP_OLD),
        )
        coEvery { sensorRepository.getFull(NetworkSensorManager.ip6Addresses.id) } returns mapOf(
            ip6Sensor to listOf(
                Attribute(
                    sensorId = NetworkSensorManager.ip6Addresses.id,
                    name = "ip6_addresses",
                    value = "not-valid-json",
                    valueType = "liststring",
                ),
            ),
        )
        coJustRun { sensorRepository.update(capture(updatedSensor)) }

        sensorManager.requestSensorUpdate()

        assertNull("Expected lastSentState to be null (force update)", updatedSensor.captured.lastSentState)
    }

    @Test
    fun `Given empty getFull result when requesting update then do not force update`() = runTest {
        val updatedSensor = slot<Sensor>()

        every { linkProperties.linkAddresses } returns listOf(
            mockLinkAddress(IPV6_LINK_LOCAL),
            mockLinkAddress(IPV6_TEMP_OLD),
        )
        coEvery { sensorRepository.getFull(NetworkSensorManager.ip6Addresses.id) } returns emptyMap()
        coJustRun { sensorRepository.update(capture(updatedSensor)) }

        sensorManager.requestSensorUpdate()

        assertEquals("2", updatedSensor.captured.lastSentState)
    }

    @Test
    fun `Given disabled server with empty attributes and enabled server unchanged when requesting update then do not force update`() = runTest {
        val updatedSensor = slot<Sensor>()
        val disabledServerSensor = ip6Sensor.copy(serverId = 2, enabled = false, lastSentState = null)
        val addresses = listOf("$IPV6_LINK_LOCAL/64", "$IPV6_TEMP_OLD/64")

        every { linkProperties.linkAddresses } returns listOf(
            mockLinkAddress(IPV6_LINK_LOCAL),
            mockLinkAddress(IPV6_TEMP_OLD),
        )
        coEvery { sensorRepository.getFull(NetworkSensorManager.ip6Addresses.id) } returns mapOf(
            ip6Sensor to listOf(storedIp6Attribute(addresses)),
            disabledServerSensor to emptyList(),
        )
        coJustRun { sensorRepository.update(capture(updatedSensor)) }

        sensorManager.requestSensorUpdate()

        assertEquals("2", updatedSensor.captured.lastSentState)
    }

    private fun storedIp6Attribute(addresses: List<String>) = Attribute(
        sensorId = NetworkSensorManager.ip6Addresses.id,
        name = "ip6_addresses",
        value = kotlinJsonMapper.encodeToString(addresses),
        valueType = if (addresses.isEmpty()) "listboolean" else "liststring",
    )

    private fun mockLinkAddress(address: String, prefixLength: Int = 64): LinkAddress = mockk {
        val inetAddress = InetAddress.getByName(address)
        every { this@mockk.address } returns inetAddress
        every { this@mockk.toString() } returns "$address/$prefixLength"
    }
}

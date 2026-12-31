package io.homeassistant.companion.android.common.data.network

import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.SystemClock
import io.homeassistant.companion.android.common.util.SdkVersion
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val ANDROID_11_SDK = 30
private const val ANDROID_10_SDK = 29

private const val CONFIRMATION_DELAY_MS = 5_000L
private const val HOME_SSID = "Home"
private const val WIFI_IP = "192.168.1.20"

/** [WIFI_IP] as given by [WifiInfo.getIpAddress], which holds the bytes in reverse order. */
private const val WIFI_IP_AS_INT = 0x1401A8C0

class WifiHelperImplTest {
    private val wifiInfo = mockk<WifiInfo>()
    private val wifiManager = mockk<WifiManager>()
    private val connectivityManager = mockk<ConnectivityManager>()
    private val helper = WifiHelperImpl(connectivityManager, wifiManager)

    @BeforeEach
    fun setUp() {
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } returns 0L
        SdkVersion.sdkInt = ANDROID_11_SDK
        every { wifiManager.connectionInfo } returns wifiInfo
        every { wifiInfo.bssid } returns null
        every { wifiInfo.ipAddress } returns WIFI_IP_AS_INT
        every { connectivityManager.activeNetwork } returns null
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(SystemClock::class)
    }

    @Test
    fun `Given unknown SSID when checking networks then it does not match`() {
        every { wifiInfo.ssid } returns WifiManager.UNKNOWN_SSID

        assertNull(helper.getWifiSsid())
        assertFalse(helper.isUsingSpecificWifi(listOf(WifiManager.UNKNOWN_SSID)))
    }

    @Test
    fun `Given real network named unknown SSID when checking networks then it matches`() {
        every { wifiInfo.ssid } returns "\"${WifiManager.UNKNOWN_SSID}\""

        assertEquals(WifiManager.UNKNOWN_SSID, helper.getWifiSsid())
        assertTrue(helper.isUsingSpecificWifi(listOf(WifiManager.UNKNOWN_SSID)))
    }

    @Test
    fun `Given unknown SSID before Android 11 when reading SSID then it is preserved`() {
        SdkVersion.sdkInt = ANDROID_10_SDK
        every { wifiInfo.ssid } returns WifiManager.UNKNOWN_SSID

        assertEquals(WifiManager.UNKNOWN_SSID, helper.getWifiSsid())
    }

    @Test
    fun `Given unknown SSID when BSSID matches then network still matches`() {
        every { wifiInfo.ssid } returns WifiManager.UNKNOWN_SSID
        every { wifiInfo.bssid } returns "aa:bb:cc:dd:ee:ff"

        assertFalse(helper.isUsingSpecificWifi(listOf(WifiManager.UNKNOWN_SSID)))
        assertTrue(helper.isUsingSpecificWifi(listOf("${WifiHelper.BSSID_PREFIX}AA:BB:CC:DD:EE:FF")))
    }

    @Test
    fun `Given same network when checking networks again then only the initial and confirmation reads are needed`() {
        connectTo(HOME_SSID)

        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        every { SystemClock.elapsedRealtime() } returns CONFIRMATION_DELAY_MS
        repeat(3) { assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID))) }
        every { SystemClock.elapsedRealtime() } returns 10 * CONFIRMATION_DELAY_MS
        repeat(3) { assertFalse(helper.isUsingSpecificWifi(listOf("Other"))) }

        verify(exactly = 2) { wifiManager.connectionInfo }
    }

    @Test
    fun `Given a stable network when threads check together then they share the confirmed SSID`() {
        connectTo(HOME_SSID)
        val callers = 12
        val started = CountDownLatch(callers)
        val pool = Executors.newFixedThreadPool(callers)
        // The confirmation becomes due while the other callers wait for the first read.
        every { SystemClock.elapsedRealtime() } returns 0L andThen CONFIRMATION_DELAY_MS
        every { wifiManager.connectionInfo } answers {
            // Hold the first read until all callers have started checking.
            assertTrue(started.await(5, TimeUnit.SECONDS))
            wifiInfo
        }

        try {
            val checks = List(callers) {
                pool.submit<Boolean> {
                    started.countDown()
                    helper.isUsingSpecificWifi(listOf(HOME_SSID))
                }
            }
            checks.forEach { assertTrue(it.get(10, TimeUnit.SECONDS)) }
            verify(exactly = 2) { wifiManager.connectionInfo }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `Given a switch with the same IP when Android briefly reports Home then the new SSID replaces it`() {
        connectTo(HOME_SSID)
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        every { SystemClock.elapsedRealtime() } returns CONFIRMATION_DELAY_MS
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        connectTo("Other")
        every { wifiInfo.ssid } returns "\"$HOME_SSID\""
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        every { wifiInfo.ssid } returns "\"Other\""
        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        every { SystemClock.elapsedRealtime() } returns 2 * CONFIRMATION_DELAY_MS
        repeat(3) { assertTrue(helper.isUsingSpecificWifi(listOf("Other"))) }
        verify(exactly = 6) { wifiManager.connectionInfo }
    }

    @Test
    fun `Given another network when checking networks then the new SSID is used`() {
        connectTo(HOME_SSID)
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        connectTo("Other")

        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        assertTrue(helper.isUsingSpecificWifi(listOf("Other")))
    }

    @Test
    fun `Given unknown SSID when it becomes available on the same network then it matches`() {
        connectTo(HOME_SSID)
        every { wifiInfo.ssid } returns WifiManager.UNKNOWN_SSID
        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        every { wifiInfo.ssid } returns "\"$HOME_SSID\""

        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
    }

    @Test
    fun `Given active network without the address of the Wi-Fi when the SSID changes then the new SSID is used`() {
        connectTo(HOME_SSID, networkAddress = "10.8.0.2") // For example a VPN on top of the Wi-Fi
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        every { wifiInfo.ssid } returns "\"Other\""

        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
    }

    @Test
    fun `Given same network when roaming to another access point then the new BSSID is used`() {
        connectTo(HOME_SSID)
        every { wifiInfo.bssid } returns "aa:bb:cc:dd:ee:ff"
        assertTrue(helper.isUsingSpecificWifi(listOf("${WifiHelper.BSSID_PREFIX}aa:bb:cc:dd:ee:ff")))

        every { wifiInfo.bssid } returns "11:22:33:44:55:66"

        assertFalse(helper.isUsingSpecificWifi(listOf("${WifiHelper.BSSID_PREFIX}aa:bb:cc:dd:ee:ff")))
    }

    @Test
    fun `Given a VPN with the same address when the underlying Wi-Fi changes then the SSID is read again`() {
        val vpn = connectTo(HOME_SSID)
        val capabilities = wifiCapabilities()
        every { capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) } returns true
        every { capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) } returns false
        every { connectivityManager.getNetworkCapabilities(vpn) } returns capabilities
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        every { wifiInfo.ssid } returns "\"Other\""

        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        verify(exactly = 2) { wifiManager.connectionInfo }
    }

    @Test
    fun `Given two Wi-Fi networks with the same address when leaving home then the old SSID is not saved`() {
        val home = connectTo(HOME_SSID)
        val other = connectTo("Other")
        every { connectivityManager.allNetworks } returns arrayOf(home, other)
        every { wifiInfo.ssid } returns "\"$HOME_SSID\""
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        every { connectivityManager.allNetworks } returns arrayOf(other)
        every { wifiInfo.ssid } returns "\"Other\""

        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        verify(exactly = 2) { wifiManager.connectionInfo }
    }

    @Test
    fun `Given a network switch during the read when the first network returns then the SSID is read again`() {
        val network = connectTo(HOME_SSID)
        val other = mockk<Network>()
        var active = network
        every { connectivityManager.activeNetwork } answers { active }
        every { wifiManager.connectionInfo } answers {
            active = other
            wifiInfo
        }
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        active = network
        every { wifiManager.connectionInfo } returns wifiInfo
        every { wifiInfo.ssid } returns "\"Other\""

        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        verify(exactly = 2) { wifiManager.connectionInfo }
    }

    @Test
    fun `Given missing active network capabilities when they become available then the SSID is read again`() {
        val network = connectTo(HOME_SSID)
        every { connectivityManager.getNetworkCapabilities(network) } returns null
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        every { connectivityManager.getNetworkCapabilities(network) } returns wifiCapabilities()
        every { wifiInfo.ssid } returns "\"Other\""

        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        verify(exactly = 2) { wifiManager.connectionInfo }
    }

    @Test
    fun `Given a cached SSID when another network has unknown capabilities then the cached SSID is discarded`() {
        val network = connectTo(HOME_SSID)
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        every { SystemClock.elapsedRealtime() } returns CONFIRMATION_DELAY_MS
        assertTrue(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        val unknown = mockk<Network>()
        every { connectivityManager.getNetworkCapabilities(unknown) } returns null
        every { connectivityManager.allNetworks } returns arrayOf(network, unknown)
        every { wifiInfo.ssid } returns "\"Other\""
        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))

        every { connectivityManager.allNetworks } returns arrayOf(network)
        assertFalse(helper.isUsingSpecificWifi(listOf(HOME_SSID)))
        verify(exactly = 4) { wifiManager.connectionInfo }
    }

    private fun wifiCapabilities() = mockk<NetworkCapabilities> {
        every { hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } returns true
        every { hasTransport(NetworkCapabilities.TRANSPORT_VPN) } returns false
        every { hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) } returns true
    }

    private fun connectTo(ssid: String, networkAddress: String = WIFI_IP): Network {
        val network = mockk<Network>()
        val linkAddress = mockk<LinkAddress> { every { address } returns InetAddress.getByName(networkAddress) }
        val linkProperties = mockk<LinkProperties> { every { linkAddresses } returns listOf(linkAddress) }
        every { connectivityManager.activeNetwork } returns network
        every { connectivityManager.allNetworks } returns arrayOf(network)
        every { connectivityManager.getNetworkCapabilities(network) } returns wifiCapabilities()
        every { connectivityManager.getLinkProperties(network) } returns linkProperties
        every { wifiInfo.ssid } returns "\"$ssid\""
        return network
    }
}

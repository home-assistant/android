package io.homeassistant.companion.android.common.data.network

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import io.homeassistant.companion.android.common.util.SdkVersion
import java.net.Inet4Address
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject

@Suppress("DEPRECATION")
class WifiHelperImpl @Inject constructor(
    private val connectivityManager: ConnectivityManager,
    private val wifiManager: WifiManager?,
) : WifiHelper {
    /** The last SSID known to belong to a network, null until one is known. */
    @Volatile
    private var lastNetworkSsid: NetworkSsid? = null

    override fun hasWifi(): Boolean = wifiManager != null

    override fun isUsingWifi(): Boolean = connectivityManager.activeNetwork?.let {
        connectivityManager
            .getNetworkCapabilities(it)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } ?: false

    override fun isUsingSpecificWifi(networks: List<String>): Boolean =
        networks.isNotEmpty() && (getActiveNetworkSsid() in networks || isUsingBssidOf(networks))

    override fun getWifiSsid(): String? =
        wifiManager?.connectionInfo?.unquotedSsid() // Deprecated but callbacks aren't instant

    override fun getWifiBssid(): String? =
        wifiManager?.connectionInfo?.bssid // Deprecated but callback doesn't provide BSSID info instantly

    /**
     * Returns the SSID like [getWifiSsid], but reads it only once for each network the device connects to.
     *
     * Android shows every read of the Wi-Fi connection info to the user as a location access, while this is called each
     * time the state of the connection is evaluated. The SSID can be remembered because connecting to another one
     * creates a new [Network].
     */
    private fun getActiveNetworkSsid(): String? {
        val network = connectivityManager.activeNetwork
        return lastNetworkSsid?.takeIf { it.network == network }?.ssid ?: readSsid(network)
    }

    private fun readSsid(network: Network?): String? {
        val wifiInfo = wifiManager?.connectionInfo
        val ssid = wifiInfo?.unquotedSsid() ?: return null
        if (network != null && wifiInfo.ssid != WifiManager.UNKNOWN_SSID && wifiInfo.isConnectionOf(network)) {
            lastNetworkSsid = NetworkSsid(network, ssid)
        }
        return ssid
    }

    private fun isUsingBssidOf(networks: List<String>): Boolean {
        val bssids = networks.filter { it.startsWith(WifiHelper.BSSID_PREFIX) }
        if (bssids.isEmpty()) return false

        // Not remembered like the SSID, it changes when roaming between access points of the same network
        val formattedBssid = getWifiBssid()
        return formattedBssid != null &&
            formattedBssid != WifiHelper.INVALID_BSSID &&
            bssids.any { it.removePrefix(WifiHelper.BSSID_PREFIX).equals(formattedBssid, ignoreCase = true) }
    }

    private fun WifiInfo.unquotedSsid(): String? = ssid
        ?.takeUnless { SdkVersion.isAtLeast(Build.VERSION_CODES.R) && it == WifiManager.UNKNOWN_SSID }
        ?.removeSurrounding("\"")

    /**
     * Returns whether this Wi-Fi connection provides [network], by comparing their IPv4 address. It is not the case
     * when the active network is a VPN, or for a short time while the device switches between networks.
     */
    private fun WifiInfo.isConnectionOf(network: Network): Boolean =
        connectivityManager.getLinkProperties(network)?.linkAddresses.orEmpty().any {
            val address = it.address
            address is Inet4Address &&
                ByteBuffer.wrap(address.address).order(ByteOrder.LITTLE_ENDIAN).int == ipAddress
        }

    private class NetworkSsid(val network: Network, val ssid: String)
}

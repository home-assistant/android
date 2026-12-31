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
    /** The last SSID and IPv4 address observed on a single active Wi-Fi network. */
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
     * Reuses the SSID while the active network remains the only non-VPN Wi-Fi network and its address matches.
     * Android reports each read of the Wi-Fi connection info as a location access.
     */
    private fun getActiveNetworkSsid(): String? {
        val network = connectivityManager.activeNetwork
        val cached = lastNetworkSsid?.takeIf { it.network == network }
        if (network == null || !network.isOnlyWifiNetwork()) {
            lastNetworkSsid = null
            return getWifiSsid()
        }
        if (
            cached != null &&
            network.hasIpv4Address(cached.ipAddress) &&
            connectivityManager.activeNetwork == network
        ) {
            return cached.ssid
        }
        lastNetworkSsid = null
        return if (cached == null) readSsid(network) else getWifiSsid()
    }

    private fun readSsid(network: Network): String? {
        val wifiInfo = wifiManager?.connectionInfo
        val ssid = wifiInfo?.unquotedSsid() ?: return null
        val ipAddress = wifiInfo.ipAddress
        if (
            wifiInfo.ssid != WifiManager.UNKNOWN_SSID &&
            network.hasIpv4Address(ipAddress) &&
            network.isOnlyWifiNetwork() &&
            connectivityManager.activeNetwork == network
        ) {
            lastNetworkSsid = NetworkSsid(network, ssid, ipAddress)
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

    private fun Network.isOnlyWifiNetwork(): Boolean {
        val networks = connectivityManager.allNetworks
        if (this !in networks) return false
        return networks.all { network ->
            val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return@all false
            val wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val vpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            if (network == this) {
                wifi && !vpn && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            } else {
                !wifi || vpn
            }
        }
    }

    /** A matching IPv4 address alone cannot distinguish a VPN or two Wi-Fi networks during a handover. */
    private fun Network.hasIpv4Address(ipAddress: Int): Boolean =
        connectivityManager.getLinkProperties(this)?.linkAddresses.orEmpty().any {
            val address = it.address
            address is Inet4Address &&
                ByteBuffer.wrap(address.address).order(ByteOrder.LITTLE_ENDIAN).int == ipAddress
        }

    private class NetworkSsid(val network: Network, val ssid: String, val ipAddress: Int)
}

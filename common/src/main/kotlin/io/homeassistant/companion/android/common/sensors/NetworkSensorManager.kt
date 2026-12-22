package io.homeassistant.companion.android.common.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.AccessPoint
import io.github.timoptr.mdiicons.generated.AccessPointOff
import io.github.timoptr.mdiicons.generated.Bluetooth
import io.github.timoptr.mdiicons.generated.Ethernet
import io.github.timoptr.mdiicons.generated.Ip
import io.github.timoptr.mdiicons.generated.Network
import io.github.timoptr.mdiicons.generated.SignalCellular3
import io.github.timoptr.mdiicons.generated.Usb
import io.github.timoptr.mdiicons.generated.Wifi
import io.github.timoptr.mdiicons.generated.WifiOff
import io.github.timoptr.mdiicons.generated.WifiStrength3
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.sensors.SensorManager.BasicSensor.Setting
import io.homeassistant.companion.android.common.util.STATE_UNAVAILABLE
import io.homeassistant.companion.android.common.util.STATE_UNKNOWN
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.common.util.fromHaName
import io.homeassistant.companion.android.common.util.getStringOrElse
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.common.util.toJsonObjectOrNull
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.homeassistant.companion.android.database.sensor.SensorSettingType
import io.homeassistant.companion.android.util.sensitive
import java.lang.reflect.Method
import java.net.Inet6Address
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.IOException
import timber.log.Timber

private const val ATTRIBUTE_IP6_ADDRESSES = "ip6_addresses"

@Singleton
class NetworkSensorManager @Inject constructor(
    @ApplicationContext override val applicationContext: Context,
    override val sensorRepository: SensorRepository,
    override val serverManager: ServerManager,
) : SensorManager {
    companion object {
        @ProvidesSensor
        val hotspotState = SensorManager.BasicSensor(
            "hotspot_state",
            "binary_sensor",
            commonR.string.basic_sensor_name_hotspot_state,
            commonR.string.sensor_description_hotspot,
            Mdi.AccessPoint,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
            updateType = SensorManager.BasicSensor.UpdateType.INTENT,
        )

        @ProvidesSensor
        val wifiConnection = SensorManager.BasicSensor(
            "wifi_connection",
            "sensor",
            commonR.string.basic_sensor_name_wifi,
            commonR.string.sensor_description_wifi_connection,
            Mdi.Wifi,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
            updateType = SensorManager.BasicSensor.UpdateType.INTENT,
        )

        @ProvidesSensor
        val bssidState = SensorManager.BasicSensor(
            "wifi_bssid",
            "sensor",
            commonR.string.basic_sensor_name_wifi_bssid,
            commonR.string.sensor_description_wifi_bssid,
            Mdi.Wifi,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
            updateType = SensorManager.BasicSensor.UpdateType.INTENT,
            settings = listOf(
                Setting.Toggle(SETTING_GET_CURRENT_BSSID, default = false),
            ),
        )

        @ProvidesSensor
        val wifiIp = SensorManager.BasicSensor(
            "wifi_ip_address",
            "sensor",
            commonR.string.basic_sensor_name_wifi_ip,
            commonR.string.sensor_description_wifi_ip,
            Mdi.Ip,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
            updateType = SensorManager.BasicSensor.UpdateType.INTENT,
        )

        @ProvidesSensor
        val wifiLinkSpeed = SensorManager.BasicSensor(
            "wifi_link_speed",
            "sensor",
            commonR.string.basic_sensor_name_wifi_link_speed,
            commonR.string.sensor_description_wifi_link_speed,
            Mdi.WifiStrength3,
            unitOfMeasurement = "Mbps",
            stateClass = SensorManager.STATE_CLASS_MEASUREMENT,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
        )

        @ProvidesSensor
        val wifiState = SensorManager.BasicSensor(
            "wifi_state",
            "binary_sensor",
            commonR.string.basic_sensor_name_wifi_state,
            commonR.string.sensor_description_wifi_state,
            Mdi.Wifi,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
            updateType = SensorManager.BasicSensor.UpdateType.INTENT,
        )

        @ProvidesSensor
        val wifiFrequency = SensorManager.BasicSensor(
            "wifi_frequency",
            "sensor",
            commonR.string.basic_sensor_name_wifi_frequency,
            commonR.string.sensor_description_wifi_frequency,
            Mdi.Wifi,
            unitOfMeasurement = "MHz",
            stateClass = SensorManager.STATE_CLASS_MEASUREMENT,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
            updateType = SensorManager.BasicSensor.UpdateType.INTENT,
        )

        @ProvidesSensor
        val wifiSignalStrength = SensorManager.BasicSensor(
            "wifi_signal_strength",
            "sensor",
            commonR.string.basic_sensor_name_wifi_signal,
            commonR.string.sensor_description_wifi_signal,
            Mdi.WifiStrength3,
            deviceClass = "signal_strength",
            unitOfMeasurement = "dBm",
            stateClass = SensorManager.STATE_CLASS_MEASUREMENT,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
        )

        @ProvidesSensor
        val publicIp = SensorManager.BasicSensor(
            "public_ip_address",
            "sensor",
            commonR.string.basic_sensor_name_public_ip,
            commonR.string.sensor_description_public_ip,
            Mdi.Ip,
            docsLink = "https://companion.home-assistant.io/docs/core/sensors#public-ip-sensor",
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
        )

        @ProvidesSensor
        val ip6Addresses = SensorManager.BasicSensor(
            "ip6_addresses",
            "sensor",
            commonR.string.basic_sensor_name_ip6_addresses,
            commonR.string.sensor_description_ip6_addresses,
            Mdi.Ip,
            unitOfMeasurement = "address(es)",
            stateClass = SensorManager.STATE_CLASS_MEASUREMENT,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
            updateType = SensorManager.BasicSensor.UpdateType.INTENT,
        )

        @ProvidesSensor
        val networkType = SensorManager.BasicSensor(
            "network_type",
            "sensor",
            commonR.string.basic_sensor_name_network_type,
            commonR.string.sensor_description_network_type,
            Mdi.Network,
            deviceClass = "enum",
            docsLink = "https://companion.home-assistant.io/docs/core/sensors#network-type-sensor",
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
            updateType = SensorManager.BasicSensor.UpdateType.INTENT,
        )
        private const val SETTING_GET_CURRENT_BSSID = "network_get_current_bssid"
    }

    override fun docsLink(): String {
        return "https://companion.home-assistant.io/docs/core/sensors#connection-type-sensor"
    }
    override val name: Int
        get() = commonR.string.sensor_name_network
    override suspend fun getAvailableSensors(): List<SensorManager.BasicSensor> {
        val wifiSensors = listOf(
            wifiConnection,
            bssidState,
            wifiIp,
            wifiLinkSpeed,
            wifiState,
            wifiFrequency,
            wifiSignalStrength,
        )
        val list = if (hasWifi()) {
            val withPublicIp = wifiSensors + publicIp
            if (hasHotspot()) {
                withPublicIp + hotspotState
            } else {
                withPublicIp
            }
        } else {
            listOf(publicIp)
        }
        return list + networkType + ip6Addresses
    }

    override fun requiredPermissions(sensorId: String): Array<String> {
        return when {
            sensorId == hotspotState.id || sensorId == publicIp.id || sensorId == networkType.id -> {
                emptyArray()
            }

            SdkVersion.isAtLeast(Build.VERSION_CODES.Q) -> {
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_BACKGROUND_LOCATION,
                )
            }

            else -> {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }
    }

    override suspend fun requestSensorUpdate() {
        updateHotspotEnabledSensor()
        updateWifiConnectionSensor()
        updateBSSIDSensor()
        updateWifiIPSensor()
        updateWifiLinkSpeedSensor()
        updateWifiSensor()
        updateWifiFrequencySensor()
        updateWifiSignalStrengthSensor()
        updatePublicIpSensor()
        updateNetworkType()
        updateIP6Sensor()
    }

    private fun hasWifi(): Boolean = applicationContext.getSystemService<WifiManager>() != null

    @SuppressLint("PrivateApi")
    private fun hasHotspot(): Boolean {
        // Watch doesn't have hotspot.
        if (applicationContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)) {
            return false
        }
        val wifiManager: WifiManager = applicationContext.getSystemService()!!
        return try {
            wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
            true
        } catch (e: NoSuchMethodException) {
            false
        }
    }
    private suspend fun updateHotspotEnabledSensor() {
        if (!isEnabled(hotspotState)) {
            return
        }
        val wifiManager: WifiManager = applicationContext.getSystemService()!!

        @SuppressLint("PrivateApi")
        val method: Method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
        method.isAccessible = true
        val enabled = method.invoke(wifiManager) as Boolean
        val icon = if (enabled) Mdi.AccessPoint else Mdi.AccessPointOff
        onSensorUpdated(
            hotspotState,
            enabled,
            icon,
            emptyMap(),
        )
    }
    private suspend fun updateWifiConnectionSensor() {
        if (!isEnabled(wifiConnection) || !hasWifi()) {
            return
        }

        var conInfo: WifiInfo? = null
        var ssid = STATE_UNKNOWN
        var connected = false

        if (checkPermission(wifiConnection.id)) {
            @Suppress("DEPRECATION") // Unable to get SSID info (instantly) using callback
            conInfo = applicationContext.getSystemService<WifiManager>()?.connectionInfo

            if (conInfo == null || conInfo.networkId == -1) {
                if (conInfo == null || conInfo.linkSpeed == -1) {
                    ssid = "<not connected>"
                } else {
                    ssid = "<unknown>"
                    connected = true
                }
            } else {
                ssid = conInfo.ssid.removePrefix("\"").removeSuffix("\"")
                connected = true
            }
        }

        val icon = if (connected) Mdi.Wifi else Mdi.WifiOff

        val attributes = conInfo?.let {
            mapOf("is_hidden" to conInfo.hiddenSSID)
        }.orEmpty()

        onSensorUpdated(
            wifiConnection,
            ssid,
            icon,
            attributes,
        )
    }

    private suspend fun updateBSSIDSensor() {
        if (!isEnabled(bssidState) || !hasWifi()) {
            return
        }

        var conInfo: WifiInfo? = null

        if (checkPermission(bssidState.id)) {
            @Suppress("DEPRECATION") // Unable to get BSSID info (instantly) using callback
            conInfo = applicationContext.getSystemService<WifiManager>()?.connectionInfo
        }

        var bssid = if (conInfo?.bssid == null) "<not connected>" else conInfo.bssid

        val settingName = "network_replace_mac_var1:$bssid:"
        val sensorRepository = sensorRepository
        val sensorSettings = sensorRepository.getSettings(bssidState.id)
        val getCurrentBSSID = sensorSettings.first { it.name == SETTING_GET_CURRENT_BSSID }.value
        val currentSetting = sensorSettings.firstOrNull { it.name == settingName }?.value ?: ""
        if (getCurrentBSSID == "true") {
            if (currentSetting == "") {
                sensorRepository.updateSettingValue(bssidState.id, SETTING_GET_CURRENT_BSSID, "false")
                sensorRepository.addDynamicSetting(
                    SensorSetting(bssidState.id, settingName, bssid, SensorSettingType.STRING),
                )
            }
        } else {
            if (currentSetting != "") {
                bssid = currentSetting
            } else {
                sensorRepository.removeSetting(bssidState.id, settingName)
            }
        }

        val icon = if (bssid != "<not connected>") Mdi.Wifi else Mdi.WifiOff
        onSensorUpdated(
            bssidState,
            bssid,
            icon,
            emptyMap(),
        )
    }

    private suspend fun updateWifiIPSensor() {
        if (!isEnabled(wifiIp) || !hasWifi()) {
            return
        }

        var deviceIp = STATE_UNKNOWN

        if (checkPermission(wifiIp.id)) {
            val conInfo = getWifiConnectionInfo()

            deviceIp = if (conInfo == null || (conInfo.networkId == -1 && conInfo.linkSpeed == -1)) {
                "<not connected>"
            } else {
                if (SdkVersion.isAtLeast(Build.VERSION_CODES.Q)) {
                    val connectivityManager = applicationContext.getSystemService<ConnectivityManager>()
                    connectivityManager?.activeNetwork?.let {
                        // Get the IPv4 address without prefix length
                        connectivityManager.getLinkProperties(it)?.linkAddresses
                            ?.firstOrNull { address -> !address.toString().contains(":") }
                            ?.toString()?.split("/")?.get(0)
                    } ?: ""
                } else {
                    @Suppress("DEPRECATION")
                    getIpAddress(conInfo.ipAddress)
                }
            }
        }

        onSensorUpdated(
            wifiIp,
            deviceIp,
            wifiIp.statelessIcon,
            emptyMap(),
        )
    }

    private suspend fun updateIP6Sensor() {
        if (!isEnabled(ip6Addresses)) {
            return
        }
        var ipAddressList: List<String> = ArrayList()
        var totalAddresses = 0

        if (checkPermission(ip6Addresses.id)) {
            val connectivityManager = applicationContext.getSystemService<ConnectivityManager>()
            val activeNetwork = connectivityManager?.activeNetwork
            val ipAddresses = connectivityManager?.getLinkProperties(activeNetwork)?.linkAddresses
            if (!ipAddresses.isNullOrEmpty()) {
                val ip6Addresses = ipAddresses.filter { linkAddress -> linkAddress.address is Inet6Address }
                if (ip6Addresses.isNotEmpty()) {
                    ipAddressList =
                        ipAddressList.plus(elements = ip6Addresses.map { linkAddress -> linkAddress.toString() })
                    totalAddresses += ip6Addresses.size
                }
            }
        }
        onSensorUpdated(
            ip6Addresses,
            totalAddresses,
            ip6Addresses.statelessIcon,
            mapOf(
                ATTRIBUTE_IP6_ADDRESSES to ipAddressList,
            ),
            forceUpdate = hasIp6AddressesChanged(ipAddressList),
        )
    }

    private suspend fun hasIp6AddressesChanged(currentAddresses: List<String>): Boolean {
        val enabledSensorsWithAttributes = sensorRepository
            .getFull(ip6Addresses.id)
            .filterKeys { it.enabled }
        if (enabledSensorsWithAttributes.isEmpty()) {
            return false
        }
        val currentAddressSet = currentAddresses.toSet()
        return enabledSensorsWithAttributes.values.any { attributes ->
            val storedRaw = attributes
                .firstOrNull { it.name == ATTRIBUTE_IP6_ADDRESSES }
                ?.value
                ?: return@any true
            val storedAddresses = try {
                kotlinJsonMapper.decodeFromString<List<String>>(storedRaw)
            } catch (e: SerializationException) {
                Timber.w(
                    "Unable to parse stored $ATTRIBUTE_IP6_ADDRESSES attribute: ${sensitive {
                        e.message.orEmpty()
                    }}",
                )
                return@any true
            }
            storedAddresses.toSet() != currentAddressSet
        }
    }

    private suspend fun updateWifiLinkSpeedSensor() {
        if (!isEnabled(wifiLinkSpeed) || !hasWifi()) {
            return
        }

        var linkSpeed = 0
        var rssi = -1

        if (checkPermission(wifiLinkSpeed.id)) {
            val conInfo = getWifiConnectionInfo()

            linkSpeed = if (conInfo == null || conInfo.linkSpeed == -1) {
                0
            } else {
                conInfo.linkSpeed
            }

            if (conInfo != null && (conInfo.networkId != -1 || conInfo.linkSpeed != -1)) {
                rssi = conInfo.rssi
            }
        }

        var signalStrength = -1
        if (rssi != -1) {
            @Suppress("DEPRECATION") // Always use 4 levels instead of depending on device
            signalStrength = WifiManager.calculateSignalLevel(rssi, 4)
        }

        val iconName = "mdi:wifi-strength-" + when (signalStrength) {
            -1 -> "off"
            0 -> "outline"
            else -> signalStrength
        }
        val icon = Mdi.fromHaName(iconName) ?: wifiLinkSpeed.statelessIcon

        onSensorUpdated(
            wifiLinkSpeed,
            linkSpeed,
            icon,
            emptyMap(),
        )
    }

    private suspend fun updateWifiSensor() {
        if (!isEnabled(wifiState) || !hasWifi()) {
            return
        }

        var wifiEnabled = false

        if (checkPermission(wifiState.id)) {
            val wifiManager =
                applicationContext.getSystemService<WifiManager>()!!

            wifiEnabled = wifiManager.isWifiEnabled
        }
        val icon = if (wifiEnabled) Mdi.Wifi else Mdi.WifiOff

        onSensorUpdated(
            wifiState,
            wifiEnabled,
            icon,
            emptyMap(),
        )
    }

    private suspend fun updateWifiFrequencySensor() {
        if (!isEnabled(wifiFrequency) || !hasWifi()) {
            return
        }

        var frequency = 0

        if (checkPermission(wifiFrequency.id)) {
            val conInfo = getWifiConnectionInfo()

            frequency = if (conInfo == null || (conInfo.networkId == -1 && conInfo.linkSpeed == -1)) {
                0
            } else {
                conInfo.frequency
            }
        }

        onSensorUpdated(
            wifiFrequency,
            frequency,
            wifiFrequency.statelessIcon,
            emptyMap(),
        )
    }

    private suspend fun updateWifiSignalStrengthSensor() {
        if (!isEnabled(wifiSignalStrength) || !hasWifi()) {
            return
        }

        var rssi = -1

        if (checkPermission(wifiSignalStrength.id)) {
            val conInfo = getWifiConnectionInfo()

            if (conInfo != null && (conInfo.networkId != -1 || conInfo.linkSpeed != -1)) {
                rssi = conInfo.rssi
            }
        }

        var signalStrength = -1
        if (rssi != -1) {
            @Suppress("DEPRECATION") // Always use 4 levels instead of depending on device
            signalStrength = WifiManager.calculateSignalLevel(rssi, 4)
        }

        val iconName = "mdi:wifi-strength-" + when (signalStrength) {
            -1 -> "off"
            0 -> "outline"
            else -> signalStrength
        }
        val icon = Mdi.fromHaName(iconName) ?: wifiSignalStrength.statelessIcon

        onSensorUpdated(
            wifiSignalStrength,
            rssi,
            icon,
            emptyMap(),
        )
    }

    private fun getIpAddress(ip: Int): String {
        return (ip and 0xFF).toString() + "." +
            (ip shr 8 and 0xFF) + "." +
            (ip shr 16 and 0xFF) + "." +
            (ip shr 24 and 0xFF)
    }

    private suspend fun updatePublicIpSensor() {
        if (!isEnabled(publicIp)) {
            return
        }

        var ip = STATE_UNKNOWN
        val client = OkHttpClient()
        val request = Request.Builder().url("https://api.ipify.org?format=json").build()

        suspendCancellableCoroutine { continuation ->
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    Timber.e(e, "Error getting response from external service")
                    continuation.resume(Unit) { _, _, _ ->
                        // no-op
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!response.isSuccessful) throw IOException("Unexpected response code $response")
                    try {
                        val jsonObject = response.body.string().toJsonObjectOrNull()
                        ip = jsonObject?.getStringOrElse("ip", "") ?: ""
                    } catch (e: SerializationException) {
                        Timber.e(e, "Unable to parse ip address from response")
                    }

                    continuation.resume(Unit) { _, _, _ ->
                        // no-op
                    }
                }
            })
        }
        onSensorUpdated(
            publicIp,
            ip,
            publicIp.statelessIcon,
            emptyMap(),
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun updateNetworkType() {
        if (!isEnabled(networkType)) {
            return
        }

        val connectivityManager = applicationContext.getSystemService<ConnectivityManager>()
        val activeNetwork = connectivityManager?.activeNetwork
        val capabilities = connectivityManager?.getNetworkCapabilities(activeNetwork)

        var networkCapability = STATE_UNAVAILABLE
        var metered = false
        if (capabilities != null) {
            networkCapability =
                when {
                    (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) -> "bluetooth"
                    (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) -> "cellular"
                    (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) -> "ethernet"
                    (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_LOWPAN)) -> "lowpan"
                    (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_USB)) -> "usb"
                    (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) -> "vpn"
                    (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) -> "wifi"
                    (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI_AWARE)) -> "wifi_aware"
                    else -> STATE_UNKNOWN
                }

            metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }

        val icon = when (networkCapability) {
            "bluetooth" -> Mdi.Bluetooth
            "cellular" -> Mdi.SignalCellular3
            "ethernet" -> Mdi.Ethernet
            "usb" -> Mdi.Usb
            "wifi", "wifi_aware" -> Mdi.Wifi
            else -> Mdi.Network
        }

        onSensorUpdated(
            networkType,
            networkCapability,
            icon,
            mapOf(
                "metered" to metered,
                "options" to listOf("bluetooth", "cellular", "ethernet", "lowpan", "usb", "vpn", "wifi", "wifi_aware"),
            ),
        )
    }

    /** Get WiFi connection info (without location data such as (B)SSID on Android >=S) */
    private fun getWifiConnectionInfo(): WifiInfo? = if (SdkVersion.isAtLeast(Build.VERSION_CODES.Q)) {
        val connectivityManager = applicationContext.getSystemService<ConnectivityManager>()
        connectivityManager?.activeNetwork?.let {
            val info = connectivityManager.getNetworkCapabilities(it)?.transportInfo

            // If WifiInfo is null default to the deprecated method as a fix for some devices that may return null
            @Suppress("DEPRECATION")
            return@let info as? WifiInfo
                ?: applicationContext.getSystemService<WifiManager>()?.connectionInfo
        }
    } else {
        @Suppress("DEPRECATION")
        applicationContext.getSystemService<WifiManager>()?.connectionInfo
    }
}

package io.homeassistant.companion.android.common.sensors

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process.myPid
import android.os.Process.myUid
import androidx.core.content.getSystemService
import io.github.timoptr.mdiicons.MdiIcon
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.AnySerializer
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.common.util.mdiName
import io.homeassistant.companion.android.database.sensor.Attribute
import io.homeassistant.companion.android.database.sensor.SensorSettingType
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

interface SensorManager {

    companion object {
        const val ENTITY_CATEGORY_DIAGNOSTIC = "diagnostic"
        const val STATE_CLASS_MEASUREMENT = "measurement"
        const val STATE_CLASS_TOTAL_INCREASING = "total_increasing"
        const val SENSOR_LISTENER_TIMEOUT = 60000
    }

    val name: Int

    // TODO any reason to use mainScope here and not iO? https://github.com/home-assistant/android/issues/5585
    val sensorWorkerScope: CoroutineScope
        get() = CoroutineScope(Dispatchers.Main + Job())

    val applicationContext: Context

    val sensorRepository: SensorRepository

    val serverManager: ServerManager

    data class BasicSensor(
        val id: String,
        val type: String,
        val name: Int = commonR.string.sensor,
        val descriptionId: Int = commonR.string.sensor_description_none,
        val statelessIcon: MdiIcon,
        val deviceClass: String? = null,
        val unitOfMeasurement: String? = null,
        val docsLink: String? = null,
        val stateClass: String? = null,
        val entityCategory: String? = null,
        val updateType: UpdateType = UpdateType.WORKER,
        val enabledByDefault: Boolean = false,
        val settings: List<Setting> = emptyList(),
    ) {
        /**
         * Declaration of a setting exposed by a [BasicSensor].
         *
         * Each subtype carries only the data its kind of setting supports and maps to the
         * [SensorSettingType] persisted alongside the value.
         */
        sealed interface Setting {
            val name: String

            /** Whether the setting is shown to the user until they hide it. */
            val enabledByDefault: Boolean

            /** Type persisted in the database and used by the settings screen to render the setting. */
            val type: SensorSettingType

            /** Value used until the user changes the setting. */
            val defaultValue: String

            data class Toggle(
                override val name: String,
                val default: Boolean,
                override val enabledByDefault: Boolean = true,
            ) : Setting {
                override val type = SensorSettingType.TOGGLE
                override val defaultValue = default.toString()
            }

            data class Number(
                override val name: String,
                val default: Int,
                override val enabledByDefault: Boolean = true,
            ) : Setting {
                override val type = SensorSettingType.NUMBER
                override val defaultValue = default.toString()
            }

            data class Decimal(
                override val name: String,
                val default: Double,
                override val enabledByDefault: Boolean = true,
            ) : Setting {
                override val type = SensorSettingType.NUMBER
                override val defaultValue = default.toString()
            }

            data class Text(
                override val name: String,
                override val defaultValue: String = "",
                override val enabledByDefault: Boolean = true,
            ) : Setting {
                override val type = SensorSettingType.STRING
            }

            /**
             * Single choice among a fixed set of [entries]. The other list types resolve their entries when
             * displayed, so this is the only setting that declares them.
             */
            data class Options(
                override val name: String,
                override val defaultValue: String,
                val entries: List<String>,
                override val enabledByDefault: Boolean = true,
            ) : Setting {
                override val type = SensorSettingType.LIST
            }

            /** Installed applications, listed when the setting is displayed. */
            data class Apps(
                override val name: String,
                override val defaultValue: String = "",
                override val enabledByDefault: Boolean = true,
            ) : Setting {
                override val type = SensorSettingType.LIST_APPS
            }

            /** Known Bluetooth devices, listed when the setting is displayed. */
            data class BluetoothDevices(
                override val name: String,
                override val defaultValue: String = "",
                override val enabledByDefault: Boolean = true,
            ) : Setting {
                override val type = SensorSettingType.LIST_BLUETOOTH
            }

            /** Zones of the configured servers, listed when the setting is displayed. */
            data class Zones(
                override val name: String,
                override val defaultValue: String = "",
                override val enabledByDefault: Boolean = true,
            ) : Setting {
                override val type = SensorSettingType.LIST_ZONES
            }

            /** Beacons seen by the device, listed when the setting is displayed. */
            data class Beacons(
                override val name: String,
                override val defaultValue: String = "",
                override val enabledByDefault: Boolean = true,
            ) : Setting {
                override val type = SensorSettingType.LIST_BEACONS
            }
        }

        enum class UpdateType {
            INTENT,
            INTENT_ONLY,
            WORKER,
            LOCATION,
            CUSTOM,
        }
    }

    /**
     * URL to a documentation page that describes this sensor
     */
    fun docsLink(): String {
        return "https://companion.home-assistant.io/docs/core/sensors"
    }

    /**
     * Get list of Android permissions that are required to use this sensor
     */
    fun requiredPermissions(sensorId: String): Array<String>

    suspend fun checkPermission(sensorId: String): Boolean {
        return requiredPermissions(sensorId).all {
            if (sensorId != "last_used_app") {
                applicationContext.checkPermission(it, myPid(), myUid()) == PackageManager.PERMISSION_GRANTED
            } else {
                checkUsageStatsPermission()
            }
        }
    }

    fun checkUsageStatsPermission(): Boolean {
        val pm = applicationContext.packageManager
        val appInfo = if (SdkVersion.isAtLeast(Build.VERSION_CODES.TIRAMISU)) {
            pm.getApplicationInfo(applicationContext.packageName, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(applicationContext.packageName, 0)
        }
        val appOpsManager = applicationContext.getSystemService<AppOpsManager>()
        val mode = if (SdkVersion.isAtLeast(Build.VERSION_CODES.Q)) {
            appOpsManager?.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, appInfo.uid, appInfo.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOpsManager?.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, appInfo.uid, appInfo.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * @return `true` if this sensor is enabled on any server.
     */
    suspend fun isEnabled(basicSensor: BasicSensor): Boolean {
        if (!checkPermission(basicSensor.id)) return false
        return sensorRepository.get(basicSensor.id).any { it.enabled }
    }

    /**
     * @return `true` if this sensor is enabled for the specified server.
     */
    suspend fun isEnabled(basicSensor: BasicSensor, serverId: Int): Boolean {
        if (!checkPermission(basicSensor.id)) return false
        return sensorRepository.get(basicSensor.id, serverId)?.enabled == true
    }

    /** @return Set of server IDs for which this sensor is enabled */
    suspend fun getEnabledServers(basicSensor: BasicSensor): Set<Int> {
        if (!checkPermission(basicSensor.id)) return emptySet()
        return sensorRepository.get(basicSensor.id).filter { it.enabled }.map { it.serverId }
            .toSet()
    }

    /**
     * Request to update a sensor, including any broadcast intent which may have triggered the request
     * The intent will be null if the update is being done on a timer, rather than as a result
     * of a broadcast being received.
     */
    suspend fun requestSensorUpdate(intent: Intent?) {
        // Few sensors care about the intent, so allow them to just implement the interface that
        // does not get passed that parameter.
        requestSensorUpdate()
    }

    /**
     * Request to update a sensor, without a corresponding broadcast intent.
     */
    suspend fun requestSensorUpdate()

    suspend fun getAvailableSensors(): List<BasicSensor>

    /**
     * Check if the user's device supports this type of sensor
     */
    fun hasSensor(): Boolean {
        return true
    }

    /** @return `true` if this manager owns the sensor [sensorId] and the user's device supports it. */
    suspend fun hasBasicSensor(sensorId: String): Boolean {
        return getAvailableSensors().any { it.id == sensorId } && hasSensor()
    }

    suspend fun isSettingEnabled(sensor: BasicSensor, settingName: String): Boolean {
        val setting = sensorRepository
            .getSettings(sensor.id)
            .firstOrNull { it.name == settingName }
        return setting?.enabled ?: false
    }

    suspend fun enableDisableSetting(sensor: BasicSensor, settingName: String, enabled: Boolean) {
        val settingEnabled = isSettingEnabled(sensor, settingName)
        if (enabled &&
            !settingEnabled ||
            !enabled &&
            settingEnabled
        ) {
            sensorRepository.updateSettingEnabled(sensor.id, settingName, enabled)
        }
    }

    suspend fun getToggleSetting(sensor: BasicSensor, settingName: String): Boolean {
        return getSetting(sensor, settingName).toBoolean()
    }

    suspend fun getNumberSetting(sensor: BasicSensor, settingName: String): Int {
        val definition = settingDefinition(sensor, settingName)
        if (definition !is BasicSensor.Setting.Number) {
            FailFast.fail { "Setting for sensor id=${sensor.id}, name=$settingName is not declared as a number" }
            return 0
        }
        return getSetting(sensor, settingName).toIntOrNull() ?: definition.default
    }

    suspend fun getDecimalSetting(sensor: BasicSensor, settingName: String): Double {
        val definition = settingDefinition(sensor, settingName)
        if (definition !is BasicSensor.Setting.Decimal) {
            FailFast.fail { "Setting for sensor id=${sensor.id}, name=$settingName is not declared as a decimal" }
            return 0.0
        }
        return getSetting(sensor, settingName).toDoubleOrNull() ?: definition.default
    }

    /** Get the effective value of a declared setting. */
    suspend fun getSetting(sensor: BasicSensor, settingName: String): String {
        val value = sensorRepository
            .getSettings(sensor.id)
            .firstOrNull { it.name == settingName }
            ?.value
        if (value != null) return value

        FailFast.fail { "No setting defined for sensor id=${sensor.id}, name=$settingName" }
        return ""
    }

    private fun settingDefinition(sensor: BasicSensor, settingName: String): BasicSensor.Setting? {
        return sensor.settings.firstOrNull { it.name == settingName }
    }

    suspend fun onSensorUpdated(
        basicSensor: BasicSensor,
        state: Any,
        mdiIcon: MdiIcon,
        attributes: Map<String, Any?>,
        forceUpdate: Boolean = false,
    ) = withContext(Dispatchers.Default) {
        val sensors = sensorRepository.get(basicSensor.id)
        if (sensors.isEmpty()) return@withContext

        sensors.forEach {
            val sensor = it.copy(
                state = state.toString(),
                stateType = when (state) {
                    is Boolean -> "boolean"
                    is Int -> "int"
                    is Number -> "float"
                    is String -> "string"
                    else -> throw IllegalArgumentException("Unknown Sensor State Type")
                },
                type = basicSensor.type,
                icon = mdiIcon.mdiName,
                name = basicSensor.name.toString(),
                deviceClass = basicSensor.deviceClass,
                unitOfMeasurement = basicSensor.unitOfMeasurement,
                stateClass = basicSensor.stateClass,
                entityCategory = basicSensor.entityCategory,
                lastSentState = if (forceUpdate) null else it.lastSentState,
                lastSentIcon = if (forceUpdate) null else it.lastSentIcon,
            )
            sensorRepository.update(sensor)
        }
        sensorRepository.replaceAllAttributes(
            basicSensor.id,
            attributes = mapAttributes(basicSensor.id, attributes),
        )
    }

    /**
     * Returns whether the persisted attributes for any enabled instance of [basicSensor] differ
     * from [attributes]. Useful for sensors that need to pass `forceUpdate = true` to
     * [onSensorUpdated] when attributes change without a state change.
     */
    suspend fun haveAttributesChanged(basicSensor: BasicSensor, attributes: Map<String, Any?>): Boolean =
        withContext(Dispatchers.Default) {
            val enabledSensorsWithAttributes = sensorRepository
                .getFull(basicSensor.id)
                .filterKeys { it.enabled }
            if (enabledSensorsWithAttributes.isEmpty()) {
                return@withContext false
            }
            val newAttributes = mapAttributes(basicSensor.id, attributes).toSet()
            enabledSensorsWithAttributes.values.any { storedAttributes ->
                storedAttributes.toSet() != newAttributes
            }
        }

    private fun mapAttributes(sensorId: String, attributes: Map<String, Any?>): List<Attribute> {
        return attributes.map { item ->
            val valueType = attributeValueType(item.value)
            val value =
                when {
                    valueType == "liststring" ->
                        kotlinJsonMapper.encodeToString((item.value as List<*>).map { it.toString() })

                    valueType.startsWith("list") ->
                        kotlinJsonMapper.encodeToString(AnySerializer, item.value)

                    else ->
                        item.value.toString()
                }

            Attribute(
                sensorId,
                item.key,
                value,
                valueType,
            )
        }
    }

    private fun attributeValueType(value: Any?): String = when (value) {
        is Boolean -> "boolean"
        is Int -> "int"
        is Long -> "long"
        is Number -> "float"
        is List<*> -> when {
            value.all { it is Boolean } -> "listboolean"
            value.all { it is Int } -> "listint"
            value.all { it is Long } -> "listlong"
            value.all { it is Number } -> "listfloat"
            else -> "liststring"
        }

        else -> "string" // Always default to String for attributes
    }
}

fun SensorManager.id(): String {
    val simpleName = this::class.simpleName ?: this::class.java.name
    return simpleName.lowercase(Locale.US).replace(" ", "_")
}

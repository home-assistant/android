package io.homeassistant.companion.android.common.sensors

import android.content.Context
import android.os.Environment
import android.os.StatFs
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Harddisk
import io.github.timoptr.mdiicons.generated.MicroSd
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import timber.log.Timber

@Singleton
class StorageSensorManager @Inject constructor(
    @ApplicationContext override val applicationContext: Context,
    override val sensorRepository: SensorRepository,
    override val serverManager: ServerManager,
) : SensorManager {
    companion object {

        @ProvidesSensor
        internal val storageSensor = SensorManager.BasicSensor(
            "storage_sensor",
            "sensor",
            commonR.string.basic_sensor_name_internal_storage,
            commonR.string.sensor_description_internal_storage,
            Mdi.Harddisk,
            unitOfMeasurement = "%",
            stateClass = SensorManager.STATE_CLASS_MEASUREMENT,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
        )

        @ProvidesSensor
        internal val externalStorage = SensorManager.BasicSensor(
            "external_storage",
            "sensor",
            commonR.string.basic_sensor_name_external_storage,
            commonR.string.sensor_description_external_storage,
            Mdi.MicroSd,
            unitOfMeasurement = "%",
            stateClass = SensorManager.STATE_CLASS_MEASUREMENT,
            entityCategory = SensorManager.ENTITY_CATEGORY_DIAGNOSTIC,
        )

        private fun getExternalStoragePathIfAvailable(applicationContext: Context): File? {
            val pathsSD = applicationContext.getExternalFilesDirs(null)
            var removable: Boolean
            var externalPath: File? = null
            Timber.d("PATHS SD ${pathsSD.size}")
            for (item in pathsSD) {
                if (item != null) {
                    Timber.d(
                        "PATH $item is mounted ${Environment.getExternalStorageState(
                            item,
                        ) == Environment.MEDIA_MOUNTED} and removable is ${Environment.isExternalStorageRemovable(
                            item,
                        )}",
                    )
                    if (Environment.getExternalStorageState(item) == Environment.MEDIA_MOUNTED) {
                        removable = Environment.isExternalStorageRemovable(item)
                        if (removable) {
                            externalPath = item
                        }
                    }
                }
            }
            return externalPath
        }
    }

    override fun docsLink(): String {
        return "https://companion.home-assistant.io/docs/core/sensors#storage-sensor"
    }
    override val name: Int
        get() = commonR.string.sensor_name_storage
    override suspend fun getAvailableSensors(): List<SensorManager.BasicSensor> {
        return listOf(storageSensor, externalStorage)
    }

    override fun requiredPermissions(sensorId: String): Array<String> {
        return emptyArray()
    }

    override suspend fun requestSensorUpdate() {
        updateInternalStorageSensor()
        updateExternalStorageSensor()
    }

    private suspend fun updateInternalStorageSensor() {
        if (!isEnabled(storageSensor)) {
            return
        }

        val path = Environment.getDataDirectory()
        val internalStorageStats = getStorageStats(path)

        onSensorUpdated(
            storageSensor,
            internalStorageStats.percentage,
            storageSensor.statelessIcon,
            mapOf(
                "Free internal storage" to internalStorageStats.freeBytes,
                "Total internal storage" to internalStorageStats.totalBytes,
            ),
        )
    }

    private suspend fun updateExternalStorageSensor() {
        if (!isEnabled(externalStorage)) {
            return
        }

        val externalStoragePath = getExternalStoragePathIfAvailable(applicationContext)
        val externalStorageStats = externalStoragePath?.let {
            getStorageStats(it)
        }

        onSensorUpdated(
            externalStorage,
            externalStorageStats?.percentage ?: 0,
            externalStorage.statelessIcon,
            mapOf(
                "free_external_storage" to (externalStorageStats?.freeBytes ?: "No SD Card"),
                "total_external_storage" to (externalStorageStats?.totalBytes ?: "No SD Card"),
            ),
        )
    }

    private fun formatSize(size: Long): String {
        var suffix = ""

        var sizeLong = size
        if (sizeLong >= 1024) {
            suffix = "KB"
            sizeLong /= 1024
            if (sizeLong >= 1024) {
                suffix = "MB"
                sizeLong /= 1024
                if (sizeLong >= 1024) {
                    suffix = "GB"
                    sizeLong /= 1024
                }
            }
        }

        val sizeWithThousandsSeparator = String.format(Locale.getDefault(), "%,d", sizeLong)
        return "$sizeWithThousandsSeparator$suffix"
    }

    private data class StorageStats(val totalBytes: String, val freeBytes: String, val percentage: Int)

    private fun getStorageStats(path: File) = with(StatFs(path.path)) {
        StorageStats(
            totalBytes = formatSize(blockCountLong * blockSizeLong),
            freeBytes = formatSize(availableBlocksLong * blockSizeLong),
            percentage = ((availableBlocksLong.toDouble() / blockCountLong.toDouble()) * 100).roundToInt(),
        )
    }
}

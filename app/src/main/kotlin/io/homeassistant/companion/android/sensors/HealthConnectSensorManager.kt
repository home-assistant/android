package io.homeassistant.companion.android.sensors

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.VisibleForTesting
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BasalBodyTemperatureRecord
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyTemperatureMeasurementLocation
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.BodyWaterMassRecord
import androidx.health.connect.client.records.BoneMassRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ReadRecordsResponse
import androidx.health.connect.client.time.TimeRangeFilter
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.AccountVoice
import io.github.timoptr.mdiicons.generated.Bone
import io.github.timoptr.mdiicons.generated.CupWater
import io.github.timoptr.mdiicons.generated.Diabetes
import io.github.timoptr.mdiicons.generated.ElevationRise
import io.github.timoptr.mdiicons.generated.Fire
import io.github.timoptr.mdiicons.generated.Heart
import io.github.timoptr.mdiicons.generated.HeartPulse
import io.github.timoptr.mdiicons.generated.HumanMaleHeight
import io.github.timoptr.mdiicons.generated.MapMarkerDistance
import io.github.timoptr.mdiicons.generated.ScaleBathroom
import io.github.timoptr.mdiicons.generated.Sleep
import io.github.timoptr.mdiicons.generated.Stairs
import io.github.timoptr.mdiicons.generated.Thermometer
import io.github.timoptr.mdiicons.generated.Walk
import io.github.timoptr.mdiicons.generated.Water
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.sensors.ProvidesSensor
import io.homeassistant.companion.android.common.sensors.SensorManager
import io.homeassistant.companion.android.common.sensors.SensorRepository
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.common.util.STATE_UNKNOWN
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.toKotlinDuration
import timber.log.Timber

@Singleton
class HealthConnectSensorManager @VisibleForTesting internal constructor(
    override val applicationContext: Context,
    override val sensorRepository: SensorRepository,
    override val serverManager: ServerManager,
    private val clock: Clock,
) : SensorManager {
    @Inject
    constructor(
        @ApplicationContext applicationContext: Context,
        sensorRepository: SensorRepository,
        serverManager: ServerManager,
    ) : this(applicationContext, sensorRepository, serverManager, Clock.systemDefaultZone())
    companion object {
        fun getPermissionIntent(): Intent? = Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)

        fun getPermissionResultContract(): ActivityResultContract<Set<String>, Set<String>>? =
            PermissionController.createRequestPermissionResultContract()

        @ProvidesSensor
        val activeCaloriesBurned = SensorManager.BasicSensor(
            id = "health_connect_active_calories_burned",
            type = "sensor",
            commonR.string.basic_sensor_name_active_calories_burned,
            commonR.string.sensor_description_active_calories_burned,
            Mdi.Fire,
            "energy",
            unitOfMeasurement = "kcal",
        )

        @ProvidesSensor
        val basalBodyTemperature = SensorManager.BasicSensor(
            id = "health_connect_basal_body_temperature",
            type = "sensor",
            commonR.string.basic_sensor_name_basal_body_temperature,
            commonR.string.sensor_description_basal_body_temperature,
            Mdi.Thermometer,
            deviceClass = "temperature",
            unitOfMeasurement = "°C",
        )

        @ProvidesSensor
        val basalMetabolicRate = SensorManager.BasicSensor(
            id = "health_connect_basal_metabolic_rate",
            type = "sensor",
            commonR.string.basic_sensor_name_basal_metabolic_rate,
            commonR.string.sensor_description_basal_metabolic_rate,
            Mdi.Fire,
            unitOfMeasurement = "kcal/day",
        )

        @ProvidesSensor
        val bloodGlucose = SensorManager.BasicSensor(
            id = "health_connect_blood_glucose",
            type = "sensor",
            commonR.string.basic_sensor_name_blood_glucose,
            commonR.string.sensor_description_blood_glucose,
            Mdi.Diabetes,
            deviceClass = "blood_glucose_concentration",
            unitOfMeasurement = "mg/dL",
        )

        @ProvidesSensor
        val bodyFat = SensorManager.BasicSensor(
            id = "health_connect_body_fat",
            type = "sensor",
            commonR.string.basic_sensor_name_body_fat,
            commonR.string.sensor_description_body_fat,
            Mdi.ScaleBathroom,
            unitOfMeasurement = "%",
        )

        @ProvidesSensor
        val bodyWaterMass = SensorManager.BasicSensor(
            id = "health_connect_body_water_mass",
            type = "sensor",
            commonR.string.basic_sensor_name_body_water_mass,
            commonR.string.sensor_description_body_water_mass,
            Mdi.Water,
            deviceClass = "weight",
            unitOfMeasurement = "g",
        )

        @ProvidesSensor
        val bodyTemperature = SensorManager.BasicSensor(
            id = "health_connect_body_temperature",
            type = "sensor",
            commonR.string.basic_sensor_name_body_temperature,
            commonR.string.sensor_description_body_temperature,
            Mdi.Thermometer,
            deviceClass = "temperature",
            unitOfMeasurement = "°C",
        )

        @ProvidesSensor
        val boneMass = SensorManager.BasicSensor(
            id = "health_connect_bone_mass",
            type = "sensor",
            commonR.string.basic_sensor_name_bone_mass,
            commonR.string.sensor_description_bone_mass,
            Mdi.Bone,
            deviceClass = "weight",
            unitOfMeasurement = "g",
        )

        @ProvidesSensor
        val dailySleepDuration = SensorManager.BasicSensor(
            id = "health_connect_daily_sleep_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_sleep_duration,
            commonR.string.sensor_description_daily_sleep_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val dailySleepLightDuration = SensorManager.BasicSensor(
            id = "health_connect_daily_sleep_light_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_sleep_light_duration,
            commonR.string.sensor_description_daily_sleep_light_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val dailySleepDeepDuration = SensorManager.BasicSensor(
            id = "health_connect_daily_sleep_deep_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_sleep_deep_duration,
            commonR.string.sensor_description_daily_sleep_deep_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val dailySleepRemDuration = SensorManager.BasicSensor(
            id = "health_connect_daily_sleep_rem_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_sleep_rem_duration,
            commonR.string.sensor_description_daily_sleep_rem_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val dailySleepAwakeDuration = SensorManager.BasicSensor(
            id = "health_connect_daily_sleep_awake_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_sleep_awake_duration,
            commonR.string.sensor_description_daily_sleep_awake_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val dailySleepAwakeInBedDuration = SensorManager.BasicSensor(
            id = "health_connect_daily_sleep_awake_in_bed_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_sleep_awake_in_bed_duration,
            commonR.string.sensor_description_daily_sleep_awake_in_bed_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val dailySleepOutOfBedDuration = SensorManager.BasicSensor(
            id = "health_connect_daily_sleep_out_of_bed_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_sleep_out_of_bed_duration,
            commonR.string.sensor_description_daily_sleep_out_of_bed_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val dailySleepUnspecifiedDuration = SensorManager.BasicSensor(
            id = "health_connect_daily_sleep_unspecified_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_sleep_unspecified_duration,
            commonR.string.sensor_description_daily_sleep_unspecified_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val dailySleepUnknownDuration = SensorManager.BasicSensor(
            id = "health_connect_daily_sleep_unknown_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_sleep_unknown_duration,
            commonR.string.sensor_description_daily_sleep_unknown_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val diastolicBloodPressure = SensorManager.BasicSensor(
            id = "health_connect_diastolic_blood_pressure",
            type = "sensor",
            commonR.string.basic_sensor_name_diastolic_blood_pressure,
            commonR.string.sensor_description_diastolic_blood_pressure,
            Mdi.HeartPulse,
            deviceClass = "pressure",
            unitOfMeasurement = "mmHg",
        )

        @ProvidesSensor
        val distance = SensorManager.BasicSensor(
            id = "health_connect_distance",
            type = "sensor",
            commonR.string.sensor_name_daily_distance,
            commonR.string.sensor_description_distance,
            Mdi.MapMarkerDistance,
            deviceClass = "distance",
            unitOfMeasurement = "m",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val elevationGained = SensorManager.BasicSensor(
            id = "health_connect_elevation_gained",
            type = "sensor",
            commonR.string.basic_sensor_name_daily_elevation_gained,
            commonR.string.sensor_description_elevation_gained,
            Mdi.ElevationRise,
            deviceClass = "distance",
            unitOfMeasurement = "m",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val floorsClimbed = SensorManager.BasicSensor(
            id = "health_connect_floors_climbed",
            type = "sensor",
            commonR.string.sensor_name_daily_floors,
            commonR.string.sensor_description_floors_climbed,
            Mdi.Stairs,
            unitOfMeasurement = "floors",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val heartRate = SensorManager.BasicSensor(
            id = "health_connect_heart_rate",
            type = "sensor",
            commonR.string.sensor_name_heart_rate,
            commonR.string.sensor_description_health_connect_heart_rate,
            Mdi.HeartPulse,
            unitOfMeasurement = "bpm",
        )

        @ProvidesSensor
        val heartRateVariability = SensorManager.BasicSensor(
            id = "health_connect_heart_rate_variability",
            type = "sensor",
            commonR.string.basic_sensor_name_heart_rate_variability,
            commonR.string.sensor_description_heart_rate_variability,
            Mdi.HeartPulse,
            deviceClass = "duration",
            unitOfMeasurement = "ms",
        )

        @ProvidesSensor
        val height = SensorManager.BasicSensor(
            id = "health_connect_height",
            type = "sensor",
            commonR.string.basic_sensor_name_height,
            commonR.string.sensor_description_height,
            Mdi.HumanMaleHeight,
            deviceClass = "distance",
            unitOfMeasurement = "m",
        )

        @ProvidesSensor
        val hydration = SensorManager.BasicSensor(
            id = "health_connect_hydration",
            type = "sensor",
            commonR.string.basic_sensor_name_hydration,
            commonR.string.sensor_description_hydration,
            Mdi.CupWater,
            unitOfMeasurement = "mL",
            deviceClass = "volume",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val leanBodyMass = SensorManager.BasicSensor(
            id = "health_connect_lean_body_mass",
            type = "sensor",
            commonR.string.basic_sensor_name_lean_body_mass,
            commonR.string.sensor_description_lean_body_mass,
            Mdi.ScaleBathroom,
            deviceClass = "weight",
            unitOfMeasurement = "g",
        )

        @ProvidesSensor
        val oxygenSaturation = SensorManager.BasicSensor(
            id = "health_connect_oxygen_saturation",
            type = "sensor",
            commonR.string.basic_sensor_name_oxygen_saturation,
            commonR.string.sensor_description_oxygen_saturation,
            Mdi.Sleep,
            unitOfMeasurement = "%",
        )

        @ProvidesSensor
        val respiratoryRate = SensorManager.BasicSensor(
            id = "health_connect_respiratory_rate",
            type = "sensor",
            commonR.string.basic_sensor_name_respiratory_rate,
            commonR.string.sensor_description_respiratory_rate,
            Mdi.AccountVoice,
            unitOfMeasurement = "bpm",
        )

        @ProvidesSensor
        val restingHeartRate = SensorManager.BasicSensor(
            id = "health_connect_resting_heart_rate",
            type = "sensor",
            commonR.string.basic_sensor_name_resting_heart_rate,
            commonR.string.sensor_description_resting_heart_rate,
            Mdi.HeartPulse,
            unitOfMeasurement = "bpm",
        )

        @ProvidesSensor
        val sleepDuration = SensorManager.BasicSensor(
            id = "health_connect_sleep_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_duration,
            commonR.string.sensor_description_sleep_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
        )

        @ProvidesSensor
        val sleepStart = SensorManager.BasicSensor(
            id = "health_connect_sleep_start",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_start,
            commonR.string.sensor_description_sleep_start,
            Mdi.Sleep,
            deviceClass = "timestamp",
        )

        @ProvidesSensor
        val sleepEnd = SensorManager.BasicSensor(
            id = "health_connect_sleep_end",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_end,
            commonR.string.sensor_description_sleep_end,
            Mdi.Sleep,
            deviceClass = "timestamp",
        )

        @ProvidesSensor
        val sleepLightDuration = SensorManager.BasicSensor(
            id = "health_connect_sleep_light_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_light_duration,
            commonR.string.sensor_description_sleep_light_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
        )

        @ProvidesSensor
        val sleepDeepDuration = SensorManager.BasicSensor(
            id = "health_connect_sleep_deep_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_deep_duration,
            commonR.string.sensor_description_sleep_deep_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
        )

        @ProvidesSensor
        val sleepRemDuration = SensorManager.BasicSensor(
            id = "health_connect_sleep_rem_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_rem_duration,
            commonR.string.sensor_description_sleep_rem_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
        )

        @ProvidesSensor
        val sleepAwakeDuration = SensorManager.BasicSensor(
            id = "health_connect_sleep_awake_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_awake_duration,
            commonR.string.sensor_description_sleep_awake_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
        )

        @ProvidesSensor
        val sleepAwakeInBedDuration = SensorManager.BasicSensor(
            id = "health_connect_sleep_awake_in_bed_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_awake_in_bed_duration,
            commonR.string.sensor_description_sleep_awake_in_bed_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
        )

        @ProvidesSensor
        val sleepOutOfBedDuration = SensorManager.BasicSensor(
            id = "health_connect_sleep_out_of_bed_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_out_of_bed_duration,
            commonR.string.sensor_description_sleep_out_of_bed_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
        )

        @ProvidesSensor
        val sleepUnspecifiedDuration = SensorManager.BasicSensor(
            id = "health_connect_sleep_unspecified_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_unspecified_duration,
            commonR.string.sensor_description_sleep_unspecified_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
        )

        @ProvidesSensor
        val sleepUnknownDuration = SensorManager.BasicSensor(
            id = "health_connect_sleep_unknown_duration",
            type = "sensor",
            commonR.string.basic_sensor_name_sleep_unknown_duration,
            commonR.string.sensor_description_sleep_unknown_duration,
            Mdi.Sleep,
            deviceClass = "duration",
            unitOfMeasurement = "min",
        )

        @ProvidesSensor
        val steps = SensorManager.BasicSensor(
            id = "health_connect_steps",
            type = "sensor",
            commonR.string.sensor_name_daily_steps,
            commonR.string.sensor_description_steps,
            Mdi.Walk,
            unitOfMeasurement = "steps",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val systolicBloodPressure = SensorManager.BasicSensor(
            id = "health_connect_systolic_blood_pressure",
            type = "sensor",
            commonR.string.basic_sensor_name_systolic_blood_pressure,
            commonR.string.sensor_description_systolic_blood_pressure,
            Mdi.HeartPulse,
            deviceClass = "pressure",
            unitOfMeasurement = "mmHg",
        )

        @ProvidesSensor
        val totalActiveCaloriesBurned = SensorManager.BasicSensor(
            id = "health_connect_total_active_calories_burned",
            type = "sensor",
            commonR.string.basic_sensor_name_total_active_calories_burned,
            commonR.string.sensor_description_total_active_calories_burned,
            Mdi.Fire,
            "energy",
            unitOfMeasurement = "kcal",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val totalCaloriesBurned = SensorManager.BasicSensor(
            id = "health_connect_total_calories_burned",
            type = "sensor",
            commonR.string.basic_sensor_name_total_calories_burned,
            commonR.string.sensor_description_total_calories_burned,
            Mdi.Fire,
            "energy",
            unitOfMeasurement = "kcal",
            stateClass = SensorManager.STATE_CLASS_TOTAL_INCREASING,
        )

        @ProvidesSensor
        val vo2Max = SensorManager.BasicSensor(
            id = "health_connect_vo2_max",
            type = "sensor",
            commonR.string.basic_sensor_name_vo2_max,
            commonR.string.sensor_description_vo2_max,
            Mdi.Heart,
            unitOfMeasurement = "mL/kg/min",
        )

        @ProvidesSensor
        val weight = SensorManager.BasicSensor(
            id = "health_connect_weight",
            type = "sensor",
            commonR.string.basic_sensor_name_weight,
            commonR.string.sensor_description_weight,
            Mdi.ScaleBathroom,
            unitOfMeasurement = "g",
            deviceClass = "weight",
        )

        private val sensorPermissionMap = mapOf(
            activeCaloriesBurned.id to ActiveCaloriesBurnedRecord::class,
            basalBodyTemperature.id to BasalBodyTemperatureRecord::class,
            basalMetabolicRate.id to BasalMetabolicRateRecord::class,
            bloodGlucose.id to BloodGlucoseRecord::class,
            bodyFat.id to BodyFatRecord::class,
            bodyWaterMass.id to BodyWaterMassRecord::class,
            bodyTemperature.id to BodyTemperatureRecord::class,
            boneMass.id to BoneMassRecord::class,
            dailySleepDuration.id to SleepSessionRecord::class,
            dailySleepLightDuration.id to SleepSessionRecord::class,
            dailySleepDeepDuration.id to SleepSessionRecord::class,
            dailySleepRemDuration.id to SleepSessionRecord::class,
            dailySleepAwakeDuration.id to SleepSessionRecord::class,
            dailySleepAwakeInBedDuration.id to SleepSessionRecord::class,
            dailySleepOutOfBedDuration.id to SleepSessionRecord::class,
            dailySleepUnspecifiedDuration.id to SleepSessionRecord::class,
            dailySleepUnknownDuration.id to SleepSessionRecord::class,
            diastolicBloodPressure.id to BloodPressureRecord::class,
            distance.id to DistanceRecord::class,
            elevationGained.id to ElevationGainedRecord::class,
            floorsClimbed.id to FloorsClimbedRecord::class,
            heartRate.id to HeartRateRecord::class,
            heartRateVariability.id to HeartRateVariabilityRmssdRecord::class,
            height.id to HeightRecord::class,
            hydration.id to HydrationRecord::class,
            leanBodyMass.id to LeanBodyMassRecord::class,
            oxygenSaturation.id to OxygenSaturationRecord::class,
            respiratoryRate.id to RespiratoryRateRecord::class,
            restingHeartRate.id to RestingHeartRateRecord::class,
            sleepDuration.id to SleepSessionRecord::class,
            sleepStart.id to SleepSessionRecord::class,
            sleepEnd.id to SleepSessionRecord::class,
            sleepLightDuration.id to SleepSessionRecord::class,
            sleepDeepDuration.id to SleepSessionRecord::class,
            sleepRemDuration.id to SleepSessionRecord::class,
            sleepAwakeDuration.id to SleepSessionRecord::class,
            sleepAwakeInBedDuration.id to SleepSessionRecord::class,
            sleepOutOfBedDuration.id to SleepSessionRecord::class,
            sleepUnspecifiedDuration.id to SleepSessionRecord::class,
            sleepUnknownDuration.id to SleepSessionRecord::class,
            steps.id to StepsRecord::class,
            systolicBloodPressure.id to BloodPressureRecord::class,
            totalActiveCaloriesBurned.id to ActiveCaloriesBurnedRecord::class,
            totalCaloriesBurned.id to TotalCaloriesBurnedRecord::class,
            vo2Max.id to Vo2MaxRecord::class,
            weight.id to WeightRecord::class,
        )
    }

    override val name: Int
        get() = commonR.string.sensor_name_health_connect

    override fun requiredPermissions(sensorId: String): Array<String> {
        return FailFast.failOnCatch({ "Unable to get required permissions for $sensorId" }, emptyArray<String>()) {
            val permissions = sensorPermissionMap[sensorId]?.let { recordClass ->
                val readPermission = HealthPermission.getReadPermission(recordClass)
                if (getOrCreateHealthConnectClient()?.features
                        ?.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
                    == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
                ) {
                    arrayOf(readPermission, HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND)
                } else {
                    arrayOf(readPermission)
                }
            }
            FailFast.failWhen(permissions == null) { "Missing sensor mapping for $sensorId" }
            permissions ?: emptyArray()
        }
    }

    override suspend fun requestSensorUpdate() {
        if (isEnabled(activeCaloriesBurned)) {
            updateActiveCaloriesBurnedSensor()
        }
        if (isEnabled(basalBodyTemperature)) {
            updateBasalBodyTemperatureSensor()
        }
        if (isEnabled(basalMetabolicRate)) {
            updateBasalMetabolicRateSensor()
        }
        if (isEnabled(bloodGlucose)) {
            updateBloodGlucoseSensor()
        }
        if (isEnabled(bodyFat)) {
            updateBodyFatSensor()
        }
        if (isEnabled(bodyWaterMass)) {
            updateBodyWaterMassSensor()
        }
        if (isEnabled(bodyTemperature)) {
            updateBodyTemperatureSensor()
        }
        if (isEnabled(boneMass)) {
            updateBoneMassSensor()
        }
        if (isAnyDailySleepSensorEnabled()) {
            updateDailySleepSensors()
        }
        if (isEnabled(diastolicBloodPressure)) {
            updateBloodPressureSensors(true)
        }
        if (isEnabled(distance)) {
            updateDistanceSensor()
        }
        if (isEnabled(elevationGained)) {
            updateElevationGainedSensor()
        }
        if (isEnabled(floorsClimbed)) {
            updateFloorsClimbedSensor()
        }
        if (isEnabled(heartRate)) {
            updateHeartRateSensor()
        }
        if (isEnabled(heartRateVariability)) {
            updateHeartRateVariabilitySensor()
        }
        if (isEnabled(height)) {
            updateHeightSensor()
        }
        if (isEnabled(hydration)) {
            updateHydrationSensor()
        }
        if (isEnabled(leanBodyMass)) {
            updateLeanBodyMassSensor()
        }
        if (isEnabled(oxygenSaturation)) {
            updateOxygenSaturationSensor()
        }
        if (isEnabled(respiratoryRate)) {
            updateRespiratoryRateSensor()
        }
        if (isEnabled(restingHeartRate)) {
            updateRestingHeartRateSensor()
        }
        if (isAnyLatestSleepSensorEnabled()) {
            updateLatestSleepSensors()
        }
        if (isEnabled(steps)) {
            updateStepsSensor()
        }
        if (isEnabled(systolicBloodPressure)) {
            updateBloodPressureSensors(false)
        }
        if (isEnabled(totalActiveCaloriesBurned)) {
            updateTotalActiveCaloriesBurnedSensor()
        }
        if (isEnabled(totalCaloriesBurned)) {
            updateTotalCaloriesBurnedSensor()
        }
        if (isEnabled(vo2Max)) {
            updateVo2MaxSensor()
        }
        if (isEnabled(weight)) {
            updateWeightSensor()
        }
    }

    private suspend fun updateActiveCaloriesBurnedSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val activeCaloriesBurnedRequest = buildReadRecordsRequest(ActiveCaloriesBurnedRecord::class)
        val response = healthConnectClient.readRecordsOrNull(activeCaloriesBurnedRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            activeCaloriesBurned,
            BigDecimal(response.records.last().energy.inKilocalories).setScale(2, RoundingMode.HALF_EVEN),
            activeCaloriesBurned.statelessIcon,
            attributes = mapOf(
                "endTime" to response.records.last().endTime,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateBasalBodyTemperatureSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val basalBodyTemperatureRequest = buildReadRecordsRequest(BasalBodyTemperatureRecord::class)
        val response = healthConnectClient.readRecordsOrNull(basalBodyTemperatureRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            basalBodyTemperature,
            response.records.last().temperature.inCelsius,
            basalBodyTemperature.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateBasalMetabolicRateSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val basalMetabolicRateRequest = buildReadRecordsRequest(BasalMetabolicRateRecord::class)
        val response = healthConnectClient.readRecordsOrNull(basalMetabolicRateRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            basalMetabolicRate,
            response.records.last().basalMetabolicRate.inKilocaloriesPerDay,
            basalMetabolicRate.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateBloodGlucoseSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val bloodGlucoseRequest = buildReadRecordsRequest(BloodGlucoseRecord::class)
        val response = healthConnectClient.readRecordsOrNull(bloodGlucoseRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            bloodGlucose,
            response.records.last().level.inMilligramsPerDeciliter,
            bloodGlucose.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "mealType" to getMealType(response.records.last().mealType),
                "relationToMeal" to getRelationToMeal(response.records.last().relationToMeal),
                "specimenSource" to getSpecimenSource(response.records.last().specimenSource),
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateBloodPressureSensors(isDiastolic: Boolean) {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val bloodPressureRequest = buildReadRecordsRequest(BloodPressureRecord::class)
        val response = healthConnectClient.readRecordsOrNull(bloodPressureRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            if (isDiastolic) diastolicBloodPressure else systolicBloodPressure,
            if (isDiastolic) {
                response.records.last().diastolic.inMillimetersOfMercury
            } else {
                response.records.last().systolic.inMillimetersOfMercury
            },
            if (isDiastolic) diastolicBloodPressure.statelessIcon else systolicBloodPressure.statelessIcon,
            attributes = mapOf(
                "bodyPosition" to getBloodPressureBodyPosition(response.records.last().bodyPosition),
                "date" to response.records.last().time,
                "measurementLocation" to
                    getBloodPressureMeasurementLocation(response.records.last().measurementLocation),
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateBodyFatSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val bodyFatRequest = buildReadRecordsRequest(BodyFatRecord::class)
        val response = healthConnectClient.readRecordsOrNull(bodyFatRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            bodyFat,
            BigDecimal(response.records.last().percentage.value).setScale(2, RoundingMode.HALF_EVEN),
            bodyFat.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateBodyWaterMassSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val bodyWaterMassRequest = buildReadRecordsRequest(BodyWaterMassRecord::class)
        val response = healthConnectClient.readRecordsOrNull(bodyWaterMassRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            bodyWaterMass,
            response.records.last().mass.inGrams,
            bodyWaterMass.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateBodyTemperatureSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val bodyTemperatureRequest = buildReadRecordsRequest(BodyTemperatureRecord::class)
        val response = healthConnectClient.readRecordsOrNull(bodyTemperatureRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            bodyTemperature,
            response.records.last().temperature.inCelsius,
            bodyTemperature.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "measurementLocation" to
                    getBodyTemperatureMeasurementLocation(response.records.last().measurementLocation),
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateBoneMassSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val boneMassRequest = buildReadRecordsRequest(BoneMassRecord::class)
        val response = healthConnectClient.readRecordsOrNull(boneMassRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            boneMass,
            response.records.last().mass.inGrams,
            boneMass.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateDailySleepSensors() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val zoneId = clock.zone
        val today = LocalDate.now(clock)
        val records = readAllDailySleepRecords(healthConnectClient, today) ?: return
        val dailySessions = records.filter { record ->
            val endDate = record.endZoneOffset?.let { record.endTime.atOffset(it).toLocalDate() }
                ?: record.endTime.atZone(zoneId).toLocalDate()
            endDate == today
        }
        val resolved = resolveDailySleepSessions(dailySessions)
        val analysis = analyzeSleepStages(resolved.stages, includeTimeline = isEnabled(dailySleepDuration))
        val totalSleepDuration = analysis.sleepDuration + resolved.unstagedDuration

        val basicAttributes = mapOf(
            "startTimes" to resolved.sessions.map { it.startTime.toString() },
            "endTimes" to resolved.sessions.map { it.endTime.toString() },
            "sources" to resolved.sessions.map { it.metadata.dataOrigin.packageName }.distinct(),
        )

        if (isEnabled(dailySleepDuration)) {
            val sessionAttributes = basicAttributes + mapOf(
                "stageTypes" to analysis.stageTypes,
                "stageStartTimes" to analysis.stageStartTimes.map(Instant::toString),
                "stageEndTimes" to analysis.stageEndTimes.map(Instant::toString),
            )
            onSensorUpdated(
                dailySleepDuration,
                totalSleepDuration.inWholeMinutes,
                dailySleepDuration.statelessIcon,
                attributes = sessionAttributes,
            )
        }

        updateDailySleepStageSensors(analysis, basicAttributes, resolved.hasMissingStageData)
    }

    private suspend fun readAllDailySleepRecords(
        healthConnectClient: HealthConnectClient,
        today: LocalDate,
    ): List<SleepSessionRecord>? {
        val records = mutableListOf<SleepSessionRecord>()
        var pageToken: String? = null
        do {
            val response = healthConnectClient.readRecordsOrNull(buildDailySleepRequest(today, pageToken))
                ?: return null
            records.addAll(response.records)
            val nextPageToken = response.pageToken
            pageToken = if (nextPageToken == pageToken) null else nextPageToken
        } while (!pageToken.isNullOrEmpty())
        return records
    }

    private data class ResolvedDailySleep(
        val sessions: List<SleepSessionRecord>,
        val stages: List<SleepSessionRecord.Stage>,
        val unstagedDuration: Duration,
        val hasMissingStageData: Boolean,
    )

    private fun resolveDailySleepSessions(sessions: List<SleepSessionRecord>): ResolvedDailySleep {
        val prioritized = sessions.sortedWith(
            compareByDescending<SleepSessionRecord> { it.stages.isNotEmpty() }
                .thenByDescending { java.time.Duration.between(it.startTime, it.endTime) }
                .thenByDescending { it.stages.size }
                .thenBy { it.startTime },
        )

        val coveredWindows = mutableListOf<Pair<Instant, Instant>>()
        val contributingSessions = mutableListOf<SleepSessionRecord>()
        val resolvedStages = mutableListOf<SleepSessionRecord.Stage>()
        var unstagedDuration = Duration.ZERO
        var hasMissingStageData = false

        prioritized.forEach { session ->
            val uncoveredWindows = subtractIntervals(session.startTime, session.endTime, coveredWindows)
            if (uncoveredWindows.isEmpty()) return@forEach

            contributingSessions.add(session)
            if (session.stages.isNotEmpty()) {
                session.stages.forEach { stage ->
                    subtractIntervals(stage.startTime, stage.endTime, coveredWindows).forEach { (segStart, segEnd) ->
                        resolvedStages.add(SleepSessionRecord.Stage(segStart, segEnd, stage.stage))
                    }
                }
            } else {
                hasMissingStageData = true
                uncoveredWindows.forEach { (segStart, segEnd) ->
                    unstagedDuration += java.time.Duration.between(segStart, segEnd)
                        .toKotlinDuration()
                        .coerceAtLeast(Duration.ZERO)
                }
            }
            coveredWindows.addAll(uncoveredWindows)
        }

        return ResolvedDailySleep(
            sessions = contributingSessions.sortedWith(
                compareBy(SleepSessionRecord::startTime, SleepSessionRecord::endTime),
            ),
            stages = resolvedStages.sortedWith(
                compareBy(SleepSessionRecord.Stage::startTime, SleepSessionRecord.Stage::endTime),
            ),
            unstagedDuration = unstagedDuration,
            hasMissingStageData = hasMissingStageData,
        )
    }

    private fun subtractIntervals(
        start: Instant,
        end: Instant,
        covered: List<Pair<Instant, Instant>>,
    ): List<Pair<Instant, Instant>> {
        if (!start.isBefore(end)) return emptyList()
        var remaining = listOf(start to end)
        covered.forEach { (covStart, covEnd) ->
            remaining = remaining.flatMap { (segStart, segEnd) ->
                when {
                    covEnd <= segStart || covStart >= segEnd -> listOf(segStart to segEnd)
                    covStart <= segStart && covEnd >= segEnd -> emptyList()
                    covStart <= segStart -> listOf(covEnd to segEnd)
                    covEnd >= segEnd -> listOf(segStart to covStart)
                    else -> listOf(segStart to covStart, covEnd to segEnd)
                }
            }
        }
        return remaining
    }

    private suspend fun isAnyDailySleepSensorEnabled(): Boolean = listOf(
        dailySleepDuration,
        dailySleepLightDuration,
        dailySleepDeepDuration,
        dailySleepRemDuration,
        dailySleepAwakeDuration,
        dailySleepAwakeInBedDuration,
        dailySleepOutOfBedDuration,
        dailySleepUnspecifiedDuration,
        dailySleepUnknownDuration,
    ).any { sensor -> isEnabled(sensor) }

    private suspend fun updateDailySleepStageSensors(
        analysis: SleepStageAnalysis,
        attributes: Map<String, Any?>,
        hasMissingStageData: Boolean,
    ) {
        val stageSensors = listOf(
            dailySleepLightDuration to SleepSessionRecord.STAGE_TYPE_LIGHT,
            dailySleepDeepDuration to SleepSessionRecord.STAGE_TYPE_DEEP,
            dailySleepRemDuration to SleepSessionRecord.STAGE_TYPE_REM,
            dailySleepAwakeDuration to SleepSessionRecord.STAGE_TYPE_AWAKE,
            dailySleepAwakeInBedDuration to SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
            dailySleepOutOfBedDuration to SleepSessionRecord.STAGE_TYPE_OUT_OF_BED,
            dailySleepUnspecifiedDuration to SleepSessionRecord.STAGE_TYPE_SLEEPING,
            dailySleepUnknownDuration to SleepSessionRecord.STAGE_TYPE_UNKNOWN,
        )
        stageSensors.forEach { (sensor, stageType) ->
            if (isEnabled(sensor)) {
                val state: Any = if (hasMissingStageData) {
                    STATE_UNKNOWN
                } else {
                    (analysis.durationByStage[stageType] ?: Duration.ZERO).inWholeMinutes
                }
                onSensorUpdated(
                    sensor,
                    state,
                    sensor.statelessIcon,
                    attributes = attributes,
                )
            }
        }
    }

    private suspend fun updateDistanceSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val distanceRequest =
            healthConnectClient.aggregateOrNull(buildAggregationRequest(DistanceRecord.DISTANCE_TOTAL)) ?: return
        val distanceTotal = distanceRequest[DistanceRecord.DISTANCE_TOTAL]?.inMeters ?: 0
        onSensorUpdated(
            distance,
            distanceTotal,
            distance.statelessIcon,
            attributes = buildAggregationAttributes(distanceRequest),
        )
    }

    private suspend fun updateElevationGainedSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val elevationGainedRequest =
            healthConnectClient.aggregateOrNull(buildAggregationRequest(ElevationGainedRecord.ELEVATION_GAINED_TOTAL))
                ?: return
        val elevationValue = elevationGainedRequest[ElevationGainedRecord.ELEVATION_GAINED_TOTAL]?.inMeters ?: 0
        onSensorUpdated(
            elevationGained,
            elevationValue,
            elevationGained.statelessIcon,
            attributes = buildAggregationAttributes(elevationGainedRequest),
        )
    }

    private suspend fun updateFloorsClimbedSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val floorsClimbedRequest =
            healthConnectClient.aggregateOrNull(buildAggregationRequest(FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL))
                ?: return
        val floors = floorsClimbedRequest[FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL] ?: 0
        onSensorUpdated(
            floorsClimbed,
            floors,
            floorsClimbed.statelessIcon,
            attributes = buildAggregationAttributes(floorsClimbedRequest),
        )
    }

    private suspend fun updateHeartRateSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val heartRateRequest = buildReadRecordsRequest(HeartRateRecord::class)
        val response = healthConnectClient.readRecordsOrNull(heartRateRequest)
        if (response == null || response.records.isEmpty() || response.records.last().samples.isEmpty()) {
            return
        }
        onSensorUpdated(
            heartRate,
            response.records.last().samples.last().beatsPerMinute,
            heartRate.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().samples.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateHeartRateVariabilitySensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val heartRateVariabilityRequest = buildReadRecordsRequest(HeartRateVariabilityRmssdRecord::class)
        val response = healthConnectClient.readRecordsOrNull(heartRateVariabilityRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            heartRateVariability,
            response.records.last().heartRateVariabilityMillis,
            heartRateVariability.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateHeightSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val heightRequest = buildReadRecordsRequest(HeightRecord::class)
        val response = healthConnectClient.readRecordsOrNull(heightRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            height,
            response.records.last().height.inMeters,
            height.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateHydrationSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val hydrationRequest =
            healthConnectClient.aggregateOrNull(buildAggregationRequest(HydrationRecord.VOLUME_TOTAL)) ?: return
        val hydrationTotal = hydrationRequest[HydrationRecord.VOLUME_TOTAL]?.inMilliliters ?: 0
        onSensorUpdated(
            hydration,
            hydrationTotal,
            hydration.statelessIcon,
            attributes = buildAggregationAttributes(hydrationRequest),
        )
    }

    private suspend fun updateLeanBodyMassSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val leanBodyMassRequest = buildReadRecordsRequest(LeanBodyMassRecord::class)
        val response = healthConnectClient.readRecordsOrNull(leanBodyMassRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            leanBodyMass,
            response.records.last().mass.inGrams,
            leanBodyMass.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateOxygenSaturationSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val oxygenSaturationRequest = buildReadRecordsRequest(OxygenSaturationRecord::class)
        val response = healthConnectClient.readRecordsOrNull(oxygenSaturationRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            oxygenSaturation,
            response.records.last().percentage.value,
            oxygenSaturation.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateRespiratoryRateSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val respiratoryRateRequest = buildReadRecordsRequest(RespiratoryRateRecord::class)
        val response = healthConnectClient.readRecordsOrNull(respiratoryRateRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            respiratoryRate,
            response.records.last().rate,
            respiratoryRate.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateRestingHeartRateSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val restingHeartRateRequest = buildReadRecordsRequest(RestingHeartRateRecord::class)
        val response = healthConnectClient.readRecordsOrNull(restingHeartRateRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            restingHeartRate,
            response.records.last().beatsPerMinute,
            restingHeartRate.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateLatestSleepSensors() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val sleepRequest = buildReadRecordsRequest(SleepSessionRecord::class)
        val sleepRecords = healthConnectClient.readRecordsOrNull(sleepRequest)
        if (sleepRecords == null || sleepRecords.records.isEmpty()) {
            return
        }

        val lastSleepRecord = sleepRecords.records.last()
        val includeTimeline = isEnabled(sleepDuration)
        val analysis = analyzeSleepStages(lastSleepRecord.stages, includeTimeline)

        val basicAttributes = mapOf(
            "startTime" to lastSleepRecord.startTime,
            "endTime" to lastSleepRecord.endTime,
            "sources" to lastSleepRecord.metadata.dataOrigin.packageName,
        )

        if (isEnabled(sleepDuration)) {
            val sessionAttributes = buildSleepSessionAttributes(lastSleepRecord, analysis)
            onSensorUpdated(
                sleepDuration,
                analysis.sleepDuration.inWholeMinutes,
                sleepDuration.statelessIcon,
                attributes = sessionAttributes,
            )
        }
        if (isEnabled(sleepStart)) {
            onSensorUpdated(
                sleepStart,
                lastSleepRecord.startTime.toString(),
                sleepStart.statelessIcon,
                attributes = basicAttributes,
            )
        }
        if (isEnabled(sleepEnd)) {
            onSensorUpdated(
                sleepEnd,
                lastSleepRecord.endTime.toString(),
                sleepEnd.statelessIcon,
                attributes = basicAttributes,
            )
        }

        updateLatestSleepStageSensors(analysis, basicAttributes)
    }

    private suspend fun isAnyLatestSleepSensorEnabled(): Boolean = listOf(
        sleepDuration,
        sleepStart,
        sleepEnd,
        sleepLightDuration,
        sleepDeepDuration,
        sleepRemDuration,
        sleepAwakeDuration,
        sleepAwakeInBedDuration,
        sleepOutOfBedDuration,
        sleepUnspecifiedDuration,
        sleepUnknownDuration,
    ).any { sensor -> isEnabled(sensor) }

    private suspend fun updateLatestSleepStageSensors(analysis: SleepStageAnalysis, attributes: Map<String, Any?>) {
        val stageSensors = listOf(
            sleepLightDuration to SleepSessionRecord.STAGE_TYPE_LIGHT,
            sleepDeepDuration to SleepSessionRecord.STAGE_TYPE_DEEP,
            sleepRemDuration to SleepSessionRecord.STAGE_TYPE_REM,
            sleepAwakeDuration to SleepSessionRecord.STAGE_TYPE_AWAKE,
            sleepAwakeInBedDuration to SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
            sleepOutOfBedDuration to SleepSessionRecord.STAGE_TYPE_OUT_OF_BED,
            sleepUnspecifiedDuration to SleepSessionRecord.STAGE_TYPE_SLEEPING,
            sleepUnknownDuration to SleepSessionRecord.STAGE_TYPE_UNKNOWN,
        )
        stageSensors.forEach { (sensor, stageType) ->
            updateSleepStageDurationSensor(
                sensor,
                analysis.durationByStage[stageType],
                attributes,
            )
        }
    }

    private suspend fun updateSleepStageDurationSensor(
        sensor: SensorManager.BasicSensor,
        duration: Duration?,
        attributes: Map<String, Any?>,
    ) {
        if (!isEnabled(sensor)) {
            return
        }
        onSensorUpdated(
            sensor,
            duration?.inWholeMinutes ?: STATE_UNKNOWN,
            sensor.statelessIcon,
            attributes = attributes,
        )
    }

    private fun buildSleepSessionAttributes(
        sleepRecord: SleepSessionRecord,
        analysis: SleepStageAnalysis,
    ): Map<String, Any?> = mapOf(
        "startTime" to sleepRecord.startTime,
        "endTime" to sleepRecord.endTime,
        "sources" to sleepRecord.metadata.dataOrigin.packageName,
        "stageTypes" to analysis.stageTypes,
        "stageStartTimes" to analysis.stageStartTimes.map(Instant::toString),
        "stageEndTimes" to analysis.stageEndTimes.map(Instant::toString),
    )

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal data class SleepStageAnalysis(
        val sleepDuration: Duration,
        val durationByStage: Map<Int, Duration>,
        val stageTypes: List<String>,
        val stageStartTimes: List<Instant>,
        val stageEndTimes: List<Instant>,
    )

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal fun analyzeSleepStages(
        stages: List<SleepSessionRecord.Stage>,
        includeTimeline: Boolean = true,
    ): SleepStageAnalysis {
        val durationByStage = stages
            .groupingBy { it.stage }
            .fold(Duration.ZERO) { duration, stage ->
                duration + java.time.Duration.between(stage.startTime, stage.endTime).toKotlinDuration()
            }
        val sleepDuration = durationByStage
            .filterKeys { stageType ->
                when (stageType) {
                    SleepSessionRecord.STAGE_TYPE_AWAKE,
                    SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
                    SleepSessionRecord.STAGE_TYPE_OUT_OF_BED,
                    -> false
                    SleepSessionRecord.STAGE_TYPE_UNKNOWN,
                    SleepSessionRecord.STAGE_TYPE_SLEEPING,
                    SleepSessionRecord.STAGE_TYPE_LIGHT,
                    SleepSessionRecord.STAGE_TYPE_DEEP,
                    SleepSessionRecord.STAGE_TYPE_REM,
                    -> true
                    else -> false
                }
            }
            .values
            .fold(Duration.ZERO) { total, duration -> total + duration }

        return SleepStageAnalysis(
            sleepDuration = sleepDuration,
            durationByStage = durationByStage,
            stageTypes = if (includeTimeline) stages.map { stage -> getSleepStageType(stage.stage) } else emptyList(),
            stageStartTimes = if (includeTimeline) stages.map { stage -> stage.startTime } else emptyList(),
            stageEndTimes = if (includeTimeline) stages.map { stage -> stage.endTime } else emptyList(),
        )
    }

    private fun getSleepStageType(stageType: Int): String {
        return when (stageType) {
            SleepSessionRecord.STAGE_TYPE_UNKNOWN -> "unknown"
            SleepSessionRecord.STAGE_TYPE_AWAKE -> "awake"
            SleepSessionRecord.STAGE_TYPE_SLEEPING -> "sleeping"
            SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> "out_of_bed"
            SleepSessionRecord.STAGE_TYPE_LIGHT -> "light"
            SleepSessionRecord.STAGE_TYPE_DEEP -> "deep"
            SleepSessionRecord.STAGE_TYPE_REM -> "rem"
            SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> "awake_in_bed"
            else -> STATE_UNKNOWN
        }
    }

    private suspend fun updateStepsSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val stepsRequest =
            healthConnectClient.aggregateOrNull(buildAggregationRequest(StepsRecord.COUNT_TOTAL)) ?: return
        val totalSteps = stepsRequest[StepsRecord.COUNT_TOTAL] ?: 0
        onSensorUpdated(
            steps,
            totalSteps,
            steps.statelessIcon,
            attributes = buildAggregationAttributes(stepsRequest),
        )
    }

    private suspend fun updateTotalActiveCaloriesBurnedSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val totalActiveCaloriesBurnedRequest =
            healthConnectClient.aggregateOrNull(
                buildAggregationRequest(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL),
            )
                ?: return
        val energy =
            totalActiveCaloriesBurnedRequest[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories ?: 0.0
        onSensorUpdated(
            totalActiveCaloriesBurned,
            BigDecimal(energy).setScale(2, RoundingMode.HALF_EVEN),
            totalActiveCaloriesBurned.statelessIcon,
            attributes = buildAggregationAttributes(totalActiveCaloriesBurnedRequest),
        )
    }

    private suspend fun updateTotalCaloriesBurnedSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val totalCaloriesBurnedRequest =
            healthConnectClient.aggregateOrNull(buildAggregationRequest(TotalCaloriesBurnedRecord.ENERGY_TOTAL))
                ?: return
        val energy = totalCaloriesBurnedRequest[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories ?: 0.0
        onSensorUpdated(
            totalCaloriesBurned,
            BigDecimal(energy).setScale(2, RoundingMode.HALF_EVEN),
            totalCaloriesBurned.statelessIcon,
            attributes = buildAggregationAttributes(totalCaloriesBurnedRequest),
        )
    }

    private suspend fun updateVo2MaxSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val vo2MaxRequest = buildReadRecordsRequest(Vo2MaxRecord::class)
        val response = healthConnectClient.readRecordsOrNull(vo2MaxRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            vo2Max,
            response.records.last().vo2MillilitersPerMinuteKilogram,
            vo2Max.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "measurementMethod" to getMeasurementMethod(response.records.last().measurementMethod),
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    private suspend fun updateWeightSensor() {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return
        val weightRequest = buildReadRecordsRequest(WeightRecord::class)
        val response = healthConnectClient.readRecordsOrNull(weightRequest)
        if (response == null || response.records.isEmpty()) {
            return
        }
        onSensorUpdated(
            weight,
            BigDecimal(response.records.last().weight.inGrams).setScale(2, RoundingMode.HALF_EVEN),
            weight.statelessIcon,
            attributes = mapOf(
                "date" to response.records.last().time,
                "source" to response.records.last().metadata.dataOrigin.packageName,
            ),
        )
    }

    override fun docsLink(): String {
        return "https://companion.home-assistant.io/docs/core/sensors#health-connect-sensors"
    }

    override suspend fun getAvailableSensors(): List<SensorManager.BasicSensor> {
        return if (hasSensor()) {
            listOf(
                activeCaloriesBurned,
                basalBodyTemperature,
                basalMetabolicRate,
                bloodGlucose,
                bodyFat,
                bodyTemperature,
                bodyWaterMass,
                boneMass,
                dailySleepDuration,
                dailySleepLightDuration,
                dailySleepDeepDuration,
                dailySleepRemDuration,
                dailySleepAwakeDuration,
                dailySleepAwakeInBedDuration,
                dailySleepOutOfBedDuration,
                dailySleepUnspecifiedDuration,
                dailySleepUnknownDuration,
                diastolicBloodPressure,
                distance,
                elevationGained,
                floorsClimbed,
                heartRate,
                heartRateVariability,
                height,
                hydration,
                leanBodyMass,
                oxygenSaturation,
                respiratoryRate,
                restingHeartRate,
                sleepDuration,
                sleepStart,
                sleepEnd,
                sleepLightDuration,
                sleepDeepDuration,
                sleepRemDuration,
                sleepAwakeDuration,
                sleepAwakeInBedDuration,
                sleepOutOfBedDuration,
                sleepUnspecifiedDuration,
                sleepUnknownDuration,
                steps,
                systolicBloodPressure,
                totalActiveCaloriesBurned,
                totalCaloriesBurned,
                vo2Max,
                weight,
            )
        } else {
            emptyList()
        }
    }

    override fun hasSensor(): Boolean {
        return HealthConnectClient.getSdkStatus(applicationContext) == HealthConnectClient.SDK_AVAILABLE
    }

    override suspend fun checkPermission(sensorId: String): Boolean {
        val healthConnectClient = getOrCreateHealthConnectClient() ?: return false
        return try {
            healthConnectClient.permissionController.getGrantedPermissions().containsAll(
                requiredPermissions(sensorId).toSet(),
            )
        } catch (e: Exception) {
            Timber.e(e, "Unable to check permissions")
            true // default to true as we still need to check sensor enabled state
        }
    }

    private fun getOrCreateHealthConnectClient(): HealthConnectClient? {
        return try {
            HealthConnectClient.getOrCreate(applicationContext)
        } catch (e: RuntimeException) {
            Timber.e(e, "Unable to create Health Connect client")
            null
        }
    }

    private suspend fun <T : Record> HealthConnectClient.readRecordsOrNull(
        request: ReadRecordsRequest<T>,
    ): ReadRecordsResponse<T>? = try {
        readRecords(request)
    } catch (e: Exception) {
        Timber.e(e, "Could not read records")
        null
    }

    private suspend fun HealthConnectClient.aggregateOrNull(request: AggregateRequest): AggregationResult? = try {
        aggregate(request)
    } catch (e: Exception) {
        Timber.e(e, "Could not aggregate")
        null
    }

    private fun buildAggregationRequest(metric: AggregateMetric<*>): AggregateRequest {
        return AggregateRequest(
            metrics = setOf(metric),
            timeRangeFilter = TimeRangeFilter.between(
                LocalDateTime.of(LocalDate.now(), LocalTime.MIDNIGHT),
                LocalDateTime.of(LocalDate.now(), LocalTime.MAX),
            ),
        )
    }

    private fun <T : Record> buildReadRecordsRequest(request: KClass<T>): ReadRecordsRequest<T> {
        return ReadRecordsRequest(
            recordType = request,
            timeRangeFilter = TimeRangeFilter.between(
                Instant.now().minus(30, ChronoUnit.DAYS),
                Instant.now(),
            ),
            ascendingOrder = false,
            pageSize = 1,
        )
    }

    private fun buildDailySleepRequest(
        today: LocalDate,
        pageToken: String? = null,
    ): ReadRecordsRequest<SleepSessionRecord> {
        return ReadRecordsRequest(
            recordType = SleepSessionRecord::class,
            timeRangeFilter = TimeRangeFilter.between(
                LocalDateTime.of(today.minusDays(1), LocalTime.MIDNIGHT),
                LocalDateTime.of(today, LocalTime.MAX),
            ),
            ascendingOrder = true,
            pageToken = pageToken,
        )
    }

    private fun buildAggregationAttributes(result: AggregationResult): Map<String, Any> {
        return mapOf(
            "endTime" to Instant.now(),
            "sources" to result.dataOrigins.map { it.packageName },
        )
    }

    private fun getRelationToMeal(relation: Int): String {
        return when (relation) {
            BloodGlucoseRecord.RELATION_TO_MEAL_FASTING -> "fasting"
            BloodGlucoseRecord.RELATION_TO_MEAL_BEFORE_MEAL -> "before_meal"
            BloodGlucoseRecord.RELATION_TO_MEAL_GENERAL -> "general"
            BloodGlucoseRecord.RELATION_TO_MEAL_AFTER_MEAL -> "after_meal"
            BloodGlucoseRecord.RELATION_TO_MEAL_UNKNOWN -> STATE_UNKNOWN
            else -> STATE_UNKNOWN
        }
    }

    private fun getSpecimenSource(source: Int): String {
        return when (source) {
            BloodGlucoseRecord.SPECIMEN_SOURCE_CAPILLARY_BLOOD -> "capillary_blood"
            BloodGlucoseRecord.SPECIMEN_SOURCE_INTERSTITIAL_FLUID -> "interstitial_fluid"
            BloodGlucoseRecord.SPECIMEN_SOURCE_PLASMA -> "plasma"
            BloodGlucoseRecord.SPECIMEN_SOURCE_SERUM -> "serum"
            BloodGlucoseRecord.SPECIMEN_SOURCE_TEARS -> "tears"
            BloodGlucoseRecord.SPECIMEN_SOURCE_UNKNOWN -> STATE_UNKNOWN
            BloodGlucoseRecord.SPECIMEN_SOURCE_WHOLE_BLOOD -> "whole_blood"
            else -> STATE_UNKNOWN
        }
    }

    private fun getMealType(mealType: Int): String {
        return when (mealType) {
            MealType.MEAL_TYPE_BREAKFAST -> "breakfast"
            MealType.MEAL_TYPE_LUNCH -> "lunch"
            MealType.MEAL_TYPE_DINNER -> "dinner"
            MealType.MEAL_TYPE_SNACK -> "snack"
            MealType.MEAL_TYPE_UNKNOWN -> STATE_UNKNOWN
            else -> STATE_UNKNOWN
        }
    }

    private fun getBloodPressureBodyPosition(position: Int): String {
        return when (position) {
            BloodPressureRecord.BODY_POSITION_LYING_DOWN -> "lying_down"
            BloodPressureRecord.BODY_POSITION_RECLINING -> "reclining"
            BloodPressureRecord.BODY_POSITION_SITTING_DOWN -> "sitting_down"
            BloodPressureRecord.BODY_POSITION_STANDING_UP -> "standing_up"
            BloodPressureRecord.BODY_POSITION_UNKNOWN -> STATE_UNKNOWN
            else -> STATE_UNKNOWN
        }
    }

    private fun getBloodPressureMeasurementLocation(location: Int): String {
        return when (location) {
            BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_WRIST -> "left_wrist"
            BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_UPPER_ARM -> "left_upper_arm"
            BloodPressureRecord.MEASUREMENT_LOCATION_RIGHT_WRIST -> "right_wrist"
            BloodPressureRecord.MEASUREMENT_LOCATION_RIGHT_UPPER_ARM -> "right_upper_arm"
            BloodPressureRecord.MEASUREMENT_LOCATION_UNKNOWN -> STATE_UNKNOWN
            else -> STATE_UNKNOWN
        }
    }

    private fun getMeasurementMethod(method: Int): String {
        return when (method) {
            Vo2MaxRecord.MEASUREMENT_METHOD_COOPER_TEST -> "cooper_test"
            Vo2MaxRecord.MEASUREMENT_METHOD_HEART_RATE_RATIO -> "heart_rate_ratio"
            Vo2MaxRecord.MEASUREMENT_METHOD_METABOLIC_CART -> "metabolic_cart"
            Vo2MaxRecord.MEASUREMENT_METHOD_MULTISTAGE_FITNESS_TEST -> "multistage_fitness_test"
            Vo2MaxRecord.MEASUREMENT_METHOD_OTHER -> "other"
            Vo2MaxRecord.MEASUREMENT_METHOD_ROCKPORT_FITNESS_TEST -> "rockport_fitness_test"
            else -> STATE_UNKNOWN
        }
    }

    private fun getBodyTemperatureMeasurementLocation(location: Int): String {
        return when (location) {
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_ARMPIT -> "armpit"
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_EAR -> "ear"
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_FINGER -> "finger"
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_FOREHEAD -> "forehead"
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_MOUTH -> "mouth"
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_RECTUM -> "rectum"
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_TEMPORAL_ARTERY -> "temporal_artery"
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_TOE -> "toe"
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_UNKNOWN -> STATE_UNKNOWN
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_VAGINA -> "vagina"
            BodyTemperatureMeasurementLocation.MEASUREMENT_LOCATION_WRIST -> "wrist"
            else -> STATE_UNKNOWN
        }
    }
}

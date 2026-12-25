package io.homeassistant.companion.android.sensors

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ReadRecordsResponse
import androidx.health.connect.client.time.TimeRangeFilter
import io.homeassistant.companion.android.common.sensors.SensorRepository
import io.homeassistant.companion.android.common.util.STATE_UNKNOWN
import io.homeassistant.companion.android.database.sensor.Attribute
import io.homeassistant.companion.android.database.sensor.Sensor
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class HealthConnectSensorManagerTest {

    private val context = mockk<Context> {
        every { applicationContext } returns this
    }
    private val sensorRepository = mockk<SensorRepository>()

    private val sensorManager = HealthConnectSensorManager(context, sensorRepository, mockk())
    private val healthConnectClient = mockk<HealthConnectClient>(relaxed = true)

    @BeforeEach
    fun setup() {
        mockkObject(HealthConnectClient.Companion)
        every { HealthConnectClient.getOrCreate(any()) } returns healthConnectClient
        coEvery { sensorRepository.get(any()) } returns emptyList()
        coJustRun { sensorRepository.update(any()) }
        coJustRun { sensorRepository.replaceAllAttributes(any(), any()) }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given background read support when getting permission then includes background permission if appropriate`(
        available: Boolean,
    ) {
        mockkObject(healthConnectClient.features)
        every {
            healthConnectClient.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        } returns
            if (available) {
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
            } else {
                HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE
            }

        // Get permission(s) for any sensor - the actual sensor doesn't matter here
        val permissions = sensorManager.requiredPermissions(HealthConnectSensorManager.steps.id)
        assertEquals(
            available,
            permissions.contains(HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND),
        )
    }

    @Test
    fun `Given known Health Connect sleep stage types then constants are distinct`() {
        val expectedTypes = setOf(
            SleepSessionRecord.STAGE_TYPE_UNKNOWN,
            SleepSessionRecord.STAGE_TYPE_AWAKE,
            SleepSessionRecord.STAGE_TYPE_SLEEPING,
            SleepSessionRecord.STAGE_TYPE_OUT_OF_BED,
            SleepSessionRecord.STAGE_TYPE_LIGHT,
            SleepSessionRecord.STAGE_TYPE_DEEP,
            SleepSessionRecord.STAGE_TYPE_REM,
            SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
        )

        // Health Connect 1.1.0 does not expose a public list of valid stage types.
        // Review this set when upgrading the Health Connect dependency.
        assertEquals(8, expectedTypes.size)
    }

    @Test
    fun `Given sleep with stages when duration calculated then ignores awake (+ in bed) and out of bed stages`() {
        // Mock a sleep session with all possible stage types
        // Total duration: 12:00 AM-8:00 AM = 8 hours / 480 min
        // Asleep duration: 12:00 AM-4:00 AM + 5:00 AM-6:00 AM = 5 hours / 300 min
        val midnight = Instant.parse("2026-07-01T00:00:00Z")
        val mockSleepStages = listOf(
            mockk<SleepSessionRecord.Stage> {
                every { stage } returns SleepSessionRecord.STAGE_TYPE_SLEEPING
                every { startTime } returns midnight // 12:00 AM
                every { endTime } returns midnight.plus(1, ChronoUnit.HOURS) // 1:00 AM
            },
            mockk<SleepSessionRecord.Stage> {
                every { stage } returns SleepSessionRecord.STAGE_TYPE_LIGHT
                every { startTime } returns midnight.plus(1, ChronoUnit.HOURS) // 1:00 AM
                every { endTime } returns midnight.plus(2, ChronoUnit.HOURS) // 2:00 AM
            },
            mockk<SleepSessionRecord.Stage> {
                every { stage } returns SleepSessionRecord.STAGE_TYPE_DEEP
                every { startTime } returns midnight.plus(2, ChronoUnit.HOURS) // 2:00 AM
                every { endTime } returns midnight.plus(3, ChronoUnit.HOURS) // 3:00 AM
            },
            mockk<SleepSessionRecord.Stage> {
                every { stage } returns SleepSessionRecord.STAGE_TYPE_REM
                every { startTime } returns midnight.plus(3, ChronoUnit.HOURS) // 3:00 AM
                every { endTime } returns midnight.plus(4, ChronoUnit.HOURS) // 4:00 AM
            },
            mockk<SleepSessionRecord.Stage> {
                every { stage } returns SleepSessionRecord.STAGE_TYPE_AWAKE
                every { startTime } returns midnight.plus(4, ChronoUnit.HOURS) // 4:00 AM
                every { endTime } returns midnight.plus(5, ChronoUnit.HOURS) // 5:00 AM
            },
            mockk<SleepSessionRecord.Stage> {
                every { stage } returns SleepSessionRecord.STAGE_TYPE_UNKNOWN
                every { startTime } returns midnight.plus(5, ChronoUnit.HOURS) // 5:00 AM
                every { endTime } returns midnight.plus(6, ChronoUnit.HOURS) // 6:00 AM
            },
            mockk<SleepSessionRecord.Stage> {
                every { stage } returns SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED
                every { startTime } returns midnight.plus(6, ChronoUnit.HOURS) // 6:00 AM
                every { endTime } returns midnight.plus(7, ChronoUnit.HOURS) // 7:00 AM
            },
            mockk<SleepSessionRecord.Stage> {
                every { stage } returns SleepSessionRecord.STAGE_TYPE_OUT_OF_BED
                every { startTime } returns midnight.plus(7, ChronoUnit.HOURS) // 7:00 AM
                every { endTime } returns midnight.plus(8, ChronoUnit.HOURS) // 8:00 AM
            },
        )

        val result = sensorManager.analyzeSleepStages(mockSleepStages).sleepDuration
        assertEquals(300.minutes, result)
    }

    @Test
    fun `Given repeated sleep stages when analyzed then durations are summed by stage type`() {
        val midnight = Instant.parse("2026-07-01T00:00:00Z")
        val stages = listOf(
            SleepSessionRecord.Stage(
                startTime = midnight,
                endTime = midnight.plus(30, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_LIGHT,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(30, ChronoUnit.MINUTES),
                endTime = midnight.plus(90, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_DEEP,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(90, ChronoUnit.MINUTES),
                endTime = midnight.plus(150, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_LIGHT,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(150, ChronoUnit.MINUTES),
                endTime = midnight.plus(180, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_REM,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(180, ChronoUnit.MINUTES),
                endTime = midnight.plus(195, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_AWAKE,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(195, ChronoUnit.MINUTES),
                endTime = midnight.plus(205, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(205, ChronoUnit.MINUTES),
                endTime = midnight.plus(215, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_OUT_OF_BED,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(215, ChronoUnit.MINUTES),
                endTime = midnight.plus(245, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_SLEEPING,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(245, ChronoUnit.MINUTES),
                endTime = midnight.plus(260, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_UNKNOWN,
            ),
        )

        val result = sensorManager.analyzeSleepStages(stages)

        assertEquals(90.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_LIGHT])
        assertEquals(60.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_DEEP])
        assertEquals(30.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_REM])
        assertEquals(15.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_AWAKE])
        assertEquals(10.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED])
        assertEquals(10.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_OUT_OF_BED])
        assertEquals(30.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_SLEEPING])
        assertEquals(15.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_UNKNOWN])
        assertEquals(225.minutes, result.sleepDuration)
    }

    @Test
    fun `Given a missing sleep stage when analyzed then no duration is created for that stage`() {
        val midnight = Instant.parse("2026-07-01T00:00:00Z")
        val stages = listOf(
            SleepSessionRecord.Stage(
                startTime = midnight,
                endTime = midnight.plus(1, ChronoUnit.HOURS),
                stage = SleepSessionRecord.STAGE_TYPE_LIGHT,
            ),
        )

        val result = sensorManager.analyzeSleepStages(stages)

        assertFalse(result.durationByStage.containsKey(SleepSessionRecord.STAGE_TYPE_DEEP))
    }

    @Test
    fun `Given timeline disabled when analyzing sleep stages then durations remain available`() {
        val midnight = Instant.parse("2026-07-01T00:00:00Z")
        val stages = listOf(
            SleepSessionRecord.Stage(
                startTime = midnight,
                endTime = midnight.plus(30, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_LIGHT,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(30, ChronoUnit.MINUTES),
                endTime = midnight.plus(60, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_DEEP,
            ),
        )

        val result = sensorManager.analyzeSleepStages(stages, includeTimeline = false)

        assertEquals(60.minutes, result.sleepDuration)
        assertEquals(30.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_LIGHT])
        assertEquals(30.minutes, result.durationByStage[SleepSessionRecord.STAGE_TYPE_DEEP])
        assertEquals(emptyList<String>(), result.stageTypes)
        assertEquals(emptyList<Instant>(), result.stageStartTimes)
        assertEquals(emptyList<Instant>(), result.stageEndTimes)
    }

    @Test
    fun `Given sleep stages when analyzed then complete ordered timeline is preserved as primitive lists`() {
        val midnight = Instant.parse("2026-07-01T00:00:00Z")
        val stages = listOf(
            SleepSessionRecord.Stage(
                startTime = midnight,
                endTime = midnight.plus(30, ChronoUnit.MINUTES),
                stage = SleepSessionRecord.STAGE_TYPE_LIGHT,
            ),
            SleepSessionRecord.Stage(
                startTime = midnight.plus(30, ChronoUnit.MINUTES),
                endTime = midnight.plus(1, ChronoUnit.HOURS),
                stage = SleepSessionRecord.STAGE_TYPE_DEEP,
            ),
        )

        val result = sensorManager.analyzeSleepStages(stages)

        assertEquals(listOf("light", "deep"), result.stageTypes)
        assertEquals(
            listOf(
                midnight,
                midnight.plus(30, ChronoUnit.MINUTES),
            ),
            result.stageStartTimes,
        )
        assertEquals(
            listOf(
                midnight.plus(30, ChronoUnit.MINUTES),
                midnight.plus(1, ChronoUnit.HOURS),
            ),
            result.stageEndTimes,
        )
    }

    @Test
    fun `Given daily sleep duration sensors when getting permissions then all include sleep read permission`() {
        mockkObject(healthConnectClient.features)
        every {
            healthConnectClient.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        } returns HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE

        val dailySensors = listOf(
            HealthConnectSensorManager.dailySleepDuration,
            HealthConnectSensorManager.dailySleepLightDuration,
            HealthConnectSensorManager.dailySleepDeepDuration,
            HealthConnectSensorManager.dailySleepRemDuration,
            HealthConnectSensorManager.dailySleepAwakeDuration,
            HealthConnectSensorManager.dailySleepAwakeInBedDuration,
            HealthConnectSensorManager.dailySleepOutOfBedDuration,
            HealthConnectSensorManager.dailySleepUnspecifiedDuration,
            HealthConnectSensorManager.dailySleepUnknownDuration,
        )
        val expectedPermission = HealthPermission.getReadPermission(SleepSessionRecord::class)

        dailySensors.forEach { sensor ->
            val permissions = sensorManager.requiredPermissions(sensor.id)
            assertTrue(permissions.contains(expectedPermission), "Missing sleep read permission for ${sensor.id}")
        }
    }

    @Test
    fun `Given overnight sleep and afternoon nap when requesting sensor update then daily sleep sensors sum durations and stages`() = runTest {
        mockkObject(healthConnectClient.features)
        every {
            healthConnectClient.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        } returns HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE
        coEvery { healthConnectClient.permissionController.getGrantedPermissions() } returns setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
        )

        val dailySensorIds = listOf(
            HealthConnectSensorManager.dailySleepDuration.id,
            HealthConnectSensorManager.dailySleepLightDuration.id,
            HealthConnectSensorManager.dailySleepDeepDuration.id,
            HealthConnectSensorManager.dailySleepRemDuration.id,
            HealthConnectSensorManager.dailySleepAwakeDuration.id,
            HealthConnectSensorManager.dailySleepAwakeInBedDuration.id,
            HealthConnectSensorManager.dailySleepOutOfBedDuration.id,
            HealthConnectSensorManager.dailySleepUnspecifiedDuration.id,
            HealthConnectSensorManager.dailySleepUnknownDuration.id,
        )
        dailySensorIds.forEach { sensorId ->
            coEvery { sensorRepository.get(sensorId) } returns listOf(
                Sensor(id = sensorId, serverId = 1, enabled = true, state = ""),
            )
        }

        val updatedStates = mutableMapOf<String, String>()
        val updatedAttributes = mutableMapOf<String, Map<String, String>>()
        coEvery { sensorRepository.update(any()) } answers {
            val sensor = firstArg<Sensor>()
            updatedStates[sensor.id] = sensor.state
        }
        coEvery { sensorRepository.replaceAllAttributes(any(), any()) } answers {
            val sensorId = firstArg<String>()
            val attrs = secondArg<List<Attribute>>()
            updatedAttributes[sensorId] = attrs.associate { it.name to it.value }
        }

        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now(zoneId)
        val yesterday = today.minusDays(1)

        // Yesterday's sleep (ended yesterday at 07:00 local) - should be excluded
        val yesterdayStart = yesterday.minusDays(1).atTime(23, 0).atZone(zoneId).toInstant()
        val yesterdayEnd = yesterday.atTime(7, 0).atZone(zoneId).toInstant()
        val yesterdayRecord = mockSleepSession(
            startTime = yesterdayStart,
            endTime = yesterdayEnd,
            stages = listOf(
                SleepSessionRecord.Stage(yesterdayStart, yesterdayEnd, SleepSessionRecord.STAGE_TYPE_SLEEPING),
            ),
            source = "com.fitbit.FitbitMobile",
        )

        // Overnight sleep (yesterday 23:30 local -> today 07:30 local):
        // 300 min light, 90 min deep, 60 min REM (450 min asleep), 30 min awake
        val overnightStart = yesterday.atTime(23, 30).atZone(zoneId).toInstant()
        val overnightEnd = today.atTime(7, 30).atZone(zoneId).toInstant()
        val overnightRecord = mockSleepSession(
            startTime = overnightStart,
            endTime = overnightEnd,
            stages = listOf(
                SleepSessionRecord.Stage(
                    overnightStart,
                    overnightStart.plus(300, ChronoUnit.MINUTES),
                    SleepSessionRecord.STAGE_TYPE_LIGHT,
                ),
                SleepSessionRecord.Stage(
                    overnightStart.plus(300, ChronoUnit.MINUTES),
                    overnightStart.plus(390, ChronoUnit.MINUTES),
                    SleepSessionRecord.STAGE_TYPE_DEEP,
                ),
                SleepSessionRecord.Stage(
                    overnightStart.plus(390, ChronoUnit.MINUTES),
                    overnightStart.plus(450, ChronoUnit.MINUTES),
                    SleepSessionRecord.STAGE_TYPE_REM,
                ),
                SleepSessionRecord.Stage(
                    overnightStart.plus(450, ChronoUnit.MINUTES),
                    overnightEnd,
                    SleepSessionRecord.STAGE_TYPE_AWAKE,
                ),
            ),
            source = "com.fitbit.FitbitMobile",
        )

        // Afternoon nap (today 15:39 local -> today 16:06 local):
        // 3 min awake, 22 min light, 2 min deep (24 min asleep)
        val napStart = today.atTime(15, 39).atZone(zoneId).toInstant()
        val napEnd = today.atTime(16, 6).atZone(zoneId).toInstant()
        val napRecord = mockSleepSession(
            startTime = napStart,
            endTime = napEnd,
            stages = listOf(
                SleepSessionRecord.Stage(
                    napStart,
                    napStart.plus(3, ChronoUnit.MINUTES),
                    SleepSessionRecord.STAGE_TYPE_AWAKE,
                ),
                SleepSessionRecord.Stage(
                    napStart.plus(3, ChronoUnit.MINUTES),
                    napStart.plus(25, ChronoUnit.MINUTES),
                    SleepSessionRecord.STAGE_TYPE_LIGHT,
                ),
                SleepSessionRecord.Stage(
                    napStart.plus(25, ChronoUnit.MINUTES),
                    napEnd,
                    SleepSessionRecord.STAGE_TYPE_DEEP,
                ),
            ),
            source = "com.fitbit.FitbitMobile",
        )

        val response = mockk<ReadRecordsResponse<SleepSessionRecord>> {
            every { records } returns listOf(yesterdayRecord, overnightRecord, napRecord)
            every { pageToken } returns null
        }
        val requestSlot = slot<ReadRecordsRequest<SleepSessionRecord>>()
        coEvery { healthConnectClient.readRecords(capture(requestSlot)) } returns response

        sensorManager.requestSensorUpdate()

        assertEquals(
            ReadRecordsRequest(
                recordType = SleepSessionRecord::class,
                timeRangeFilter = TimeRangeFilter.between(
                    LocalDateTime.of(yesterday, LocalTime.MIDNIGHT),
                    LocalDateTime.of(today, LocalTime.MAX),
                ),
                ascendingOrder = true,
            ),
            requestSlot.captured,
        )

        assertEquals("474", updatedStates[HealthConnectSensorManager.dailySleepDuration.id])
        assertEquals("322", updatedStates[HealthConnectSensorManager.dailySleepLightDuration.id])
        assertEquals("92", updatedStates[HealthConnectSensorManager.dailySleepDeepDuration.id])
        assertEquals("60", updatedStates[HealthConnectSensorManager.dailySleepRemDuration.id])
        assertEquals("33", updatedStates[HealthConnectSensorManager.dailySleepAwakeDuration.id])
        assertEquals("0", updatedStates[HealthConnectSensorManager.dailySleepAwakeInBedDuration.id])
        assertEquals("0", updatedStates[HealthConnectSensorManager.dailySleepOutOfBedDuration.id])
        assertEquals("0", updatedStates[HealthConnectSensorManager.dailySleepUnspecifiedDuration.id])
        assertEquals("0", updatedStates[HealthConnectSensorManager.dailySleepUnknownDuration.id])

        val durationAttrs = updatedAttributes.getValue(HealthConnectSensorManager.dailySleepDuration.id)
        assertEquals("""["$overnightStart","$napStart"]""", durationAttrs["startTimes"])
        assertEquals("""["$overnightEnd","$napEnd"]""", durationAttrs["endTimes"])
        assertEquals("""["com.fitbit.FitbitMobile"]""", durationAttrs["sources"])
        assertEquals("""["light","deep","rem","awake","awake","light","deep"]""", durationAttrs["stageTypes"])

        val lightAttrs = updatedAttributes.getValue(HealthConnectSensorManager.dailySleepLightDuration.id)
        assertEquals("""["$overnightStart","$napStart"]""", lightAttrs["startTimes"])
        assertEquals("""["$overnightEnd","$napEnd"]""", lightAttrs["endTimes"])
        assertEquals("""["com.fitbit.FitbitMobile"]""", lightAttrs["sources"])
        assertFalse(lightAttrs.containsKey("stageTypes"))
    }

    @Test
    fun `Given no sleep sessions today when requesting sensor update then daily sleep sensors report zero`() = runTest {
        mockkObject(healthConnectClient.features)
        every {
            healthConnectClient.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        } returns HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE
        coEvery { healthConnectClient.permissionController.getGrantedPermissions() } returns setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
        )

        listOf(
            HealthConnectSensorManager.dailySleepDuration.id,
            HealthConnectSensorManager.dailySleepLightDuration.id,
        ).forEach { sensorId ->
            coEvery { sensorRepository.get(sensorId) } returns listOf(
                Sensor(id = sensorId, serverId = 1, enabled = true, state = ""),
            )
        }

        val updatedStates = mutableMapOf<String, String>()
        val updatedAttributes = mutableMapOf<String, Map<String, String>>()
        coEvery { sensorRepository.update(any()) } answers {
            val sensor = firstArg<Sensor>()
            updatedStates[sensor.id] = sensor.state
        }
        coEvery { sensorRepository.replaceAllAttributes(any(), any()) } answers {
            val sensorId = firstArg<String>()
            val attrs = secondArg<List<Attribute>>()
            updatedAttributes[sensorId] = attrs.associate { it.name to it.value }
        }

        val response = mockk<ReadRecordsResponse<SleepSessionRecord>> {
            every { records } returns emptyList()
            every { pageToken } returns null
        }
        coEvery { healthConnectClient.readRecords<SleepSessionRecord>(any()) } returns response

        sensorManager.requestSensorUpdate()

        assertEquals("0", updatedStates[HealthConnectSensorManager.dailySleepDuration.id])
        assertEquals("0", updatedStates[HealthConnectSensorManager.dailySleepLightDuration.id])
        val durationAttrs = updatedAttributes.getValue(HealthConnectSensorManager.dailySleepDuration.id)
        assertEquals("[]", durationAttrs["startTimes"])
        assertEquals("[]", durationAttrs["endTimes"])
        assertEquals("[]", durationAttrs["sources"])
        assertEquals("[]", durationAttrs["stageTypes"])
    }

    @Test
    fun `Given paginated sleep records when requesting sensor update then all pages are aggregated`() = runTest {
        mockkObject(healthConnectClient.features)
        every {
            healthConnectClient.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        } returns HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE
        coEvery { healthConnectClient.permissionController.getGrantedPermissions() } returns setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
        )
        coEvery { sensorRepository.get(HealthConnectSensorManager.dailySleepDuration.id) } returns listOf(
            Sensor(id = HealthConnectSensorManager.dailySleepDuration.id, serverId = 1, enabled = true, state = ""),
        )

        val updatedStates = mutableMapOf<String, String>()
        coEvery { sensorRepository.update(any()) } answers {
            val sensor = firstArg<Sensor>()
            updatedStates[sensor.id] = sensor.state
        }

        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now(zoneId)
        val firstStart = today.minusDays(1).atTime(23, 0).atZone(zoneId).toInstant()
        val firstEnd = today.atTime(5, 0).atZone(zoneId).toInstant()
        val secondStart = today.atTime(14, 0).atZone(zoneId).toInstant()
        val secondEnd = today.atTime(14, 30).atZone(zoneId).toInstant()

        val firstPage = mockk<ReadRecordsResponse<SleepSessionRecord>> {
            every { records } returns listOf(
                mockSleepSession(
                    startTime = firstStart,
                    endTime = firstEnd,
                    stages = listOf(
                        SleepSessionRecord.Stage(firstStart, firstEnd, SleepSessionRecord.STAGE_TYPE_LIGHT),
                    ),
                    source = "com.fitbit.FitbitMobile",
                ),
            )
            every { pageToken } returns "page-2"
        }
        val secondPage = mockk<ReadRecordsResponse<SleepSessionRecord>> {
            every { records } returns listOf(
                mockSleepSession(
                    startTime = secondStart,
                    endTime = secondEnd,
                    stages = listOf(
                        SleepSessionRecord.Stage(secondStart, secondEnd, SleepSessionRecord.STAGE_TYPE_LIGHT),
                    ),
                    source = "com.fitbit.FitbitMobile",
                ),
            )
            every { pageToken } returns null
        }

        val capturedRequests = mutableListOf<ReadRecordsRequest<SleepSessionRecord>>()
        coEvery { healthConnectClient.readRecords(capture(capturedRequests)) } returnsMany listOf(firstPage, secondPage)

        sensorManager.requestSensorUpdate()

        assertEquals(2, capturedRequests.size)
        assertEquals(
            ReadRecordsRequest(
                recordType = SleepSessionRecord::class,
                timeRangeFilter = TimeRangeFilter.between(
                    LocalDateTime.of(today.minusDays(1), LocalTime.MIDNIGHT),
                    LocalDateTime.of(today, LocalTime.MAX),
                ),
                ascendingOrder = true,
                pageToken = null,
            ),
            capturedRequests[0],
        )
        assertEquals(
            ReadRecordsRequest(
                recordType = SleepSessionRecord::class,
                timeRangeFilter = TimeRangeFilter.between(
                    LocalDateTime.of(today.minusDays(1), LocalTime.MIDNIGHT),
                    LocalDateTime.of(today, LocalTime.MAX),
                ),
                ascendingOrder = true,
                pageToken = "page-2",
            ),
            capturedRequests[1],
        )
        assertEquals("390", updatedStates[HealthConnectSensorManager.dailySleepDuration.id])
    }

    @Test
    fun `Given overlapping sleep sessions from different sources when requesting sensor update then duplicate sleep is not double counted`() = runTest {
        mockkObject(healthConnectClient.features)
        every {
            healthConnectClient.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        } returns HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE
        coEvery { healthConnectClient.permissionController.getGrantedPermissions() } returns setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
        )
        coEvery { sensorRepository.get(HealthConnectSensorManager.dailySleepDuration.id) } returns listOf(
            Sensor(id = HealthConnectSensorManager.dailySleepDuration.id, serverId = 1, enabled = true, state = ""),
        )

        val updatedStates = mutableMapOf<String, String>()
        val updatedAttributes = mutableMapOf<String, Map<String, String>>()
        coEvery { sensorRepository.update(any()) } answers {
            val sensor = firstArg<Sensor>()
            updatedStates[sensor.id] = sensor.state
        }
        coEvery { sensorRepository.replaceAllAttributes(any(), any()) } answers {
            val sensorId = firstArg<String>()
            val attrs = secondArg<List<Attribute>>()
            updatedAttributes[sensorId] = attrs.associate { it.name to it.value }
        }

        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now(zoneId)
        val fitbitStart = today.minusDays(1).atTime(23, 0).atZone(zoneId).toInstant()
        val fitbitEnd = today.atTime(7, 0).atZone(zoneId).toInstant()
        val googleFitStart = today.minusDays(1).atTime(23, 5).atZone(zoneId).toInstant()
        val googleFitEnd = today.atTime(6, 55).atZone(zoneId).toInstant()
        val napStart = today.atTime(14, 0).atZone(zoneId).toInstant()
        val napEnd = today.atTime(14, 30).atZone(zoneId).toInstant()

        val fitbitOvernight = mockSleepSession(
            startTime = fitbitStart,
            endTime = fitbitEnd,
            stages = listOf(
                SleepSessionRecord.Stage(
                    fitbitStart,
                    fitbitStart.plus(420, ChronoUnit.MINUTES),
                    SleepSessionRecord.STAGE_TYPE_LIGHT,
                ),
                SleepSessionRecord.Stage(
                    fitbitStart.plus(420, ChronoUnit.MINUTES),
                    fitbitEnd,
                    SleepSessionRecord.STAGE_TYPE_DEEP,
                ),
            ),
            source = "com.fitbit.FitbitMobile",
        )
        val googleFitOvernight = mockSleepSession(
            startTime = googleFitStart,
            endTime = googleFitEnd,
            stages = listOf(
                SleepSessionRecord.Stage(googleFitStart, googleFitEnd, SleepSessionRecord.STAGE_TYPE_SLEEPING),
            ),
            source = "com.google.android.apps.fitness",
        )
        val nap = mockSleepSession(
            startTime = napStart,
            endTime = napEnd,
            stages = listOf(
                SleepSessionRecord.Stage(napStart, napEnd, SleepSessionRecord.STAGE_TYPE_LIGHT),
            ),
            source = "com.fitbit.FitbitMobile",
        )

        val response = mockk<ReadRecordsResponse<SleepSessionRecord>> {
            every { records } returns listOf(fitbitOvernight, googleFitOvernight, nap)
            every { pageToken } returns null
        }
        coEvery { healthConnectClient.readRecords<SleepSessionRecord>(any()) } returns response

        sensorManager.requestSensorUpdate()

        assertEquals("510", updatedStates[HealthConnectSensorManager.dailySleepDuration.id])
        val attrs = updatedAttributes.getValue(HealthConnectSensorManager.dailySleepDuration.id)
        assertEquals("""["$fitbitStart","$napStart"]""", attrs["startTimes"])
        assertEquals("""["$fitbitEnd","$napEnd"]""", attrs["endTimes"])
        assertEquals("""["com.fitbit.FitbitMobile"]""", attrs["sources"])
    }

    @Test
    fun `Given partially overlapping sleep sessions from different sources when requesting sensor update then unique intervals are preserved`() = runTest {
        mockkObject(healthConnectClient.features)
        every {
            healthConnectClient.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        } returns HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE
        coEvery { healthConnectClient.permissionController.getGrantedPermissions() } returns setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
        )
        listOf(
            HealthConnectSensorManager.dailySleepDuration.id,
            HealthConnectSensorManager.dailySleepLightDuration.id,
            HealthConnectSensorManager.dailySleepDeepDuration.id,
        ).forEach { sensorId ->
            coEvery { sensorRepository.get(sensorId) } returns listOf(
                Sensor(id = sensorId, serverId = 1, enabled = true, state = ""),
            )
        }

        val updatedStates = mutableMapOf<String, String>()
        val updatedAttributes = mutableMapOf<String, Map<String, String>>()
        coEvery { sensorRepository.update(any()) } answers {
            val sensor = firstArg<Sensor>()
            updatedStates[sensor.id] = sensor.state
        }
        coEvery { sensorRepository.replaceAllAttributes(any(), any()) } answers {
            val sensorId = firstArg<String>()
            val attrs = secondArg<List<Attribute>>()
            updatedAttributes[sensorId] = attrs.associate { it.name to it.value }
        }

        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now(zoneId)
        val firstStart = today.atTime(0, 0).atZone(zoneId).toInstant()
        val firstEnd = firstStart.plus(6, ChronoUnit.HOURS)
        val secondStart = firstStart.plus(5, ChronoUnit.HOURS)
        val secondEnd = firstStart.plus(8, ChronoUnit.HOURS)

        // Longer session (6h deep) wins the overlapping hour (05:00-06:00);
        // shorter session (3h light) keeps its non-overlapping 2h tail (06:00-08:00).
        val firstSession = mockSleepSession(
            startTime = firstStart,
            endTime = firstEnd,
            stages = listOf(
                SleepSessionRecord.Stage(firstStart, firstEnd, SleepSessionRecord.STAGE_TYPE_DEEP),
            ),
            source = "com.fitbit.FitbitMobile",
        )
        val secondSession = mockSleepSession(
            startTime = secondStart,
            endTime = secondEnd,
            stages = listOf(
                SleepSessionRecord.Stage(secondStart, secondEnd, SleepSessionRecord.STAGE_TYPE_LIGHT),
            ),
            source = "com.google.android.apps.fitness",
        )

        val response = mockk<ReadRecordsResponse<SleepSessionRecord>> {
            every { records } returns listOf(firstSession, secondSession)
            every { pageToken } returns null
        }
        coEvery { healthConnectClient.readRecords<SleepSessionRecord>(any()) } returns response

        sensorManager.requestSensorUpdate()

        assertEquals("480", updatedStates[HealthConnectSensorManager.dailySleepDuration.id])
        assertEquals("360", updatedStates[HealthConnectSensorManager.dailySleepDeepDuration.id])
        assertEquals("120", updatedStates[HealthConnectSensorManager.dailySleepLightDuration.id])

        val attrs = updatedAttributes.getValue(HealthConnectSensorManager.dailySleepDuration.id)
        assertEquals("""["$firstStart","$secondStart"]""", attrs["startTimes"])
        assertEquals("""["$firstEnd","$secondEnd"]""", attrs["endTimes"])
        assertEquals("""["com.fitbit.FitbitMobile","com.google.android.apps.fitness"]""", attrs["sources"])
        assertEquals("""["deep","light"]""", attrs["stageTypes"])
        assertEquals("""["$firstStart","$firstEnd"]""", attrs["stageStartTimes"])
        assertEquals("""["$firstEnd","$secondEnd"]""", attrs["stageEndTimes"])
    }

    @Test
    fun `Given a sleep session without stages when requesting sensor update then total includes session span and stage sensors report unknown`() = runTest {
        mockkObject(healthConnectClient.features)
        every {
            healthConnectClient.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)
        } returns HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE
        coEvery { healthConnectClient.permissionController.getGrantedPermissions() } returns setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
        )
        listOf(
            HealthConnectSensorManager.dailySleepDuration.id,
            HealthConnectSensorManager.dailySleepLightDuration.id,
        ).forEach { sensorId ->
            coEvery { sensorRepository.get(sensorId) } returns listOf(
                Sensor(id = sensorId, serverId = 1, enabled = true, state = ""),
            )
        }

        val updatedStates = mutableMapOf<String, String>()
        coEvery { sensorRepository.update(any()) } answers {
            val sensor = firstArg<Sensor>()
            updatedStates[sensor.id] = sensor.state
        }

        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now(zoneId)
        val overnightStart = today.minusDays(1).atTime(23, 0).atZone(zoneId).toInstant()
        val overnightEnd = today.atTime(6, 0).atZone(zoneId).toInstant()
        val napStart = today.atTime(14, 0).atZone(zoneId).toInstant()
        val napEnd = today.atTime(14, 30).atZone(zoneId).toInstant()

        val stagedOvernight = mockSleepSession(
            startTime = overnightStart,
            endTime = overnightEnd,
            stages = listOf(
                SleepSessionRecord.Stage(overnightStart, overnightEnd, SleepSessionRecord.STAGE_TYPE_LIGHT),
            ),
            source = "com.fitbit.FitbitMobile",
        )
        val unstagedNap = mockSleepSession(
            startTime = napStart,
            endTime = napEnd,
            stages = emptyList(),
            source = "com.example.sleep",
        )

        val response = mockk<ReadRecordsResponse<SleepSessionRecord>> {
            every { records } returns listOf(stagedOvernight, unstagedNap)
            every { pageToken } returns null
        }
        coEvery { healthConnectClient.readRecords<SleepSessionRecord>(any()) } returns response

        sensorManager.requestSensorUpdate()

        assertEquals("450", updatedStates[HealthConnectSensorManager.dailySleepDuration.id])
        assertEquals(STATE_UNKNOWN, updatedStates[HealthConnectSensorManager.dailySleepLightDuration.id])
    }

    private fun mockSleepSession(
        startTime: Instant,
        endTime: Instant,
        stages: List<SleepSessionRecord.Stage>,
        source: String,
        endZoneOffset: ZoneOffset? = null,
    ): SleepSessionRecord = mockk {
        every { this@mockk.startTime } returns startTime
        every { this@mockk.endTime } returns endTime
        every { this@mockk.endZoneOffset } returns endZoneOffset
        every { this@mockk.stages } returns stages
        every { metadata.dataOrigin.packageName } returns source
    }
}

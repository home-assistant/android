package io.homeassistant.companion.android.common.sensors

import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.database.sensor.Attribute
import io.homeassistant.companion.android.database.sensor.Sensor
import io.homeassistant.companion.android.database.sensor.SensorDao
import io.homeassistant.companion.android.database.sensor.SensorSetting
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerDao
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import timber.log.Timber

/**
 * [SensorRepository] backed by [SensorDao], with [ServerDao] providing the configured servers and
 * [basicSensors] the sensor definitions used to fill in defaults. See [SensorRepository] for the behavior.
 */
internal class SensorRepositoryImpl @Inject constructor(
    private val dao: SensorDao,
    private val serverDao: ServerDao,
    basicSensors: Set<@JvmSuppressWildcards SensorManager.BasicSensor>,
) : SensorRepository {

    // Sensor enabled-by-default per sensor id, used to synthesize a Sensor when no row exists.
    private val enabledByDefaultById: Map<String, Boolean> = basicSensors.associate { it.id to it.enabledByDefault }

    // Declared settings per sensor id, keyed by setting name and kept in declaration order.
    private val settingDefinitionsBySensorId: Map<String, Map<String, SensorManager.BasicSensor.Setting>> =
        basicSensors.associate { sensor -> sensor.id to sensor.settings.associateBy { it.name } }

    // This could in theory return orphan sensors for removed servers where the DB was not cleared properly
    override suspend fun get(id: String): List<Sensor> = sensorsByServer(id, dao.get(id), serverDao.getAll())

    override suspend fun get(id: String, serverId: Int): Sensor? = dao.get(id, serverId) ?: defaultSensor(id, serverId)

    override fun getAllFlow(): Flow<List<Sensor>> = combine(dao.getAllFlow(), serverDao.getAllFlow()) { rows, servers ->
        withDefaults(rows, servers.filter { it.connection.isRegistered }.map { it.id })
    }

    override suspend fun getFull(id: String): Map<Sensor, List<Attribute>> =
        fullByServer(id, dao.getFull(id), serverDao.getAll())

    override suspend fun getFull(id: String, serverId: Int): Map<Sensor, List<Attribute>> {
        val existing = dao.getFull(id, serverId)
        if (existing.isNotEmpty()) return existing
        val default = defaultSensor(id, serverId) ?: return emptyMap()
        return mapOf(default to emptyList())
    }

    override fun getFullFlow(id: String): Flow<Map<Sensor, List<Attribute>>> =
        combine(dao.getFullFlow(id), serverDao.getAllFlow()) { existing, servers ->
            fullByServer(id, existing, servers)
        }

    // A default-enabled sensor counts even before it has a stored row, so this is the
    // count of effective-enabled (sensor, server) pairs, not just persisted enabled rows. Rather than
    // synthesizing a full per-server list, start from the default-enabled count for every configured
    // server and treat each stored row as an override that adjusts its sensor's default contribution.
    override suspend fun getEnabledCount(): Int {
        val serverIds = configuredServerIds().toSet()
        val defaultEnabledCount = enabledByDefaultById.count { (_, enabledByDefault) -> enabledByDefault }
        var count = serverIds.size * defaultEnabledCount
        for (row in dao.getAll()) {
            // Skip rows that don't contribute to the effective count: sensors that aren't annotated
            // don't exist, and rows for removed (non-configured) servers must not be counted.
            val enabledByDefault = enabledByDefaultById[row.id] ?: continue
            if (row.serverId !in serverIds) continue
            if (row.enabled != enabledByDefault) {
                count += if (row.enabled) 1 else -1
            }
        }
        return count
    }

    override suspend fun update(sensor: Sensor) = dao.upsert(sensor)

    override suspend fun setSensorEnabled(sensorId: String, serverIds: List<Int>, enabled: Boolean) =
        dao.setSensorEnabled(sensorId, serverIds, enabled)

    override suspend fun setSensorsEnabled(sensorIds: List<String>, serverId: Int, enabled: Boolean) =
        dao.setSensorsEnabled(sensorIds, serverId, enabled)

    override suspend fun updateLastSentStateAndIcon(sensorId: String, serverId: Int, state: String?, icon: String?) =
        dao.updateLastSentStateAndIcon(sensorId, serverId, state, icon)

    override suspend fun updateLastSentStatesAndIcons(sensorId: String, state: String?, icon: String?) =
        dao.updateLastSentStatesAndIcons(sensorId, state, icon)

    override suspend fun removeServer(serverId: Int) = dao.removeServer(serverId)

    override suspend fun resetRegistrationForServer(serverId: Int) = dao.resetRegistrationForServer(serverId)

    override suspend fun removeSensorsExceptServers(serverIds: List<Int>) {
        val toRemove = dao.getAllExceptServer(serverIds)
        if (toRemove.isEmpty()) return
        Timber.i("Cleaning up ${toRemove.size} sensor entries")
        toRemove.forEach { dao.removeSensor(it.id, it.serverId) }
    }

    override suspend fun add(attribute: Attribute) = dao.add(attribute)
    override suspend fun add(attributes: List<Attribute>) = dao.add(attributes)
    override suspend fun replaceAllAttributes(sensorId: String, attributes: List<Attribute>) =
        dao.replaceAllAttributes(sensorId, attributes)

    override suspend fun getSettings(id: String) = settingsWithDefaults(id, dao.getSettings(id))
    override fun getSettingsFlow(id: String) = dao.getSettingsFlow(id).map { settingsWithDefaults(id, it) }
    override suspend fun addDynamicSetting(sensorSetting: SensorSetting) = dao.add(sensorSetting)
    override suspend fun updateSettingEnabled(sensorId: String, settingName: String, enabled: Boolean) {
        settingForUpdate(sensorId, settingName)?.let { dao.upsertSettingEnabled(it, enabled) }
    }

    override suspend fun updateSettingValue(sensorId: String, settingName: String, value: String) {
        settingForUpdate(sensorId, settingName)?.let { dao.upsertSettingValue(it, value) }
    }
    override suspend fun getOrInitializeSettingValue(
        sensorId: String,
        settingName: String,
        initialValue: String,
    ): String = settingForUpdate(sensorId, settingName)?.let {
        dao.getOrInitializeSettingValue(it, initialValue)
    } ?: initialValue

    override suspend fun removeSetting(sensorId: String, settingName: String) = dao.removeSetting(sensorId, settingName)
    override suspend fun removeSettings(sensorId: String, settingNames: List<String>) =
        dao.removeSettings(sensorId, settingNames)

    private suspend fun configuredServerIds(): List<Int> = serverDao.getAll()
        .filter { it.connection.isRegistered }
        .map { it.id }

    private fun settingsWithDefaults(id: String, stored: List<SensorSetting>): List<SensorSetting> {
        val definitions = settingDefinitionsBySensorId[id].orEmpty()
        if (definitions.isEmpty()) return stored

        val storedByName = stored.associateBy { it.name }
        val declared = definitions.values.map { definition ->
            val declaredSetting = definition.toSensorSetting(id)
            storedByName[definition.name]?.let {
                declaredSetting.copy(value = it.value, enabled = it.enabled)
            } ?: declaredSetting
        }
        return declared + stored.filterNot { it.name in definitions }
    }

    private suspend fun settingForUpdate(sensorId: String, settingName: String): SensorSetting? {
        val setting = getSettings(sensorId).firstOrNull { it.name == settingName }
        if (setting == null) {
            FailFast.fail { "No setting defined for sensor id=$sensorId, name=$settingName" }
        }
        return setting
    }

    private fun SensorManager.BasicSensor.Setting.toSensorSetting(sensorId: String) = SensorSetting(
        sensorId = sensorId,
        name = name,
        value = defaultValue,
        valueType = type,
        enabled = enabledByDefault,
        entries = if (this is SensorManager.BasicSensor.Setting.Options) entries else emptyList(),
    )

    /**
     * In-memory default state for ([id], [serverId]), or `null` when [id] has no backing
     * `BasicSensor` - meaning the sensor does not exist. That should never happen for
     * a sensor the app actually queries, so it is also surfaced via [FailFast].
     */
    private fun defaultSensor(id: String, serverId: Int): Sensor? {
        val enabledByDefault = enabledByDefaultById[id]
        if (enabledByDefault == null) {
            FailFast.fail { "No BasicSensor defined for sensor id=$id" }
            return null
        }
        return Sensor(id = id, serverId = serverId, enabled = enabledByDefault, state = "")
    }

    /**
     * Row-or-default state for [id], one entry per registered server in [servers] plus any stored
     * row not belonging to an unregistered (restorable) server, using [rows] where present and the
     * sensor definition otherwise.
     */
    private fun sensorsByServer(id: String, rows: List<Sensor>, servers: List<Server>): List<Sensor> {
        val registeredServerIds = servers.filter { it.connection.isRegistered }.map { it.id }
        val unregisteredServerIds = servers.filterNot { it.connection.isRegistered }.map { it.id }.toSet()
        val byServer = rows.associateBy { it.serverId }
        return (registeredServerIds + byServer.keys).toSet()
            .filterNot { it in unregisteredServerIds }
            .mapNotNull { serverId -> byServer[serverId] ?: defaultSensor(id, serverId) }
    }

    /** [sensorsByServer] paired with each sensor's attributes (empty for a defaulted sensor). */
    private fun fullByServer(
        id: String,
        existing: Map<Sensor, List<Attribute>>,
        servers: List<Server>,
    ): Map<Sensor, List<Attribute>> = sensorsByServer(id, existing.keys.toList(), servers)
        .associateWith { sensor -> existing[sensor] ?: emptyList() }

    /**
     * Every defined sensor across [serverIds], as its stored row in [rows] when present or a the
     * default otherwise. Stored rows for undefined sensors are **not** surfaced - only defined
     * sensors exist.
     */
    private fun withDefaults(rows: List<Sensor>, serverIds: Collection<Int>): List<Sensor> {
        val byKey = rows.associateBy { it.id to it.serverId }
        return serverIds.flatMap { serverId ->
            enabledByDefaultById.keys.mapNotNull { id -> byKey[id to serverId] ?: defaultSensor(id, serverId) }
        }
    }
}

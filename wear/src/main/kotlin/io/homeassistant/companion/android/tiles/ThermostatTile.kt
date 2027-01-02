package io.homeassistant.companion.android.tiles

import android.graphics.Bitmap
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.protolayout.StateBuilders.State
import androidx.wear.protolayout.expression.dynamicDataMapOf
import androidx.wear.protolayout.expression.floatAppDataKey
import androidx.wear.protolayout.expression.intAppDataKey
import androidx.wear.protolayout.expression.mapTo
import androidx.wear.protolayout.expression.stringAppDataKey
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.RequestBuilders.ResourcesRequest
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Fan
import io.github.timoptr.mdiicons.generated.Snowflake
import io.github.timoptr.mdiicons.generated.Thermostat
import io.github.timoptr.mdiicons.generated.WaterPercent
import io.github.timoptr.mdiicons.toBitmap
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.integration.display.awaitLoadedOrNull
import io.homeassistant.companion.android.common.data.prefs.WearPrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.wear.ThermostatTile
import io.homeassistant.companion.android.database.wear.ThermostatTileDao
import io.homeassistant.companion.android.home.HomeActivity
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Raw state shown while a turn on is not reported by the server yet, the climate entity then reports its actual mode. */
private const val PRESUMED_ON_STATE = "heat"

/** How long a presumed power state or target temperature is shown at most, in case the server never reports it. */
private val PRESUMED_TIMEOUT = 30.seconds

private const val SMALL_DISPLAY_MAX_DP = 192

private fun Float.isValidTarget(limits: ClosedFloatingPointRange<Float>): Boolean = isFinite() && this in limits

/** Adjust one selected endpoint, or move the whole range when both or neither are selected. */
internal fun adjustTemperatureRange(
    range: Pair<Float, Float>,
    delta: Float,
    limits: ClosedFloatingPointRange<Float>,
    lowSelected: Boolean,
    highSelected: Boolean,
): Pair<Float, Float> {
    val (low, high) = range
    val rangeInLimits = low.isValidTarget(limits) && high.isValidTarget(limits)
    if (!delta.isFinite() || !rangeInLimits || low > high) return range

    // Use the reported decimal values, not their binary floating-point approximations.
    val lowDecimal = low.toString().toBigDecimal()
    val highDecimal = high.toString().toBigDecimal()
    val step = delta.toString().toBigDecimal()
    val nextLow = if (lowSelected || !highSelected) lowDecimal + step else lowDecimal
    val nextHigh = if (highSelected || !lowSelected) highDecimal + step else highDecimal
    // Do not narrow the range below one adjustment step, or its existing separation if smaller.
    val separation = minOf(step.abs(), highDecimal - lowDecimal)
    val nextRange = nextLow.toFloat() to nextHigh.toFloat()
    val withinLimits = nextRange.first.isValidTarget(limits) && nextRange.second.isValidTarget(limits)
    return if (withinLimits && nextHigh - nextLow >= separation) {
        nextRange
    } else {
        range
    }
}

/** Small screens need the space for thermostat controls rather than the entity name. */
internal fun shouldShowThermostatName(showEntityName: Boolean?, screenWidthDp: Int, screenHeightDp: Int): Boolean {
    val screenSize = minOf(screenWidthDp, screenHeightDp)
    return showEntityName == true && (screenSize <= 0 || screenSize > SMALL_DISPLAY_MAX_DP)
}

internal const val TAP_ACTION_MODE_PREFIX = "Mode:"
internal const val TAP_ACTION_MODE_PAGE_PREFIX = "Modes:"
internal const val TAP_ACTION_MODE_BACK = "ModeBack"

/** Only accept mode actions offered by the current climate entity. */
internal fun requestedHvacMode(action: String, rawState: String, modes: List<String>): String? {
    if (rawState == "unavailable" || rawState == "unknown") return null
    return action.takeIf { it.startsWith(TAP_ACTION_MODE_PREFIX) }
        ?.removePrefix(TAP_ACTION_MODE_PREFIX)
        ?.takeIf { it.isNotBlank() && it in modes }
}

internal const val TAP_ACTION_SELECT_LOW = "SelectLow"
internal const val TAP_ACTION_SELECT_HIGH = "SelectHigh"
internal const val TAP_ACTION_RANGE_UP = "RangeUp"
internal const val TAP_ACTION_RANGE_DOWN = "RangeDown"
private val STATE_SCOPE = stringAppDataKey("thermostat_scope")
private val STATE_SELECTION = intAppDataKey("thermostat_selection")
private val STATE_LOW = floatAppDataKey("thermostat_low")
private val STATE_HIGH = floatAppDataKey("thermostat_high")
private val STATE_PENDING_MODE = stringAppDataKey("thermostat_mode")
private val STATE_PENDING_AT = stringAppDataKey("thermostat_pending_at")

/** A range is usable only when both endpoints are finite and ordered. */
private fun validTemperatureRange(low: Float?, high: Float?): Pair<Float, Float>? {
    if (low == null || high == null) return null
    return if (low.isFinite() && high.isFinite() && low <= high) low to high else null
}

/** Temporary tile interaction state; no changes to persisted tile preferences. */
internal data class ThermostatInteraction(
    val selection: Int = 0,
    val pendingRange: Pair<Float, Float>? = null,
    val pendingMode: String? = null,
    val pendingAt: Long = 0,
) {
    val lowSelected get() = selection and 1 != 0
    val highSelected get() = selection and 2 != 0

    fun toState(scope: String): State = State.Builder().setStateMap(
        dynamicDataMapOf(
            STATE_SCOPE mapTo scope,
            STATE_SELECTION mapTo selection,
            STATE_PENDING_MODE mapTo pendingMode.orEmpty(),
            STATE_PENDING_AT mapTo pendingAt.toString(),
        ) + (
            pendingRange?.let { (low, high) ->
                dynamicDataMapOf(STATE_LOW mapTo low, STATE_HIGH mapTo high)
            } ?: dynamicDataMapOf()
            ),
    ).build()

    companion object {
        fun fromState(state: State, scope: String, now: Long): ThermostatInteraction {
            val values = state.stateMap
            if (values[STATE_SCOPE] != scope) return ThermostatInteraction()
            val selection = (values[STATE_SELECTION] ?: 0) and 3
            val at = values[STATE_PENDING_AT]?.toLongOrNull() ?: 0L
            return if (at <= 0 || now < at || now - at >= PRESUMED_TIMEOUT.inWholeMilliseconds) {
                ThermostatInteraction(selection = selection)
            } else {
                ThermostatInteraction(
                    selection = selection,
                    pendingRange = validTemperatureRange(values[STATE_LOW], values[STATE_HIGH]),
                    pendingMode = values[STATE_PENDING_MODE]?.takeIf { it.isNotEmpty() },
                    pendingAt = at,
                )
            }
        }
    }
}

@AndroidEntryPoint
class ThermostatTile : TileService() {

    companion object {
        private const val TAG = "ThermostatTile"
        const val DEFAULT_REFRESH_INTERVAL = 600L
        const val TAP_ACTION_UP = "Up"
        const val TAP_ACTION_DOWN = "Down"
        const val TAP_ACTION_TOGGLE = "Toggle"
    }

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    @Inject
    lateinit var serverManager: ServerManager

    @Inject
    lateinit var wearPrefsRepository: WearPrefsRepository

    @Inject
    lateinit var thermostatTileDao: ThermostatTileDao

    @Inject
    lateinit var entitiesForDisplayManager: EntitiesForDisplayManager

    @Inject
    lateinit var clock: Clock

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<Tile> =
        serviceScope.future {
            val tileId = requestParams.tileId
            val tileConfig = thermostatTileDao.get(tileId)

            if (requestParams.currentState.lastClickableId.isNotEmpty()) {
                if (wearPrefsRepository.getWearHapticFeedback()) hapticClick(applicationContext)
            }

            val freshness = when {
                (tileConfig?.refreshInterval != null && tileConfig.refreshInterval!! <= 1) -> 0
                tileConfig?.refreshInterval != null -> tileConfig.refreshInterval!!
                else -> DEFAULT_REFRESH_INTERVAL
            }

            val tile = Tile.Builder()
                .setResourcesVersion("$TAG$tileId.${System.currentTimeMillis()}")
                .setFreshnessIntervalMillis(TimeUnit.SECONDS.toMillis(freshness))

            if (!serverManager.isRegistered()) {
                tile.setTileTimeline(
                    loggedOutTimeline(
                        this@ThermostatTile,
                        requestParams,
                        commonR.string.thermostat,
                        commonR.string.thermostat_tile_log_in,
                    ),
                ).build()
            } else {
                if (tileConfig?.entityId.isNullOrBlank()) {
                    tile.setTileTimeline(
                        getNotConfiguredTimeline(
                            this@ThermostatTile,
                            requestParams,
                            commonR.string.thermostat_tile_no_entity_yet,
                            HomeActivity.Companion.LaunchMode.ThermostatTile,
                        ),
                    ).build()
                } else {
                    try {
                        val serverId = checkNotNull(serverManager.getServer()).id
                        val entity = tileConfig.entityId?.let {
                            entitiesForDisplayManager.snapshot(
                                serverId,
                                EntityFilter(entityIds = setOf(it)),
                            )
                                .awaitLoadedOrNull()
                                ?.entity(it)
                        }
                        checkNotNull(entity)
                        val climateControls = checkNotNull(entity.climateControls)

                        val lastId = requestParams.currentState.lastClickableId

                        // A toggle isn't reported by the server right away, so keep showing what the user asked for
                        val serverOn = entity.rawState != "off"
                        val now = clock.now().toEpochMilliseconds()
                        val presumedAge = now - (tileConfig.presumedPowerAt ?: 0L)
                        // An unavailable entity must show as such, so it never keeps a presumed state
                        val pendingOn = tileConfig.presumedPowerOn?.takeIf {
                            entity.rawState != "unavailable" &&
                                it != serverOn &&
                                presumedAge < PRESUMED_TIMEOUT.inWholeMilliseconds
                        }
                        // Scope transient range and mode state to the actual server, entity and mode.
                        val interactionScope = "$serverId:${entity.entityId}:${entity.rawState}"
                        val matchesScope = requestParams.currentState.stateMap[STATE_SCOPE] == interactionScope
                        var interaction = ThermostatInteraction.fromState(
                            requestParams.currentState,
                            interactionScope,
                            now,
                        )
                        val reportedRange = if (entity.rawState == "heat_cool" &&
                            climateControls.supportsTargetTemperatureRange
                        ) {
                            validTemperatureRange(
                                climateControls.targetTemperatureLow,
                                climateControls.targetTemperatureHigh,
                            )
                        } else {
                            null
                        }
                        if (interaction.pendingRange != null &&
                            (reportedRange == null || interaction.pendingRange == reportedRange)
                        ) {
                            interaction = interaction.copy(pendingRange = null)
                        }
                        var targetRange = reportedRange?.let { interaction.pendingRange ?: it }
                        val rangeInteractionEnabled =
                            matchesScope && interaction.pendingMode == null && pendingOn == null
                        if (targetRange != null && rangeInteractionEnabled) {
                            interaction = when (lastId) {
                                TAP_ACTION_SELECT_LOW -> interaction.copy(selection = interaction.selection xor 1)
                                TAP_ACTION_SELECT_HIGH -> interaction.copy(selection = interaction.selection xor 2)
                                else -> interaction
                            }
                        }
                        // A target set by a previous tap is only kept for quick repeated changes
                        val pendingTargetTemp = tileConfig.targetTemperature?.takeIf {
                            now - (tileConfig.targetTemperatureAt ?: 0L) < PRESUMED_TIMEOUT.inWholeMilliseconds
                        }
                        var updatedConfig = tileConfig.copy(
                            targetTemperature = pendingTargetTemp,
                            targetTemperatureAt = tileConfig.targetTemperatureAt.takeIf { pendingTargetTemp != null },
                            presumedPowerOn = pendingOn,
                            presumedPowerAt = tileConfig.presumedPowerAt.takeIf { pendingOn != null },
                        )

                        var targetTemp = pendingTargetTemp ?: climateControls.targetTemperature

                        // The unit attribute is optional, only ask the server config when the entity has none
                        val temperatureUnit = climateControls.temperatureUnit
                            ?: run {
                                val config = serverManager.webSocketRepository(serverId).getConfig()
                                config?.unitSystem?.getValue("temperature")?.toString().orEmpty()
                            }

                        val stepSize = climateControls.targetTemperatureStep
                            ?: if (temperatureUnit == "°F") 1.0f else 0.5f
                        val rangeAdjustmentRequested =
                            lastId == TAP_ACTION_RANGE_UP || lastId == TAP_ACTION_RANGE_DOWN
                        val singleAdjustmentRequested = lastId == TAP_ACTION_UP || lastId == TAP_ACTION_DOWN
                        val singleAdjustmentEnabled = interaction.pendingMode == null && singleAdjustmentRequested
                        if (targetRange != null && rangeInteractionEnabled && rangeAdjustmentRequested) {
                            val minTemperature = climateControls.minTemperature ?: Float.NEGATIVE_INFINITY
                            val maxTemperature = climateControls.maxTemperature ?: Float.POSITIVE_INFINITY
                            val nextRange = adjustTemperatureRange(
                                targetRange,
                                if (lastId == TAP_ACTION_RANGE_UP) stepSize else -stepSize,
                                minTemperature..maxTemperature,
                                interaction.lowSelected,
                                interaction.highSelected,
                            )
                            if (nextRange != targetRange) {
                                serverManager.integrationRepository(serverId).callAction(
                                    entity.domain,
                                    "set_temperature",
                                    mapOf(
                                        "entity_id" to entity.entityId,
                                        "target_temp_low" to nextRange.first,
                                        "target_temp_high" to nextRange.second,
                                    ),
                                )
                                interaction = interaction.copy(pendingRange = nextRange, pendingAt = now)
                                targetRange = nextRange
                            }
                        } else if (targetRange == null && targetTemp != null && singleAdjustmentEnabled) {
                            val updatedTargetTemp = targetTemp + if (lastId == TAP_ACTION_UP) +stepSize else -stepSize

                            serverManager.integrationRepository(serverId).callAction(
                                entity.domain,
                                "set_temperature",
                                hashMapOf(
                                    "entity_id" to entity.entityId,
                                    "temperature" to updatedTargetTemp,
                                ),
                            )
                            updatedConfig = updatedConfig.copy(
                                targetTemperature = updatedTargetTemp,
                                targetTemperatureAt = now,
                            )
                            targetTemp = updatedTargetTemp
                        }

                        var shownOn = pendingOn ?: serverOn
                        if (lastId == TAP_ACTION_TOGGLE &&
                            entity.rawState != "unavailable" &&
                            interaction.pendingMode == null
                        ) {
                            // Toggle what is shown, as the server may still report the previous state
                            serverManager.integrationRepository(serverId).callAction(
                                entity.domain,
                                if (shownOn) "turn_off" else "turn_on",
                                hashMapOf("entity_id" to entity.entityId),
                            )
                            shownOn = !shownOn
                            interaction = ThermostatInteraction()
                            targetRange = reportedRange
                            updatedConfig = updatedConfig.copy(
                                presumedPowerOn = shownOn.takeIf { it != serverOn },
                                presumedPowerAt = now.takeIf { shownOn != serverOn },
                            )
                        }
                        val mode = requestedHvacMode(lastId, entity.rawState, climateControls.hvacModes)
                        val modeRequestEnabled = matchesScope && pendingOn == null && interaction.pendingMode == null
                        if (mode != null && modeRequestEnabled) {
                            serverManager.integrationRepository(serverId).callAction(
                                entity.domain,
                                "set_hvac_mode",
                                hashMapOf("entity_id" to entity.entityId, "hvac_mode" to mode),
                            )
                            // Do not carry a pending temperature or power change into a different mode.
                            updatedConfig = updatedConfig.copy(
                                targetTemperature = null,
                                targetTemperatureAt = null,
                                presumedPowerOn = null,
                                presumedPowerAt = null,
                            )
                            targetTemp = climateControls.targetTemperature
                            targetRange = reportedRange
                            interaction =
                                ThermostatInteraction(
                                    pendingMode = mode.takeIf {
                                        it != entity.rawState
                                    },
                                    pendingAt = now,
                                )
                            shownOn = serverOn
                        }
                        thermostatTileDao.add(updatedConfig)

                        val shownEntity = if (shownOn == serverOn) entity else presumedEntity(entity, shownOn)

                        val deviceConfiguration = requestParams.deviceConfiguration
                        val name = shownEntity.name.takeIf {
                            shouldShowThermostatName(
                                tileConfig.showEntityName,
                                deviceConfiguration.screenWidthDp,
                                deviceConfiguration.screenHeightDp,
                            )
                        }

                        val modeChangeEnabled =
                            pendingOn == null && shownOn == serverOn && interaction.pendingMode == null
                        val modeMenuEnabled =
                            matchesScope && modeChangeEnabled && entity.rawState !in listOf("unavailable", "unknown")
                        val modePage = lastId.takeIf {
                            modeMenuEnabled && it.startsWith(TAP_ACTION_MODE_PAGE_PREFIX)
                        }?.removePrefix(TAP_ACTION_MODE_PAGE_PREFIX)?.toIntOrNull()
                        val interactionState = interaction.toState(interactionScope)
                        tile.setState(interactionState).setTileTimeline(
                            thermostatTimeline(
                                this@ThermostatTile,
                                ThermostatTileContent(
                                    entity = shownEntity,
                                    entityName = name,
                                    targetTemperature = targetTemp,
                                    temperatureUnit = temperatureUnit,
                                    showPowerButton = tileConfig.showPowerButton == true,
                                    targetRange = targetRange,
                                    interaction = interaction,
                                    interactionState = interactionState,
                                    modePage = modePage,
                                    modeChangeEnabled = modeChangeEnabled,
                                ),
                            ),
                        ).build()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.e(e, "Unable to fetch entity ${tileConfig.entityId}")

                        tile.setTileTimeline(
                            primaryLayoutTimeline(
                                this@ThermostatTile,
                                requestParams,
                                null,
                                commonR.string.tile_fetch_entity_error,
                                commonR.string.refresh,
                                ActionBuilders.LoadAction.Builder().build(),
                            ),
                        ).build()
                    }
                }
            }
        }

    /** The [entity] as it is expected to look once it is turned [on] or off, until the server reports it. */
    private fun presumedEntity(entity: EntityDisplay, on: Boolean): EntityDisplay = EntityDisplayWithoutContext(
        entityId = entity.entityId,
        name = entity.name,
        icon = entity.icon,
        statelessIcon = entity.statelessIcon,
        rawState = if (on) PRESUMED_ON_STATE else "off",
        climateControls = entity.climateControls?.copy(hvacAction = if (on) "idle" else "off"),
    )

    override fun onTileResourcesRequest(requestParams: ResourcesRequest): ListenableFuture<Resources> =
        serviceScope.future {
            Resources.Builder()
                .setVersion(requestParams.version)
                .addIdToImageMapping(
                    RESOURCE_REFRESH,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_thermostat_refresh)
                                .build(),
                        ).build(),
                )
                .addIdToImageMapping(
                    RESOURCE_POWER,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_power)
                                .build(),
                        ).build(),
                )
                .addIdToImageMapping(
                    RESOURCE_HEAT,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_thermostat_flame_two_tone)
                                .build(),
                        ).build(),
                )
                .apply {
                    val size = (24f * requestParams.deviceConfiguration.screenDensity).roundToInt().coerceAtLeast(1)
                    val icons = mapOf(
                        RESOURCE_COOL to (Mdi.Snowflake to 0xFF38BDF8.toInt()),
                        RESOURCE_AUTO to (Mdi.Thermostat to 0xFFE5E7EB.toInt()),
                        RESOURCE_DRY to (Mdi.WaterPercent to 0xFF8BCBFF.toInt()),
                        RESOURCE_FAN to (Mdi.Fan to 0xFFB9D6C6.toInt()),
                    )
                    icons.forEach { (id, icon) ->
                        val bitmap = icon.first.toBitmap(size, icon.second)
                        val bytes = ByteArrayOutputStream().use { stream ->
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                            stream.toByteArray()
                        }
                        addIdToImageMapping(
                            id,
                            ResourceBuilders.ImageResource.Builder().setInlineResource(
                                ResourceBuilders.InlineImageResource.Builder()
                                    .setData(bytes)
                                    .setWidthPx(size)
                                    .setHeightPx(size)
                                    .setFormat(ResourceBuilders.IMAGE_FORMAT_UNDEFINED)
                                    .build(),
                            ).build(),
                        )
                    }
                }
                .build()
        }

    override fun onTileAddEvent(requestParams: EventBuilders.TileAddEvent) = runBlocking {
        withContext(Dispatchers.IO) {
            if (thermostatTileDao.get(requestParams.tileId) == null) {
                thermostatTileDao.add(ThermostatTile(id = requestParams.tileId))
            } // else already existing, don't overwrite existing tile data
        }
    }

    override fun onTileRemoveEvent(requestParams: EventBuilders.TileRemoveEvent) = runBlocking {
        withContext(Dispatchers.IO) {
            thermostatTileDao.delete(requestParams.tileId)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
}

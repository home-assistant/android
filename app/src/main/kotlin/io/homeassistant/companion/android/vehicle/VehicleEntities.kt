package io.homeassistant.companion.android.vehicle

import androidx.annotation.VisibleForTesting
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.util.vehicle.VEHICLE_DOMAINS
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flow

@VisibleForTesting
internal val VEHICLE_ENTITIES_RETRY_DELAY: Duration = 5.seconds

/**
 * Observes the entities of the server [serverId] available in the car, and never completes.
 *
 * When the entities cannot be retrieved or followed anymore, they are observed again after
 * [VEHICLE_ENTITIES_RETRY_DELAY]. Only the first attempt emits [EntityDisplayState.Loading] and
 * [EntityDisplayState.Error], so the last emitted state stays displayed until a retry succeeds.
 */
internal fun EntitiesForDisplayManager.observeVehicleEntities(serverId: Int): Flow<EntityDisplayState<EntityDisplay>> =
    flow {
        val vehicleEntities = observe(serverId, EntityFilter(domains = VEHICLE_DOMAINS))
        emitAll(vehicleEntities)
        while (true) {
            delay(VEHICLE_ENTITIES_RETRY_DELAY)
            emitAll(vehicleEntities.filterIsInstance<EntityDisplayState.Loaded<EntityDisplay>>())
        }
    }

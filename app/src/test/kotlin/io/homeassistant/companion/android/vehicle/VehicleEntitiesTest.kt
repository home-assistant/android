package io.homeassistant.companion.android.vehicle

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.util.vehicle.VEHICLE_DOMAINS
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

private const val SERVER_ID = 1

@OptIn(ExperimentalCoroutinesApi::class)
class VehicleEntitiesTest {

    private val entitiesForDisplayManager: EntitiesForDisplayManager = mockk()

    private var attemptCount = 0

    private val failedAttempt = flowOf(EntityDisplayState.Loading, EntityDisplayState.Error)

    @Test
    fun `Given entities cannot be retrieved when they are available again then emits them without loading again`() = runTest {
        val loadedEntities = loadedState("light.kitchen")
        mockAttempts(failedAttempt, failedAttempt, followedAttempt(loadedEntities))

        entitiesForDisplayManager.observeVehicleEntities(SERVER_ID).test {
            assertEquals(EntityDisplayState.Loading, awaitItem())
            assertEquals(EntityDisplayState.Error, awaitItem())
            assertEquals(loadedEntities, awaitItem())
            assertEquals((VEHICLE_ENTITIES_RETRY_DELAY * 2).inWholeMilliseconds, currentTime)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given entities not followed anymore when retrying fails then keeps last entities until a retry succeeds`() = runTest {
        val loadedEntities = loadedState("light.kitchen")
        val recoveredEntities = loadedState("light.kitchen", "switch.garage")
        mockAttempts(
            flowOf(EntityDisplayState.Loading, loadedEntities),
            failedAttempt,
            followedAttempt(recoveredEntities),
        )

        entitiesForDisplayManager.observeVehicleEntities(SERVER_ID).test {
            assertEquals(EntityDisplayState.Loading, awaitItem())
            assertEquals(loadedEntities, awaitItem())
            assertEquals(recoveredEntities, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given entities are followed when time passes then does not observe them again`() = runTest {
        mockAttempts(followedAttempt(loadedState("light.kitchen")))

        entitiesForDisplayManager.observeVehicleEntities(SERVER_ID).test {
            skipItems(2)
            advanceTimeBy(VEHICLE_ENTITIES_RETRY_DELAY * 10)
            expectNoEvents()
            assertEquals(1, attemptCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** Each collection of the observed flow runs the next of [attempts]. */
    private fun mockAttempts(vararg attempts: Flow<EntityDisplayState<EntityDisplayWithoutContext>>) {
        every {
            entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(domains = VEHICLE_DOMAINS))
        } returns flow { emitAll(attempts[attemptCount++]) }
    }

    private fun loadedState(vararg entityIds: String): EntityDisplayState.Loaded<EntityDisplayWithoutContext> = EntityDisplayState.Loaded(
        entityIds.map { id ->
            mockk<EntityDisplayWithoutContext> { every { entityId } returns id }
        },
    )

    /** An attempt that stays active after [loadedEntities], like when the state changes are followed. */
    private fun followedAttempt(
        loadedEntities: EntityDisplayState<EntityDisplayWithoutContext>,
    ): Flow<EntityDisplayState<EntityDisplayWithoutContext>> = flow {
        emit(EntityDisplayState.Loading)
        emit(loadedEntities)
        awaitCancellation()
    }
}

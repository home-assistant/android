package io.homeassistant.companion.android.controls

import android.content.Context
import android.service.controls.Control
import dagger.hilt.android.testing.HiltTestApplication
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Bookmark
import io.homeassistant.companion.android.common.data.integration.ControlsAuthRequiredSetting
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.CAMERA_DOMAIN
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.util.mockServer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.Flow
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

private const val SERVER_ID = 1
private const val SERVER_ID_2 = 2
private const val SWITCH_A = "switch.a"
private const val SWITCH_B = "switch.b"
private const val CAMERA_A = "camera.front_door"
private const val CAMERA_B = "camera.backyard"
private val CAMERA_FETCH_DELAY = 2.seconds

/**
 * Tests the controls published by [HaControlsProviderService] for the controls the system
 * subscribes to. The service is attached to a context without [android.app.Service.onCreate],
 * which would require Hilt injection, and its dependencies are set on its injected fields instead.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class HaControlsProviderServiceTest {

    private val serverManager: ServerManager = mockk()
    private val prefsRepository: PrefsRepository = mockk()
    private val entitiesForDisplayManager: EntitiesForDisplayManager = mockk()
    private val displayStates = MutableSharedFlow<EntityDisplayState<EntityDisplayWithContext>>()

    private val subscriber = RecordingSubscriber()

    @Test
    fun `Given snapshots when subscribed then only the controls that changed since the last one are sent`() = runTest {
        val service = createService()

        service.createPublisherFor(mutableListOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        displayStates.subscriptionCount.first { it > 0 }

        displayStates.emit(loaded(switchItem(SWITCH_A), switchItem(SWITCH_B)))
        advanceUntilIdle()
        assertEquals(listOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B"), subscriber.controlIds())

        // The same snapshot again sends nothing
        displayStates.emit(loaded(switchItem(SWITCH_A), switchItem(SWITCH_B)))
        advanceUntilIdle()
        assertEquals(2, subscriber.controls.size)

        // Only the switch that changed is sent again
        displayStates.emit(loaded(switchItem(SWITCH_A), switchItem(SWITCH_B, isActive = true)))
        advanceUntilIdle()
        assertEquals(listOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B", "$SERVER_ID.$SWITCH_B"), subscriber.controlIds())
    }

    @Test
    fun `Given entities that can no longer be followed when subscribed then their controls are failed`() = runTest {
        val service = createService()
        every { entitiesForDisplayManager.observeInContext(any(), any()) } returns
            flowOf(loaded(switchItem(SWITCH_A), switchItem(SWITCH_B)))

        service.createPublisherFor(mutableListOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        advanceUntilIdle()

        assertEquals(
            listOf(
                "$SERVER_ID.$SWITCH_A" to Control.STATUS_OK,
                "$SERVER_ID.$SWITCH_B" to Control.STATUS_OK,
                "$SERVER_ID.$SWITCH_A" to Control.STATUS_ERROR,
                "$SERVER_ID.$SWITCH_B" to Control.STATUS_ERROR,
            ),
            subscriber.controls.map { it.controlId to it.status },
        )
    }

    @Test
    fun `Given an error state when subscribed then the controls are failed once`() = runTest {
        val service = createService()
        every { entitiesForDisplayManager.observeInContext(any(), any()) } returns
            flowOf(EntityDisplayState.Error)

        service.createPublisherFor(mutableListOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        advanceUntilIdle()

        assertEquals(
            listOf("$SERVER_ID.$SWITCH_A" to Control.STATUS_ERROR, "$SERVER_ID.$SWITCH_B" to Control.STATUS_ERROR),
            subscriber.controls.map { it.controlId to it.status },
        )
    }

    @Test
    fun `Given an entity missing from the first snapshot when subscribed then its control is not found`() = runTest {
        val service = createService()

        service.createPublisherFor(mutableListOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        displayStates.subscriptionCount.first { it > 0 }

        displayStates.emit(loaded(switchItem(SWITCH_A)))
        advanceUntilIdle()

        assertEquals(
            listOf("$SERVER_ID.$SWITCH_B" to Control.STATUS_NOT_FOUND, "$SERVER_ID.$SWITCH_A" to Control.STATUS_OK),
            subscriber.controls.map { it.controlId to it.status },
        )
    }

    @Test
    fun `Given an entity leaving a snapshot when subscribed then its control is not found`() = runTest {
        val service = createService()

        service.createPublisherFor(mutableListOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        displayStates.subscriptionCount.first { it > 0 }
        displayStates.emit(loaded(switchItem(SWITCH_A), switchItem(SWITCH_B)))
        advanceUntilIdle()

        displayStates.emit(loaded(switchItem(SWITCH_A)))
        advanceUntilIdle()

        assertEquals(
            listOf(
                "$SERVER_ID.$SWITCH_A" to Control.STATUS_OK,
                "$SERVER_ID.$SWITCH_B" to Control.STATUS_OK,
                "$SERVER_ID.$SWITCH_B" to Control.STATUS_NOT_FOUND,
            ),
            subscriber.controls.map { it.controlId to it.status },
        )
    }

    @Test
    fun `Given a snapshot when the system cancels the subscription then the controls are not failed`() = runTest {
        val service = createService()

        service.createPublisherFor(mutableListOf("$SERVER_ID.$SWITCH_A")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        displayStates.subscriptionCount.first { it > 0 }
        displayStates.emit(loaded(switchItem(SWITCH_A)))
        advanceUntilIdle()

        subscriber.subscription.cancel()
        advanceUntilIdle()

        assertEquals(listOf("$SERVER_ID.$SWITCH_A" to Control.STATUS_OK), subscriber.controls.map { it.controlId to it.status })
    }

    @Test
    fun `Given control ids when subscribed then only their entities are observed`() = runTest {
        val service = createService()

        service.createPublisherFor(mutableListOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        advanceUntilIdle()

        verify(exactly = 1) { entitiesForDisplayManager.observeInContext(SERVER_ID, EntityFilter(entityIds = setOf(SWITCH_A, SWITCH_B))) }
    }

    @Test
    fun `Given slow cameras ahead of switches when a snapshot arrives then switches are emitted before cameras finish`() = runTest {
        val cameraGate = CompletableDeferred<Unit>()
        val service = createService(
            controlsByDomain = mapOf(
                CAMERA_DOMAIN to suspendingControl { cameraGate.await() },
                "switch" to DefaultSwitchControl,
                "ha_failed" to HaFailedControl,
            ),
        )

        service.createPublisherFor(
            mutableListOf("$SERVER_ID.$CAMERA_A", "$SERVER_ID.$CAMERA_B", "$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B"),
        ).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        displayStates.subscriptionCount.first { it > 0 }

        val emitJob = launch {
            displayStates.emit(
                loaded(cameraItem(CAMERA_A), cameraItem(CAMERA_B), switchItem(SWITCH_A), switchItem(SWITCH_B)),
            )
        }
        runCurrent()

        assertEquals(
            setOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B"),
            subscriber.controlIds().toSet(),
        )

        cameraGate.complete(Unit)
        advanceUntilIdle()
        emitJob.join()

        assertEquals(
            setOf("$SERVER_ID.$CAMERA_A", "$SERVER_ID.$CAMERA_B", "$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B"),
            subscriber.controlIds().toSet(),
        )
    }

    @Test
    fun `Given multiple slow cameras when a snapshot arrives then their controls are created concurrently`() = runTest {
        val service = createService(
            controlsByDomain = mapOf(
                CAMERA_DOMAIN to suspendingControl { delay(CAMERA_FETCH_DELAY) },
                "ha_failed" to HaFailedControl,
            ),
        )

        service.createPublisherFor(mutableListOf("$SERVER_ID.$CAMERA_A", "$SERVER_ID.$CAMERA_B")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        displayStates.subscriptionCount.first { it > 0 }

        val startTime = currentTime
        val emitJob = launch {
            displayStates.emit(loaded(cameraItem(CAMERA_A), cameraItem(CAMERA_B)))
        }
        advanceUntilIdle()
        emitJob.join()

        assertEquals(
            setOf("$SERVER_ID.$CAMERA_A", "$SERVER_ID.$CAMERA_B"),
            subscriber.controlIds().toSet(),
        )
        assertEquals(CAMERA_FETCH_DELAY.inWholeMilliseconds, currentTime - startTime)
    }

    @Test
    fun `Given an in-flight camera control creation when the subscription is cancelled then it is cancelled without emitting`() = runTest {
        val cameraStarted = CompletableDeferred<Unit>()
        val cameraCancelled = CompletableDeferred<Unit>()
        val cameraGate = CompletableDeferred<Unit>()
        val service = createService(
            controlsByDomain = mapOf(
                CAMERA_DOMAIN to suspendingControl {
                    cameraStarted.complete(Unit)
                    try {
                        cameraGate.await()
                    } catch (e: CancellationException) {
                        cameraCancelled.complete(Unit)
                        throw e
                    }
                },
                "switch" to DefaultSwitchControl,
                "ha_failed" to HaFailedControl,
            ),
        )

        service.createPublisherFor(mutableListOf("$SERVER_ID.$CAMERA_A", "$SERVER_ID.$SWITCH_A")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        displayStates.subscriptionCount.first { it > 0 }

        val emitJob = launch {
            displayStates.emit(loaded(cameraItem(CAMERA_A), switchItem(SWITCH_A)))
        }
        runCurrent()
        assertTrue(cameraStarted.isCompleted)
        assertEquals(listOf("$SERVER_ID.$SWITCH_A"), subscriber.controlIds())

        subscriber.subscription.cancel()
        advanceUntilIdle()
        emitJob.join()

        assertTrue(cameraCancelled.isCompleted)
        assertEquals(listOf("$SERVER_ID.$SWITCH_A"), subscriber.controlIds())
    }

    @Test
    fun `Given control creation that cancels subscription before returning when snapshot arrives then control is not emitted`() = runTest {
        val service = createService(
            controlsByDomain = mapOf(
                CAMERA_DOMAIN to suspendingControl { subscriber.subscription.cancel() },
                "ha_failed" to HaFailedControl,
            ),
        )

        service.createPublisherFor(mutableListOf("$SERVER_ID.$CAMERA_A")).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        displayStates.subscriptionCount.first { it > 0 }

        val emitJob = launch {
            displayStates.emit(loaded(cameraItem(CAMERA_A)))
        }
        advanceUntilIdle()
        emitJob.join()

        assertEquals(emptyList<String>(), subscriber.controlIds())
    }

    @Test
    fun `Given missing server when subscriber cancels during first failed control then remaining failed controls are not emitted`() = runTest {
        val service = createService()
        coEvery { serverManager.getServer(SERVER_ID) } returns null
        val cancellingSubscriber = RecordingSubscriber(onNextCallback = { it.subscription.cancel() })

        service.createPublisherFor(mutableListOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID.$SWITCH_B"))
            .subscribe(cancellingSubscriber)
        cancellingSubscriber.subscription.request(Long.MAX_VALUE)
        advanceUntilIdle()

        assertEquals(
            listOf("$SERVER_ID.$SWITCH_A" to Control.STATUS_ERROR),
            cancellingSubscriber.controls.map { it.controlId to it.status },
        )
    }

    @Test
    fun `Given more cameras than concurrency limit when snapshot arrives then camera creation is bounded and non-camera controls are not delayed`() = runTest {
        val totalCameras = MAX_CONCURRENT_CAMERA_CONTROLS + 2
        val cameraEntityIds = (1..totalCameras).map { "camera.cam_$it" }
        val cameraGates = cameraEntityIds.associateWith { CompletableDeferred<Unit>() }
        val inFlightCameras = AtomicInteger(0)
        val maxInFlightCameras = AtomicInteger(0)
        val startedCameras = mutableListOf<String>()

        val service = createService(
            controlsByDomain = mapOf(
                CAMERA_DOMAIN to suspendingControl { item ->
                    startedCameras += item.entityId
                    val active = inFlightCameras.incrementAndGet()
                    maxInFlightCameras.accumulateAndGet(active, ::maxOf)
                    try {
                        cameraGates.getValue(item.entityId).await()
                    } finally {
                        inFlightCameras.decrementAndGet()
                    }
                },
                "switch" to DefaultSwitchControl,
                "ha_failed" to HaFailedControl,
            ),
        )

        val controlIds = (cameraEntityIds + SWITCH_A).map { "$SERVER_ID.$it" }.toMutableList()
        service.createPublisherFor(controlIds).subscribe(subscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        displayStates.subscriptionCount.first { it > 0 }

        val emitJob = launch {
            displayStates.emit(
                EntityDisplayState.Loaded(cameraEntityIds.map(::cameraItem) + switchItem(SWITCH_A)),
            )
        }
        runCurrent()

        assertEquals(listOf("$SERVER_ID.$SWITCH_A"), subscriber.controlIds())
        assertEquals(MAX_CONCURRENT_CAMERA_CONTROLS, inFlightCameras.get())
        assertEquals(MAX_CONCURRENT_CAMERA_CONTROLS, maxInFlightCameras.get())

        // Release the first batch so the remaining queued cameras acquire permits
        startedCameras.toList().forEach { cameraGates.getValue(it).complete(Unit) }
        runCurrent()

        assertEquals(totalCameras - MAX_CONCURRENT_CAMERA_CONTROLS, inFlightCameras.get())
        assertEquals(MAX_CONCURRENT_CAMERA_CONTROLS, maxInFlightCameras.get())

        cameraGates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()
        emitJob.join()

        assertEquals(MAX_CONCURRENT_CAMERA_CONTROLS, maxInFlightCameras.get())
        assertEquals(controlIds.toSet(), subscriber.controlIds().toSet())
    }

    @Test
    fun `Given two subscriptions for same server when snapshots publish concurrently then camera concurrency limit is shared`() = runTest {
        val perSubscriptionCameras = MAX_CONCURRENT_CAMERA_CONTROLS - 1
        val firstEntityIds = (1..perSubscriptionCameras).map { "camera.shared_a_$it" }
        val secondEntityIds = (1..perSubscriptionCameras).map { "camera.shared_b_$it" }
        val cameraGates = (firstEntityIds + secondEntityIds).associateWith { CompletableDeferred<Unit>() }
        val inFlightCameras = AtomicInteger(0)
        val maxInFlightCameras = AtomicInteger(0)
        val firstStates = MutableSharedFlow<EntityDisplayState<EntityDisplayWithContext>>()
        val secondStates = MutableSharedFlow<EntityDisplayState<EntityDisplayWithContext>>()

        val service = createService(
            controlsByDomain = mapOf(
                CAMERA_DOMAIN to suspendingControl { item ->
                    val active = inFlightCameras.incrementAndGet()
                    maxInFlightCameras.accumulateAndGet(active, ::maxOf)
                    try {
                        cameraGates.getValue(item.entityId).await()
                    } finally {
                        inFlightCameras.decrementAndGet()
                    }
                },
                "ha_failed" to HaFailedControl,
            ),
        )
        every {
            entitiesForDisplayManager.observeInContext(SERVER_ID, EntityFilter(entityIds = firstEntityIds.toSet()))
        } returns firstStates
        every {
            entitiesForDisplayManager.observeInContext(SERVER_ID, EntityFilter(entityIds = secondEntityIds.toSet()))
        } returns secondStates

        val firstBatch = firstEntityIds.map { "$SERVER_ID.$it" }.toMutableList()
        val secondBatch = secondEntityIds.map { "$SERVER_ID.$it" }.toMutableList()
        val secondSubscriber = RecordingSubscriber()
        service.createPublisherFor(firstBatch).subscribe(subscriber)
        service.createPublisherFor(secondBatch).subscribe(secondSubscriber)
        subscriber.subscription.request(Long.MAX_VALUE)
        secondSubscriber.subscription.request(Long.MAX_VALUE)
        firstStates.subscriptionCount.first { it > 0 }
        secondStates.subscriptionCount.first { it > 0 }

        val emitFirst = launch {
            firstStates.emit(EntityDisplayState.Loaded(firstEntityIds.map(::cameraItem)))
        }
        val emitSecond = launch {
            secondStates.emit(EntityDisplayState.Loaded(secondEntityIds.map(::cameraItem)))
        }
        runCurrent()

        assertEquals(MAX_CONCURRENT_CAMERA_CONTROLS, inFlightCameras.get())
        assertEquals(MAX_CONCURRENT_CAMERA_CONTROLS, maxInFlightCameras.get())

        cameraGates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()
        emitFirst.join()
        emitSecond.join()

        assertEquals(MAX_CONCURRENT_CAMERA_CONTROLS, maxInFlightCameras.get())
        assertEquals(firstBatch.toSet(), subscriber.controlIds().toSet())
        assertEquals(secondBatch.toSet(), secondSubscriber.controlIds().toSet())
    }

    @Test
    fun `Given two servers sharing a subscription when second emission arrives during active onNext then onNext calls do not overlap`() = runTest {
        val server1 = mockServer(url = null, name = "Home", serverId = SERVER_ID)
        val server2 = mockServer(url = null, name = "Cabin", serverId = SERVER_ID_2)
        val server1States = MutableSharedFlow<EntityDisplayState<EntityDisplayWithContext>>()
        val server2States = MutableSharedFlow<EntityDisplayState<EntityDisplayWithContext>>()
        val service = createService()
        coEvery { serverManager.servers() } returns listOf(server1, server2)
        coEvery { serverManager.getServer(SERVER_ID) } returns server1
        coEvery { serverManager.getServer(SERVER_ID_2) } returns server2
        coEvery { serverManager.connectionStateProvider(SERVER_ID_2) } returns mockk<ServerConnectionStateProvider> {
            every { urlFlow(any()) } returns flowOf(UrlState.HasUrl(null))
        }
        every { entitiesForDisplayManager.observeInContext(SERVER_ID, any()) } returns server1States
        every { entitiesForDisplayManager.observeInContext(SERVER_ID_2, any()) } returns server2States

        var activeInOnNext = 0
        var overlapDetected = false
        var secondDeferredDuringFirst = false
        val receivedIds = mutableListOf<String>()
        lateinit var subscription: Flow.Subscription

        val sharedSubscriber = object : Flow.Subscriber<Control> {
            override fun onSubscribe(s: Flow.Subscription) {
                subscription = s
            }

            override fun onNext(item: Control) {
                activeInOnNext++
                if (activeInOnNext > 1) {
                    overlapDetected = true
                }
                try {
                    receivedIds += item.controlId
                    if (receivedIds.size == 1) {
                        // Queue server 2's snapshot and drain scheduled work while this onNext is still active:
                        // with the emitter mutex held, server 2 must suspend instead of re-entering onNext.
                        launch { server2States.emit(loaded(switchItem(SWITCH_B))) }
                        testScheduler.runCurrent()
                        secondDeferredDuringFirst = receivedIds.size == 1 && !overlapDetected
                    }
                } finally {
                    activeInOnNext--
                }
            }

            override fun onError(throwable: Throwable) = throw throwable

            override fun onComplete() = Unit
        }

        val expectedControlIds = setOf("$SERVER_ID.$SWITCH_A", "$SERVER_ID_2.$SWITCH_B")
        service.createPublisherFor(expectedControlIds.toMutableList()).subscribe(sharedSubscriber)
        subscription.request(Long.MAX_VALUE)
        server1States.subscriptionCount.first { it > 0 }
        server2States.subscriptionCount.first { it > 0 }

        val emit1 = launch { server1States.emit(loaded(switchItem(SWITCH_A))) }
        advanceUntilIdle()
        emit1.join()
        subscription.cancel()

        assertTrue(secondDeferredDuringFirst)
        assertFalse(overlapDetected)
        assertEquals(expectedControlIds, receivedIds.toSet())
    }

    private fun TestScope.createService(
        controlsByDomain: Map<String, HaControl>? = null,
        dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
    ): HaControlsProviderService {
        val server = mockServer(url = null, name = "Home", serverId = SERVER_ID)
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server)
        coEvery { serverManager.getServer(SERVER_ID) } returns server
        coEvery { serverManager.connectionStateProvider(SERVER_ID) } returns mockk<ServerConnectionStateProvider> {
            every { urlFlow(any()) } returns flowOf(UrlState.HasUrl(null))
        }
        coEvery { prefsRepository.getControlsEnableStructure() } returns false
        coEvery { prefsRepository.getControlsAuthRequired() } returns ControlsAuthRequiredSetting.NONE
        every { entitiesForDisplayManager.observeInContext(any(), any()) } returns displayStates

        val instance = if (controlsByDomain != null) {
            HaControlsProviderService(dispatcher, controlsByDomain)
        } else {
            HaControlsProviderService(dispatcher)
        }
        return ServiceController.of(instance, null).get().apply {
            serverManager = this@HaControlsProviderServiceTest.serverManager
            prefsRepository = this@HaControlsProviderServiceTest.prefsRepository
            entitiesForDisplayManager = this@HaControlsProviderServiceTest.entitiesForDisplayManager
        }
    }

    private fun suspendingControl(onCreate: suspend (EntityDisplayWithContext) -> Unit): HaControl = object : HaControl by DefaultSwitchControl {
        override suspend fun createControl(context: Context, item: EntityDisplayWithContext, info: HaControlInfo): Control {
            onCreate(item)
            return DefaultSwitchControl.createControl(context, item, info)
        }
    }

    private fun cameraItem(entityId: String) = EntityDisplayWithContext(
        item = EntityDisplayWithoutContext(
            entityId = entityId,
            name = entityId,
            icon = Mdi.Bookmark,
        ),
    )

    private fun switchItem(entityId: String, isActive: Boolean = false) = EntityDisplayWithContext(
        item = EntityDisplayWithoutContext(
            entityId = entityId,
            name = entityId,
            icon = Mdi.Bookmark,
            isActive = isActive,
        ),
    )

    private fun loaded(vararg items: EntityDisplayWithContext) = EntityDisplayState.Loaded(items.toList())

    private class RecordingSubscriber(
        private val onNextCallback: ((RecordingSubscriber) -> Unit)? = null,
    ) : Flow.Subscriber<Control> {
        val controls = mutableListOf<Control>()
        lateinit var subscription: Flow.Subscription

        fun controlIds() = controls.map { it.controlId }

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
        }

        override fun onNext(item: Control) {
            controls += item
            onNextCallback?.invoke(this)
        }

        override fun onError(throwable: Throwable) = throw throwable

        override fun onComplete() = Unit
    }
}

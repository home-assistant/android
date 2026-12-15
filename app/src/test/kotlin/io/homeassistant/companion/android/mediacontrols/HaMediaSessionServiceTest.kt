package io.homeassistant.companion.android.mediacontrols

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.data.integration.MediaPlaybackState
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.mediacontrols.MediaControlsEntityConfig
import io.homeassistant.companion.android.common.data.mediacontrols.MediaControlsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.homeassistant.companion.android.util.loadedState
import io.homeassistant.companion.android.util.mediaDisplayItem
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/** Module-level counter for unique MediaSession IDs across tests within the same JVM process. */
private val sessionCounter = AtomicInteger(0)

/**
 * Tests for [HaMediaSessionService] session reconciliation and lifecycle behavior.
 *
 * Session management is driven through [MediaControlsRepository.observeEntities] flow
 * emissions via [HaMediaSessionService.startObservingEntities], rather than through [onCreate],
 * which is intentionally not called in tests: [onCreate] triggers Hilt's field injection, which
 * requires a fully-initialized Hilt application component that is not available in this test setup.
 * Instead, dependencies are injected manually into the service's [Inject]-annotated fields after
 * construction, and observation is started via [HaMediaSessionService.startObservingEntities].
 *
 * The service is created via [ServiceController.of] (using [get] rather than [create]) so that
 * the service is properly attached to an Android context without triggering [onCreate]. The
 * [observationScope] (backed by [UnconfinedTestDispatcher]) is passed directly to the
 * [HaMediaSessionService] constructor before observation starts, so that flow collection and
 * session coroutines run eagerly and synchronously on the test dispatcher.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTime::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class HaMediaSessionServiceTest {

    private val mediaControlsRepository: MediaControlsRepository = mockk(relaxed = true)
    private val entitiesForDisplayManager: EntitiesForDisplayManager = mockk(relaxed = true)
    private val serverManager: ServerManager = mockk(relaxed = true)
    private val haMediaSessionFactory: HaMediaSession.Factory = mockk()
    private val fakeClock = FakeClock()

    private lateinit var configuredEntitiesFlow: MutableSharedFlow<List<MediaControlsEntityConfig>>

    // A non-completing SharedFlow: the observation suspends indefinitely by default so that
    // HaMediaSession.observe() doesn't exit normally, keeping the session alive in getSessions().
    // MediaSession.release() auto-removes the session from getSessions(), so we need it alive.
    private val entityStateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 0)

    private val createdSessions = mutableListOf<HaMediaSession>()

    private lateinit var observationScope: CoroutineScope
    private lateinit var service: HaMediaSessionService

    @Before
    fun setUp() {
        configuredEntitiesFlow = MutableSharedFlow(replay = 1)
        observationScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())

        every { mediaControlsRepository.observeEntities() } returns configuredEntitiesFlow
        every { entitiesForDisplayManager.observe(any(), any()) } returns entityStateFlow

        every { haMediaSessionFactory.create(any()) } answers {
            HaMediaSession(
                context = ApplicationProvider.getApplicationContext(),
                config = firstArg(),
                entitiesForDisplayManager = entitiesForDisplayManager,
                serverManager = serverManager,
                clock = fakeClock,
            ).also { createdSessions += it }
        }

        service = createService(observationScope)
    }

    private fun createService(scope: CoroutineScope): HaMediaSessionService = ServiceController.of(HaMediaSessionService(scope), null).get().also {
        it.mediaControlsRepository = mediaControlsRepository
        it.haMediaSessionFactory = haMediaSessionFactory
    }

    @After
    fun tearDown() {
        observationScope.cancel()
        idleMainLooper()
    }

    private fun startObserving() {
        service.startObservingEntities()
    }

    /**
     * Drains the Robolectric main looper so that tasks posted via [withContext(Dispatchers.Main)]
     * from within [HaMediaSession] (e.g. [HaRemoteMediaPlayer.updateState] dispatched by
     * [HaMediaSession.startObservingState]) take effect before assertions.
     */
    private fun idleMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Runs the main looper one task at a time, stopping as soon as [condition] is met. */
    private fun runMainLooperUntil(condition: () -> Boolean) {
        val mainLooper = shadowOf(Looper.getMainLooper())
        while (!condition()) {
            check(!mainLooper.isIdle) { "The main looper is idle but the condition is not met" }
            mainLooper.runOneTask()
        }
    }

    /** Starts a new service while the main looper still holds the pending work of the destroyed one. */
    private fun assertRestartedServiceAddsSessions(vararg configs: MediaControlsEntityConfig) {
        val restartedScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        try {
            val restartedService = createService(restartedScope)
            restartedService.startObservingEntities()
            idleMainLooper()

            assertEquals(configs.map { it.id }.toSet(), restartedService.sessions.map { it.id }.toSet())
        } finally {
            restartedScope.cancel()
            idleMainLooper()
        }
    }

    private fun uniqueConfig(): MediaControlsEntityConfig {
        val id = sessionCounter.incrementAndGet()
        return MediaControlsEntityConfig(serverId = 1, entityId = "media_player.test_$id")
    }

    private fun createPlayingState(entityId: String) = mediaDisplayItem(
        entityId = entityId,
        playbackState = MediaPlaybackState.Playing,
        title = "Test Track",
        artist = null,
        albumName = null,
        mediaDuration = null,
        mediaPosition = null,
        supportsSeek = false,
        supportsPreviousTrack = false,
        supportsNextTrack = false,
    )

    // -- Reconciliation via flow emissions --

    @Test
    fun `Given new entity in config when flow emits then session is added`() {
        val config = uniqueConfig()
        configuredEntitiesFlow.tryEmit(listOf(config))
        startObserving()
        idleMainLooper()

        assertEquals(1, service.sessions.size)
        assertTrue(service.sessions.any { it.id == "1:${config.entityId}" })
    }

    @Test
    fun `Given two entities in config when flow emits then sessions are added for each`() {
        val configA = uniqueConfig()
        val configB = uniqueConfig()
        configuredEntitiesFlow.tryEmit(listOf(configA, configB))
        startObserving()
        idleMainLooper()

        assertEquals(2, service.sessions.size)
        assertTrue(service.sessions.any { it.id == "1:${configA.entityId}" })
        assertTrue(service.sessions.any { it.id == "1:${configB.entityId}" })
    }

    @Test
    fun `Given active session when entity removed from config then session is removed`() {
        val configA = uniqueConfig()
        val configB = uniqueConfig()
        configuredEntitiesFlow.tryEmit(listOf(configA, configB))
        startObserving()
        idleMainLooper()

        configuredEntitiesFlow.tryEmit(listOf(configB))
        idleMainLooper()

        assertEquals(1, service.sessions.size)
        assertTrue(service.sessions.any { it.id == "1:${configB.entityId}" })
    }

    @Test
    fun `Given existing session when entity remains in config then session is not recreated`() {
        val config = uniqueConfig()
        configuredEntitiesFlow.tryEmit(listOf(config))
        startObserving()
        idleMainLooper()
        val sessionBefore = service.sessions.first()

        configuredEntitiesFlow.tryEmit(listOf(config))
        idleMainLooper()

        assertEquals(1, service.sessions.size)
        assertSame(sessionBefore, service.sessions.first())
    }

    @Test
    fun `Given empty config when flow emits then service stops itself`() {
        configuredEntitiesFlow.tryEmit(emptyList())
        startObserving()
        idleMainLooper()

        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `Given a session just built when its entity is removed from config then the other entities are still reconciled`() {
        val configA = uniqueConfig()
        val configB = uniqueConfig()
        configuredEntitiesFlow.tryEmit(listOf(configA))
        startObserving()
        // Queues the removal before the session is built, so it runs right after the build
        runMainLooperUntil { createdSessions.isNotEmpty() }
        configuredEntitiesFlow.tryEmit(listOf(configB))
        idleMainLooper()

        assertEquals(listOf(configB.id), service.sessions.map { it.id })
    }

    // -- onTaskRemoved --

    @Test
    fun `Given no active sessions when onTaskRemoved then service stops`() {
        service.onTaskRemoved(rootIntent = null)

        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `Given active session not playing when onTaskRemoved then service stops`() {
        val config = uniqueConfig()
        // Session starts in idle state: playWhenReady=false, mediaItemCount=0
        configuredEntitiesFlow.tryEmit(listOf(config))
        startObserving()
        idleMainLooper()

        service.onTaskRemoved(rootIntent = null)

        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `Given active session playing when onTaskRemoved then service does not stop`() {
        val config = uniqueConfig()
        // Pre-load a Playing state with replay=1 so the session's startObservingState() receives
        // it immediately when it subscribes, before idleMainLooper flushes player.updateState().
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createPlayingState(config.entityId)))
        every { entitiesForDisplayManager.observe(any(), any()) } returns stateFlow

        configuredEntitiesFlow.tryEmit(listOf(config))
        startObserving()
        idleMainLooper()

        service.onTaskRemoved(rootIntent = null)

        assertFalse(Shadows.shadowOf(service).isStoppedBySelf)
    }

    // -- onDestroy --

    @Test
    fun `Given active sessions when onDestroy then all sessions are released and map is cleared`() {
        val config = uniqueConfig()
        configuredEntitiesFlow.tryEmit(listOf(config))
        startObserving()
        idleMainLooper()
        assertEquals(1, service.sessions.size)

        // onDestroy() calls removeSession() explicitly for each active session before cancelling
        // the observation jobs, so getSessions() is empty immediately after the call.
        service.onDestroy()
        idleMainLooper()

        assertTrue(service.sessions.isEmpty())
    }

    @Test
    fun `Given a session just built when onDestroy then a restarted service can add it`() {
        val config = uniqueConfig()
        configuredEntitiesFlow.tryEmit(listOf(config))
        startObserving()
        runMainLooperUntil { createdSessions.firstOrNull()?.mediaSession != null }

        service.onDestroy()

        assertRestartedServiceAddsSessions(config)
    }

    @Test
    fun `Given an active session when onDestroy then a service restarted before its coroutines end can add it`() {
        val config = uniqueConfig()
        configuredEntitiesFlow.tryEmit(listOf(config))
        // Unlike the unconfined dispatcher, the coroutines only progress when the scheduler runs
        val scheduler = TestCoroutineScheduler()
        val destroyedService = createService(CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler)))
        destroyedService.startObservingEntities()
        while (destroyedService.sessions.isEmpty()) {
            scheduler.advanceUntilIdle()
            idleMainLooper()
        }

        destroyedService.onDestroy()

        assertRestartedServiceAddsSessions(config)
        scheduler.advanceUntilIdle()
    }

    @Test
    fun `Given entities being removed from config when onDestroy then a restarted service can add them`() {
        val configA = uniqueConfig()
        val configB = uniqueConfig()
        configuredEntitiesFlow.tryEmit(listOf(configA, configB))
        val scheduler = TestCoroutineScheduler()
        val destroyedService = createService(CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler)))
        destroyedService.startObservingEntities()
        while (destroyedService.sessions.size < 2) {
            scheduler.advanceUntilIdle()
            idleMainLooper()
        }
        configuredEntitiesFlow.tryEmit(listOf(uniqueConfig()))
        scheduler.advanceUntilIdle()
        // The coroutines of the removed sessions can't end, since the scheduler doesn't run anymore
        runMainLooperUntil { destroyedService.sessions.size < 2 }

        destroyedService.onDestroy()

        configuredEntitiesFlow.tryEmit(listOf(configA, configB))
        assertRestartedServiceAddsSessions(configA, configB)
        scheduler.advanceUntilIdle()
    }
}

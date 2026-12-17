package io.homeassistant.companion.android.mediacontrols

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.MEDIA_PLAYER_DOMAIN
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.integration.MediaPlaybackState
import io.homeassistant.companion.android.common.data.integration.MediaRepeatMode
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.mediacontrols.MediaControlsEntityConfig
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.homeassistant.companion.android.util.loadedState
import io.homeassistant.companion.android.util.mediaDisplayItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.assertNotNull
import org.junit.jupiter.api.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val SERVER_ID = 1

/** Counter used to generate unique MediaSession IDs across tests within the same JVM process. */
private val sessionCounter = AtomicInteger(0)

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class HaMediaSessionTest {

    private lateinit var testScope: CoroutineScope
    private lateinit var entitiesForDisplayManager: EntitiesForDisplayManager
    private lateinit var serverManager: ServerManager
    private lateinit var integrationRepository: IntegrationRepository
    private lateinit var config: MediaControlsEntityConfig
    private val fakeClock = FakeClock()

    @After
    fun tearDown() {
        // Cancel all test coroutines and drain the main looper so that the observe() finally
        // block's withContext(NonCancellable + Dispatchers.Main) call completes and
        // session.release() runs. Without this, MediaSession IDs linger in Media3's global
        // registry and cause "Session ID must be unique" failures in subsequent test classes.
        testScope.cancel()
        idleMainLooper()
    }

    @Before
    fun setUp() {
        @OptIn(ExperimentalCoroutinesApi::class)
        testScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        entitiesForDisplayManager = mockk()
        serverManager = mockk()
        integrationRepository = mockk(relaxed = true)

        val uniqueEntityId = "media_player.test_${sessionCounter.incrementAndGet()}"
        config = MediaControlsEntityConfig(serverId = SERVER_ID, entityId = uniqueEntityId)

        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns flowOf()
        coEvery { serverManager.integrationRepository(SERVER_ID) } returns integrationRepository
    }

    private fun createState(
        playbackState: MediaPlaybackState = MediaPlaybackState.Playing,
        title: String? = "Test Title",
        entityPictureUrl: String? = null,
    ) = mediaDisplayItem(
        entityId = config.entityId,
        playbackState = playbackState,
        title = title,
        artist = null,
        albumName = null,
        entityPicturePath = entityPictureUrl,
        mediaDuration = 300.0.seconds,
        mediaPosition = 60.0.seconds,
        supportsSeek = false,
        supportsPreviousTrack = false,
        supportsNextTrack = false,
    )

    private fun buildSession(): HaMediaSession = HaMediaSession(
        context = ApplicationProvider.getApplicationContext(),
        config = config,
        entitiesForDisplayManager = entitiesForDisplayManager,
        serverManager = serverManager,
        clock = fakeClock,
    )

    /**
     * Drains the Robolectric main looper so that `player.updateState` calls dispatched via
     * `withContext(Dispatchers.Main)` take effect before assertions.
     */
    private fun idleMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    // -- State observation tests --

    @Test
    fun `Given observeEntityState emits state then null when startObservingState then player retains initial state`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(playbackState = MediaPlaybackState.Playing)))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        val player = capturedSession?.player
        assertEquals(Player.STATE_READY, player?.playbackState)
        assertEquals(true, player?.playWhenReady)

        // Emitting null afterwards (simulating WebSocket-not-ready) should not clear state
        stateFlow.tryEmit(loadedState())
        idleMainLooper()

        assertEquals(Player.STATE_READY, player?.playbackState)
        assertEquals(true, player?.playWhenReady)

        job.cancel()
    }

    /**
     * Verifies that when `observeEntityState` emits a playing state, the player transitions
     * to STATE_READY with `playWhenReady = true`.
     *
     * Uses `replay=1` so the emission is cached and replayed to the collector on
     * [UnconfinedTestDispatcher] regardless of when it subscribes. The flow stays open.
     */
    @Test
    fun `Given observeEntityState emits playing state when startObservingState then player is ready and playing`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(playbackState = MediaPlaybackState.Playing)))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        val player = capturedSession?.player
        assertEquals(Player.STATE_READY, player?.playbackState)
        assertEquals(true, player?.playWhenReady)

        job.cancel()
    }

    @Test
    fun `Given observeEntityState emits paused state when startObservingState then player is ready and not playing`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(playbackState = MediaPlaybackState.Paused)))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        val player = capturedSession?.player
        assertEquals(Player.STATE_READY, player?.playbackState)
        assertEquals(false, player?.playWhenReady)

        job.cancel()
    }

    @Test
    fun `Given observeEntityState flow completes when startObservingState then session is torn down`() {
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns flowOf(
            loadedState(createState(playbackState = MediaPlaybackState.Playing)),
        )

        val session = buildSession()
        val job = testScope.launch {
            session.observe { }
        }
        idleMainLooper()

        // The flow completed, so observe() exited via its finally block — session is torn down.
        assertNull(session.buildNotification())
        assertFalse(job.isActive)
    }

    // -- Artwork caching tests --

    @Test
    fun `Given state with null artwork URL when startObservingState then player artwork is null`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(entityPictureUrl = null)))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        val player = capturedSession?.player
        assertNull(player?.mediaMetadata?.artworkData)

        job.cancel()
    }

    @Test
    fun `Given two consecutive states both with null artwork URL when startObservingState then title updates and artwork stays null`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(entityPictureUrl = null, title = "Track 1")))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        stateFlow.tryEmit(loadedState(createState(entityPictureUrl = null, title = "Track 2")))
        idleMainLooper()

        val player = capturedSession?.player
        assertNull(player?.mediaMetadata?.artworkData)
        assertEquals("Track 2", player?.mediaMetadata?.title?.toString())

        job.cancel()
    }

    @Test
    fun `Given an artwork URL that is not HTTP when the state updates then the session keeps updating without artwork`() {
        givenServerUrl("http://homeassistant.local:8123")
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(entityPictureUrl = "content://media/artwork/1", title = "Track 1")))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        stateFlow.tryEmit(loadedState(createState(entityPictureUrl = "content://media/artwork/2", title = "Track 2")))
        idleMainLooper()

        val player = capturedSession?.player
        assertNull(player?.mediaMetadata?.artworkData)
        assertEquals("Track 2", player?.mediaMetadata?.title?.toString())

        job.cancel()
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun `Given a relative artwork URL when the state updates then the artwork is loaded from the server`() {
        givenServerUrl("http://homeassistant.local:8123")
        val requestedUrl = CompletableDeferred<Any>()
        val imageLoader = mockk<ImageLoader> {
            coEvery { execute(any()) } answers {
                val request = firstArg<ImageRequest>()
                requestedUrl.complete(request.data)
                ErrorResult(image = null, request = request, throwable = IllegalStateException("No artwork"))
            }
        }
        SingletonImageLoader.setUnsafe(imageLoader)
        try {
            every {
                entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId)))
            } returns MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1).apply {
                tryEmit(loadedState(createState(entityPictureUrl = "/api/media_player_proxy/tv?token=abc&cache=1")))
            }

            val job = testScope.launch { buildSession().observe { } }
            idleMainLooper()

            assertEquals(
                "http://homeassistant.local:8123/api/media_player_proxy/tv?token=abc&cache=1",
                runBlocking { withTimeout(5.seconds) { requestedUrl.await() } },
            )

            job.cancel()
        } finally {
            SingletonImageLoader.reset()
        }
    }

    private fun givenServerUrl(url: String) {
        coEvery { serverManager.connectionStateProvider(SERVER_ID) } returns mockk {
            every { urlFlow(any()) } returns flowOf(UrlState.HasUrl(URL(url)))
        }
    }

    // -- callMediaAction tests --

    @Test
    fun `Given paused player when play requested then media_play action is called`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(playbackState = MediaPlaybackState.Paused)))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        capturedSession?.player?.play()
        shadowOf(Looper.getMainLooper()).idle()

        val capturedDomain = slot<String>()
        val capturedAction = slot<String>()
        coVerify {
            integrationRepository.callAction(
                domain = capture(capturedDomain),
                action = capture(capturedAction),
                actionData = any(),
            )
        }
        assertEquals(MEDIA_PLAYER_DOMAIN, capturedDomain.captured)
        assertEquals("media_play", capturedAction.captured)

        job.cancel()
    }

    @Test
    fun `Given playing player when pause requested then media_pause action is called`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(playbackState = MediaPlaybackState.Playing)))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        capturedSession?.player?.pause()
        shadowOf(Looper.getMainLooper()).idle()

        val capturedDomain = slot<String>()
        val capturedAction = slot<String>()
        coVerify {
            integrationRepository.callAction(
                domain = capture(capturedDomain),
                action = capture(capturedAction),
                actionData = any(),
            )
        }
        assertEquals(MEDIA_PLAYER_DOMAIN, capturedDomain.captured)
        assertEquals("media_pause", capturedAction.captured)

        job.cancel()
    }

    @Test
    fun `Given callAction throws when play requested then the player reverts to the real state`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(playbackState = MediaPlaybackState.Paused)))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow
        coEvery {
            integrationRepository.callAction(any(), any(), any())
        } throws RuntimeException("Simulated server error")

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        val player = capturedSession?.player as HaRemoteMediaPlayer
        player.play()
        shadowOf(Looper.getMainLooper()).idle()

        coVerify {
            integrationRepository.callAction(
                domain = MEDIA_PLAYER_DOMAIN,
                action = "media_play",
                actionData = any(),
            )
        }
        // The future is resolved rather than waiting for a state update that will never come, so
        // the optimistic "playing" placeholder is dropped for the entity's real paused state
        assertTrue(player.pendingCommandFuture?.isDone ?: false)
        assertFalse(player.playWhenReady)

        job.cancel()
    }

    // -- observe() lifecycle tests --

    @Test
    fun `Given playing session with notification when job cancelled then no notification is built`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(createState(playbackState = MediaPlaybackState.Playing)))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        val job = testScope.launch {
            session.observe { }
        }
        idleMainLooper()

        assertNotNull(session.buildNotification())

        job.cancel()
        idleMainLooper()

        assertNull(session.buildNotification())
    }

    @Test
    fun `Given no state emitted when observe called then onSessionReady receives the media session`() {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>()
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        val session = buildSession()
        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            session.observe { capturedSession = it }
        }
        idleMainLooper()

        assertNotNull(capturedSession)
        assertSame(session.mediaSession, capturedSession)

        job.cancel()
    }

    @Test
    fun `Given released session replaced by a new one when its coroutine ends then the new session keeps its ID`() {
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns MutableSharedFlow()
        val releasedSession = buildSession()
        val releasedJob = testScope.launch { releasedSession.observe {} }
        idleMainLooper()
        releasedSession.release()
        var newSession: MediaSession? = null
        testScope.launch { buildSession().observe { newSession = it } }
        idleMainLooper()

        releasedJob.cancel()
        idleMainLooper()

        val player = checkNotNull(newSession).player
        assertThrows(IllegalStateException::class.java) {
            MediaSession.Builder(ApplicationProvider.getApplicationContext(), player).setId(config.id).build()
        }
    }

    // -- Media button preferences tests --

    @Test
    fun `Given shuffle on when the server turns it off then the shuffle button turns it back on`() {
        val buttons = observeButtonsAfter(
            mediaDisplayItem(entityId = config.entityId, supportsShuffleSet = true, shuffle = true),
            mediaDisplayItem(entityId = config.entityId, supportsShuffleSet = true, shuffle = false),
        )

        val shuffleButton = buttons.single { it.playerCommand == Player.COMMAND_SET_SHUFFLE_MODE }
        assertEquals(true, shuffleButton.parameter)
    }

    @Test
    fun `Given repeat off when the server sets repeat all then the repeat button sets repeat one`() {
        val buttons = observeButtonsAfter(
            mediaDisplayItem(entityId = config.entityId, supportsRepeatSet = true, repeatMode = MediaRepeatMode.Off),
            mediaDisplayItem(entityId = config.entityId, supportsRepeatSet = true, repeatMode = MediaRepeatMode.All),
        )

        val repeatButton = buttons.single { it.playerCommand == Player.COMMAND_SET_REPEAT_MODE }
        assertEquals(Player.REPEAT_MODE_ONE, repeatButton.parameter)
    }

    /**
     * Observes [initial] then [updated] without building a notification, and returns the media
     * button preferences of the session at that point.
     */
    private fun observeButtonsAfter(
        initial: EntityDisplayWithoutContext,
        updated: EntityDisplayWithoutContext,
    ): List<CommandButton> {
        val stateFlow = MutableSharedFlow<EntityDisplayState<EntityDisplayWithoutContext>>(replay = 1)
        stateFlow.tryEmit(loadedState(initial))
        every { entitiesForDisplayManager.observe(SERVER_ID, EntityFilter(entityIds = setOf(config.entityId))) } returns stateFlow

        var capturedSession: MediaSession? = null
        val job = testScope.launch {
            buildSession().observe { capturedSession = it }
        }
        idleMainLooper()

        stateFlow.tryEmit(loadedState(updated))
        idleMainLooper()

        val buttons = checkNotNull(capturedSession).mediaButtonPreferences
        job.cancel()
        return buttons
    }
}

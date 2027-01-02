package io.homeassistant.companion.android.assist.service

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.assist.service.AssistVoiceInteractionService.Companion.ACTION_START_LISTENING
import io.homeassistant.companion.android.assist.service.AssistVoiceInteractionService.Companion.ACTION_STOP_LISTENING
import io.homeassistant.companion.android.assist.service.AssistVoiceInteractionService.Companion.FAILURE_NOTIFICATION_ID
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import io.homeassistant.companion.android.assist.wakeword.WakeWordListener
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerFactory
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerStopReason
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.settings.assist.AssistConfigManager
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit4Rule
import io.homeassistant.companion.android.util.microWakeWordModelConfigs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.assertNull
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVoiceInteractionService

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class AssistVoiceInteractionServiceTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherJUnit4Rule()

    private val assistConfigManager: AssistConfigManager = mockk(relaxed = true)
    private val wakeWordListener: WakeWordListener = mockk(relaxed = true)
    private val onWakeWordDetectedSlot = slot<(MicroWakeWordModelConfig) -> Unit>()
    private val onListenerStoppedSlot = slot<(WakeWordListenerStopReason) -> Unit>()
    private val wakeWordListenerFactory: WakeWordListenerFactory = mockk {
        every {
            create(capture(onWakeWordDetectedSlot), any(), capture(onListenerStoppedSlot))
        } returns wakeWordListener
    }
    private val wakeWordListeningUseCase = WakeWordListeningUseCase()
    private lateinit var serviceController: ServiceController<AssistVoiceInteractionService>
    private lateinit var service: AssistVoiceInteractionService

    @Before
    fun setUp() {
        coEvery { assistConfigManager.getAvailableModels() } returns microWakeWordModelConfigs

        serviceController = Robolectric.buildService(AssistVoiceInteractionService::class.java)
        service = serviceController.get()

        // Inject mocks
        service.assistConfigManager = assistConfigManager
        service.wakeWordListenerFactory = wakeWordListenerFactory
        service.wakeWordListeningUseCase = wakeWordListeningUseCase

        // Grant audio permission
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    /** Makes the service ready, which is when it starts handling the wake word commands. */
    private fun TestScope.readyService() {
        service.onReady()
        advanceUntilIdle()
    }

    /** Taps the stop action of the listening notification. */
    private fun sendStopIntent() {
        sendActionIntent(ACTION_STOP_LISTENING)
    }

    /** Taps a notification action. */
    private fun sendActionIntent(action: String) {
        service.onStartCommand(Intent().setAction(action), 0, 1)
    }

    /** Starts the listener, then makes it report that the recording kept failing. */
    private fun TestScope.failListener() {
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]
        readyService()
        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()
        onListenerStoppedSlot.captured(WakeWordListenerStopReason.RecordingFailed)
        advanceUntilIdle()
    }

    private fun failureNotification() = Shadows.shadowOf(service.getSystemService(NotificationManager::class.java))
        .getNotification(FAILURE_NOTIFICATION_ID)

    @Test
    fun `Given service not ready when command sent then ignore it`() = runTest {
        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given service ready when onShutdown then ignore commands`() = runTest {
        readyService()

        service.onShutdown()
        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given wake word enabled when onReady then start listening`() = runTest {
        coEvery { assistConfigManager.isWakeWordEnabled() } returns true
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]

        service.onReady()
        advanceUntilIdle()

        coVerify { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
    }

    @Test
    fun `Given wake word disabled when onReady then do not start listening`() = runTest {
        coEvery { assistConfigManager.isWakeWordEnabled() } returns false

        service.onReady()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given start command then start listening`() = runTest {
        readyService()
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]

        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
    }

    @Test
    fun `Given stop command then stop listening`() = runTest {
        readyService()
        wakeWordListeningUseCase.stopListening()
        advanceUntilIdle()

        coVerify { wakeWordListener.stop() }
    }

    @Test
    fun `Given a caller waiting for the stop then it only continues once the listener has stopped`() = runTest {
        readyService()
        val stopping = CompletableDeferred<Unit>()
        coEvery { wakeWordListener.stop() } coAnswers { stopping.await() }

        val stop = launch { wakeWordListeningUseCase.stopListeningAndWait() }
        runCurrent()
        assertFalse(stop.isCompleted)
        stopping.complete(Unit)
        runCurrent()

        assertTrue(stop.isCompleted)
        coVerify(exactly = 1) { wakeWordListener.stop() }
    }

    @Test
    fun `Given resume command and listener already listening then do not restart it`() = runTest {
        readyService()
        coEvery { assistConfigManager.isWakeWordEnabled() } returns true
        every { wakeWordListener.isListening } returns true

        wakeWordListeningUseCase.resumeListening()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.stop() }
        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given resume command and listener stopped then restart it`() = runTest {
        readyService()
        coEvery { assistConfigManager.isWakeWordEnabled() } returns true
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]
        every { wakeWordListener.isListening } returns false

        wakeWordListeningUseCase.resumeListening()
        advanceUntilIdle()

        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
    }

    @Test
    fun `Given overlapping resume commands then restart the listener only once`() = runTest {
        readyService()
        coEvery { assistConfigManager.isWakeWordEnabled() } returns true
        // Keeps the first resume suspended while the others arrive
        val modelLoading = CompletableDeferred<Unit>()
        coEvery { assistConfigManager.getSelectedWakeWordModel() } coAnswers {
            modelLoading.await()
            microWakeWordModelConfigs[0]
        }
        var listening = false
        every { wakeWordListener.isListening } answers { listening }
        coEvery { wakeWordListener.start(any(), any()) } answers { listening = true }

        wakeWordListeningUseCase.resumeListening()
        wakeWordListeningUseCase.resumeListening()
        wakeWordListeningUseCase.resumeListening()
        advanceUntilIdle()
        modelLoading.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given resume then stop then resume commands then listen again`() = runTest {
        readyService()
        coEvery { assistConfigManager.isWakeWordEnabled() } returns true
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]
        var listening = false
        every { wakeWordListener.isListening } answers { listening }
        coEvery { wakeWordListener.start(any(), any()) } answers { listening = true }
        coEvery { wakeWordListener.stop() } answers { listening = false }

        wakeWordListeningUseCase.resumeListening()
        advanceUntilIdle()
        wakeWordListeningUseCase.stopListening()
        advanceUntilIdle()
        wakeWordListeningUseCase.resumeListening()
        advanceUntilIdle()

        coVerify(exactly = 2) { wakeWordListener.start(any(), any()) }
        assertTrue(listening)
    }

    @Test
    fun `Given stop command while a start is loading the model then end up stopped`() = runTest {
        readyService()
        val modelLoading = CompletableDeferred<Unit>()
        coEvery { assistConfigManager.getSelectedWakeWordModel() } coAnswers {
            modelLoading.await()
            microWakeWordModelConfigs[0]
        }
        var listening = false
        coEvery { wakeWordListener.start(any(), any()) } answers { listening = true }
        coEvery { wakeWordListener.stop() } answers { listening = false }

        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()
        wakeWordListeningUseCase.stopListening()
        advanceUntilIdle()
        modelLoading.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { wakeWordListener.start(any(), any()) }
        assertFalse(listening)
    }

    @Test
    fun `Given stop intent of the notification when onStartCommand then disable wake word`() = runTest {
        readyService()
        sendStopIntent()
        advanceUntilIdle()

        coVerify { assistConfigManager.setWakeWordEnabled(false) }
    }

    @Test
    fun `Given listener failed then show a notification to restart or disable wake word`() = runTest {
        failListener()

        val actions = failureNotification().actions.map { it.title.toString() }
        assertEquals(
            listOf(
                service.getString(commonR.string.assist_wake_word_restart),
                service.getString(commonR.string.assist_wake_word_disable),
            ),
            actions,
        )
    }

    @Test
    fun `Given listener stopped without failure then do not show the failure notification`() = runTest {
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]
        readyService()
        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        onListenerStoppedSlot.captured(WakeWordListenerStopReason.Stopped)
        advanceUntilIdle()

        assertNull(failureNotification())
    }

    @Test
    fun `Given listener failed but listening again then do not show the failure notification`() = runTest {
        every { wakeWordListener.isListening } returns true

        failListener()

        assertNull(failureNotification())
    }

    @Test
    fun `Given failure notification when restart action tapped then start listening and remove it`() = runTest {
        failListener()

        sendActionIntent(ACTION_START_LISTENING)
        advanceUntilIdle()

        coVerify(exactly = 2) { wakeWordListener.start(any(), any()) }
        assertNull(failureNotification())
    }

    @Test
    fun `Given failure notification when disable action tapped then disable wake word`() = runTest {
        failListener()

        sendStopIntent()
        advanceUntilIdle()

        coVerify { assistConfigManager.setWakeWordEnabled(false) }
    }

    @Test
    fun `Given failure notification when stop command then remove it`() = runTest {
        failListener()

        wakeWordListeningUseCase.stopListening()
        advanceUntilIdle()

        assertNull(failureNotification())
    }

    @Test
    fun `Given null intent when onStartCommand then do nothing`() = runTest {
        service.onStartCommand(null, 0, 1)
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
        coVerify(exactly = 0) { wakeWordListener.stop() }
    }

    @Test
    fun `Given selected wake word exists when starting then use selected model`() = runTest {
        readyService()
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[1]

        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify { wakeWordListener.start(any(), microWakeWordModelConfigs[1]) }
    }

    @Test
    fun `Given no wake word selected when starting then use first model`() = runTest {
        readyService()
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns null

        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
    }

    @Test
    fun `Given no wake word models when starting then stop listener and fail with missing models error`() {
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns null
        coEvery { assistConfigManager.getAvailableModels() } returns emptyList()

        // runTest reports uncaught exceptions launched on Dispatchers.Main by the service scope.
        val exception = assertThrows(IllegalStateException::class.java) {
            runTest {
                readyService()
                wakeWordListeningUseCase.startListening()
                advanceUntilIdle()
            }
        }

        assertEquals("No wake word models found in assets", exception.message)
        coVerify(exactly = 1) { wakeWordListener.stop() }
        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given unknown wake word selected when starting then use first model`() = runTest {
        readyService()
        // When an unknown wake word is stored, getSelectedWakeWordModel returns null
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns null

        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
    }

    @Test
    fun `Given no RECORD_AUDIO permission when start listening then do not start`() = runTest {
        readyService()
        // Revoke permission
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
            .denyPermissions(Manifest.permission.RECORD_AUDIO)

        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given resume command and wake word enabled then start listening`() = runTest {
        readyService()
        coEvery { assistConfigManager.isWakeWordEnabled() } returns true
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]

        wakeWordListeningUseCase.resumeListening()
        advanceUntilIdle()

        coVerify { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
    }

    @Test
    fun `Given resume command and wake word disabled then do not start listening`() = runTest {
        readyService()
        coEvery { assistConfigManager.isWakeWordEnabled() } returns false

        wakeWordListeningUseCase.resumeListening()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given wake word detected when callback invoked then stop listener and show session`() = runTest {
        val shadow = Shadows.shadowOf(service) as ShadowVoiceInteractionService
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]

        // Call onReady() to make showSession() available (isWakeWordEnabled defaults to false)
        service.onReady()
        advanceUntilIdle()

        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        assertNull(shadow.lastSessionBundle)

        // Simulate wake word detection - callback should execute without exception
        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        advanceUntilIdle()

        coVerify { wakeWordListener.stop() }
        val firstBundle = shadow.lastSessionBundle
        assertNotNull(firstBundle)
    }

    @Test
    fun `Given wake word detected when callback invoked then notify the detection`() = runTest {
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]
        readyService()
        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        wakeWordListeningUseCase.detections.test {
            onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])

            awaitItem()
        }
    }

    @Test
    fun `Given service shut down after ready when wake word detected then do not show session`() = runTest {
        val shadow = Shadows.shadowOf(service) as ShadowVoiceInteractionService
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]

        // Make service ready and start listening so the wake word callback is captured
        service.onReady()
        advanceUntilIdle()

        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        // Simulate a shutdown that races with the wake-word coroutine: when
        // stop() is called inside the launched coroutine, the service shuts down
        // concurrently (setting isServiceReady = false). Because launchAssist()
        // runs synchronously after stop() returns, only the isServiceReady guard
        // prevents showSession() from being called.
        coEvery { wakeWordListener.stop() } coAnswers {
            service.onShutdown()
        }

        // Invoke the wake word callback to queue the coroutine, then advance
        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        advanceUntilIdle()

        // showSession should NOT have been called because the service is no longer ready
        assertNull(shadow.lastSessionBundle)
        coVerify { wakeWordListener.stop() }
    }

    @Test
    fun `Given service not ready when onShutdown then do not crash`() = runTest {
        service.onShutdown()
    }

    @Test
    fun `Given service shut down when onReady delivered again then ignore commands`() = runTest {
        readyService()
        service.onShutdown()
        advanceUntilIdle()

        readyService()
        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given service shut down when onReady delivered and wake word enabled then do not start listening`() = runTest {
        coEvery { assistConfigManager.isWakeWordEnabled() } returns true
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]

        service.onShutdown()
        advanceUntilIdle()

        service.onReady()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given service destroyed when onReady delivered again then ignore commands`() = runTest {
        service.onDestroy()

        readyService()
        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    @Test
    fun `Given ready service destroyed without shutdown when command sent then ignore it`() = runTest {
        readyService()
        service.onDestroy()
        advanceUntilIdle()

        wakeWordListeningUseCase.startListening()
        wakeWordListeningUseCase.resumeListening()
        advanceUntilIdle()

        coVerify(exactly = 0) { wakeWordListener.start(any(), any()) }
    }

    /** Stubs [wakeWordListener] to track [WakeWordListener.isListening] and enables wake word with the first model. */
    private fun stubTrackableListening(isEnabled: () -> Boolean = { true }): () -> Boolean {
        coEvery { assistConfigManager.isWakeWordEnabled() } answers { isEnabled() }
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]
        var listening = false
        every { wakeWordListener.isListening } answers { listening }
        coEvery { wakeWordListener.start(any(), any()) } answers { listening = true }
        coEvery { wakeWordListener.stop() } answers { listening = false }
        return { listening }
    }

    @Test
    fun `Given wake word detected when Assist never opens within timeout then resume listening`() = runTest {
        val isListening = stubTrackableListening()

        readyService()
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        assertFalse(isListening())

        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        runCurrent()

        coVerify(exactly = 2) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
        assertTrue(isListening())
    }

    @Test
    fun `Given wake word detected when Assist opens before timeout then do not resume listening`() = runTest {
        val isListening = stubTrackableListening()

        readyService()
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        assertFalse(isListening())

        wakeWordListeningUseCase.notifyAssistOpened()
        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        advanceUntilIdle()

        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
        assertFalse(isListening())
    }

    @Test
    fun `Given wake word detected when stop command arrives before timeout then do not resume listening`() = runTest {
        val isListening = stubTrackableListening()

        readyService()
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()

        wakeWordListeningUseCase.stopListening()
        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        advanceUntilIdle()

        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
        assertFalse(isListening())
    }

    @Test
    fun `Given wake word detected when wake word disabled before timeout then do not resume listening`() = runTest {
        var enabled = true
        val isListening = stubTrackableListening(isEnabled = { enabled })

        readyService()
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        enabled = false

        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        advanceUntilIdle()

        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
        assertFalse(isListening())
    }

    @Test
    fun `Given wake word handoff waiting on stop when duplicate resume arrives then does not cancel Assist launch`() = runTest {
        val shadow = Shadows.shadowOf(service) as ShadowVoiceInteractionService
        coEvery { assistConfigManager.isWakeWordEnabled() } returns true
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[0]
        var listening = false
        every { wakeWordListener.isListening } answers { listening }
        coEvery { wakeWordListener.start(any(), any()) } answers { listening = true }

        readyService()
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }

        val stopGate = CompletableDeferred<Unit>()
        coEvery { wakeWordListener.stop() } coAnswers {
            // Mark not listening before suspending so removing the active-launch guard would restart here
            listening = false
            stopGate.await()
        }

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        assertFalse(listening)

        // A delayed duplicate Resume from a previous Assist session must not abort the in-flight launch
        wakeWordListeningUseCase.resumeListening()
        runCurrent()

        stopGate.complete(Unit)
        runCurrent()

        assertNotNull(shadow.lastSessionBundle)
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
    }

    @Test
    fun `Given listener stopped when stale wake word detection arrives then does not launch Assist or resume listening`() = runTest {
        val shadow = Shadows.shadowOf(service) as ShadowVoiceInteractionService
        val isListening = stubTrackableListening()

        readyService()
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }

        wakeWordListeningUseCase.stopListening()
        runCurrent()
        assertFalse(isListening())

        // Simulate a stale callback from the stopped listener arriving on Main after Stop
        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        advanceUntilIdle()

        assertNull(shadow.lastSessionBundle)
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
        assertFalse(isListening())
    }

    @Test
    fun `Given wake word handoff waiting on stop when start command arrives then cancels Assist launch and watchdog`() = runTest {
        val shadow = Shadows.shadowOf(service) as ShadowVoiceInteractionService
        stubTrackableListening()

        readyService()
        coVerify(exactly = 1) { assistConfigManager.isWakeWordEnabled() }

        val stopGate = CompletableDeferred<Unit>()
        coEvery { wakeWordListener.stop() } coAnswers { stopGate.await() }

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()

        coEvery { wakeWordListener.stop() } returns Unit
        wakeWordListeningUseCase.startListening()
        runCurrent()
        stopGate.complete(Unit)
        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        advanceUntilIdle()

        assertNull(shadow.lastSessionBundle)
        coVerify(exactly = 2) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
        coVerify(exactly = 1) { assistConfigManager.isWakeWordEnabled() }
    }

    @Test
    fun `Given armed watchdog when resume command arrives before timeout then cancels watchdog`() = runTest {
        val isListening = stubTrackableListening()

        readyService()
        coVerify(exactly = 1) { assistConfigManager.isWakeWordEnabled() }

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        assertFalse(isListening())

        // Explicit Resume restarts listening (2nd isWakeWordEnabled check) and cancels the armed watchdog
        wakeWordListeningUseCase.resumeListening()
        runCurrent()
        assertTrue(isListening())
        coVerify(exactly = 2) { assistConfigManager.isWakeWordEnabled() }

        // Advancing past the original deadline must not trigger a stale watchdog resume check
        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        advanceUntilIdle()
        coVerify(exactly = 2) { assistConfigManager.isWakeWordEnabled() }
    }

    @Test
    fun `Given armed watchdog when service shuts down before timeout then cancels watchdog`() = runTest {
        stubTrackableListening()

        readyService()
        coVerify(exactly = 1) { assistConfigManager.isWakeWordEnabled() }

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()

        service.onShutdown()
        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        advanceUntilIdle()

        coVerify(exactly = 1) { assistConfigManager.isWakeWordEnabled() }
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
    }

    @Test
    fun `Given watchdog timeout at deadline when start command arrives then stale timeout does not trigger resume`() = runTest {
        stubTrackableListening()

        readyService()
        coVerify(exactly = 1) { assistConfigManager.isWakeWordEnabled() }

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()

        // Advance to the exact deadline so the timeout is due, then enqueue Start before draining
        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        coVerify(exactly = 2) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }
        coVerify(exactly = 1) { assistConfigManager.isWakeWordEnabled() }
    }

    @Test
    fun `Given model-change start suspending in stop when stale detection arrives then ignores detection and finishes restart`() = runTest {
        val shadow = Shadows.shadowOf(service) as ShadowVoiceInteractionService
        val isListening = stubTrackableListening()
        readyService()
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }

        // Suspend stop() during the model-change Start so a queued detection from the old listener can run
        val stopGate = CompletableDeferred<Unit>()
        coEvery { wakeWordListener.stop() } coAnswers {
            stopGate.await()
        }
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns microWakeWordModelConfigs[1]

        wakeWordListeningUseCase.startListening()
        runCurrent()

        // Stale detection from the old listener must be ignored because listeningRequested was cleared before stop()
        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        assertNull(shadow.lastSessionBundle)

        stopGate.complete(Unit)
        advanceUntilIdle()

        assertNull(shadow.lastSessionBundle)
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[1]) }
        assertTrue(isListening())
    }

    @Test
    fun `Given new wake word launch waiting for Assist to open when delayed resume from previous session arrives then ignores stale resume and keeps watchdog`() = runTest {
        val isListening = stubTrackableListening()
        readyService()

        // First wake word session opens
        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        val firstSessionToken = wakeWordListeningUseCase.notifyAssistOpened()
        runCurrent()

        // Listener explicitly resumes (e.g. audio strategy) and detects a second wake word before session 1 destroys
        wakeWordListeningUseCase.resumeListening()
        runCurrent()
        assertTrue(isListening())

        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        assertFalse(isListening())

        // Delayed Resume from session 1 arrives after showSession() returned while watchdog is waiting for session 2
        wakeWordListeningUseCase.resumeListening(sessionToken = firstSessionToken)
        runCurrent()
        assertFalse(isListening())

        // Watchdog is still active and resumes after timeout if session 2 never opens
        advanceTimeBy(ASSIST_LAUNCH_TIMEOUT)
        runCurrent()
        assertTrue(isListening())
    }

    @Test
    fun `Given second Assist session opened when delayed resume from first session arrives then ignores stale resume until second session closes`() = runTest {
        val isListening = stubTrackableListening()
        readyService()

        // Session 1 opens
        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        val firstSessionToken = wakeWordListeningUseCase.notifyAssistOpened()
        runCurrent()

        // Listener resumes and session 2 launches, opens, and stops the background listener via stopListeningAndWait
        wakeWordListeningUseCase.resumeListening()
        runCurrent()
        onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
        runCurrent()
        val secondSessionToken = wakeWordListeningUseCase.notifyAssistOpened()
        wakeWordListeningUseCase.stopListeningAndWait()
        runCurrent()
        assertFalse(isListening())

        // Delayed Resume from session 1 must not restart listening even after Stop ran for session 2
        wakeWordListeningUseCase.resumeListening(sessionToken = firstSessionToken)
        runCurrent()
        assertFalse(isListening())

        // Resume from session 2 restarts listening normally
        wakeWordListeningUseCase.resumeListening(sessionToken = secondSessionToken)
        runCurrent()
        assertTrue(isListening())
    }

    @Test
    fun `Given queued detection from old listener when non-suspending start restarts listener then stale detection is ignored`() = runTest {
        val shadow = Shadows.shadowOf(service) as ShadowVoiceInteractionService
        val isListening = stubTrackableListening()
        readyService()
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[0]) }

        // Simulate a stale detection queued while non-suspending Start is mid-restart before start(model[1]) runs
        coEvery { assistConfigManager.getSelectedWakeWordModel() } answers {
            onWakeWordDetectedSlot.captured.invoke(microWakeWordModelConfigs[0])
            microWakeWordModelConfigs[1]
        }
        wakeWordListeningUseCase.startListening()
        advanceUntilIdle()

        assertNull(shadow.lastSessionBundle)
        coVerify(exactly = 1) { wakeWordListener.start(any(), microWakeWordModelConfigs[1]) }
        assertTrue(isListening())
    }
}

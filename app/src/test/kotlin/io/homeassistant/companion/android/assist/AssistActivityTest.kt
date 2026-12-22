package io.homeassistant.companion.android.assist

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.turbineScope
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import io.homeassistant.companion.android.assist.service.WakeWordCommand
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.di.ServerManagerModule
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import javax.inject.Inject
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import timber.log.Timber

private const val START = "start"
private const val STOP = "stop"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@UninstallModules(ServerManagerModule::class)
@HiltAndroidTest
class AssistActivityTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @BindValue
    @JvmField
    val serverManager: ServerManager = mockk(relaxed = true) {
        coEvery { isRegistered() } returns true
    }

    @Inject
    lateinit var wakeWordListeningUseCase: WakeWordListeningUseCase

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    /** Starts and stops of the wake word listener of the screen, in order. */
    private val listenerEvents = mutableListOf<String>()

    @BindValue
    @JvmField
    val audioStrategy: WakeWordAssistAudioStrategy = mockk(relaxUnitFun = true) {
        every { audioData } returns emptyFlow()
        every { wakeWordDetected } returns flow {
            listenerEvents += START
            try {
                awaitCancellation()
            } finally {
                listenerEvents += STOP
            }
        }
    }

    @Test
    fun `Given Assist shown when the configuration changes then no listener is stopped or resumed`() = runTest {
        hiltRule.inject()
        turbineScope {
            val commands = wakeWordListeningUseCase.commands.testIn(backgroundScope)
            launchAssist { scenario ->
                scenario.recreate()
                idleMainLooper()

                assertEquals(listOf(START), listenerEvents)
                commands.expectNoEvents()
            }
            // Closing Assist resumes the background listener
            commands.cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given Assist with microphone when the user leaves it then it is closed`() = runTest {
        hiltRule.inject()
        grantMicrophone()
        launchAssist { scenario ->
            val activity = scenario.activity()
            scenario.moveToState(Lifecycle.State.CREATED)
            idleMainLooper()

            assertTrue(activity.isFinishing)
        }
    }

    @Test
    fun `Given Assist with microphone when a link is opened and the user returns then the conversation is kept`() = runTest {
        hiltRule.inject()
        grantMicrophone()
        turbineScope {
            val commands = wakeWordListeningUseCase.commands.testIn(backgroundScope)
            launchAssist { scenario ->
                val activity = scenario.activity()
                activity.linkHandler.openUri("https://example.com")
                assertEquals(
                    "https://example.com",
                    shadowOf(context as Application).nextStartedActivity.data.toString(),
                )
                scenario.moveToState(Lifecycle.State.CREATED)
                idleMainLooper()

                assertFalse(activity.isFinishing)
                assertEquals(listOf(START, STOP), listenerEvents)
                assertEquals(WakeWordCommand.Resume, commands.awaitItem())

                scenario.moveToState(Lifecycle.State.RESUMED)
                idleMainLooper()

                assertEquals(listOf(START, STOP, START), listenerEvents)
            }
            commands.cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given a link opened when Assist is recreated before the user returns then it listens again`() = runTest {
        hiltRule.inject()
        grantMicrophone()
        turbineScope {
            val commands = wakeWordListeningUseCase.commands.testIn(backgroundScope)
            val controller = Robolectric.buildActivity(AssistActivity::class.java, AssistActivity.newInstance(context))
            controller.setup()
            idleMainLooper()
            controller.get().linkHandler.openUri("https://example.com")
            controller.pause().stop()
            idleMainLooper()
            assertEquals(WakeWordCommand.Resume, commands.awaitItem())

            // The user rotates the device in the browser, then returns: Android only recreates the stopped
            // activity once it is shown again, so the old one is never started. The controller starts and
            // resumes the new one like that, before stopping it again to restore the state it was in.
            controller.recreate()
            idleMainLooper()

            assertEquals(listOf(START, STOP, START), listenerEvents.take(3))
            controller.destroy()
            commands.cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given no app opens links when a link is tapped then the failure is logged without the link`() = runTest {
        hiltRule.inject()
        grantMicrophone()
        shadowOf(context as Application).checkActivities(true)
        val logs = mutableListOf<Pair<String, Throwable?>>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                logs += message to t
            }
        }
        Timber.plant(tree)
        try {
            launchAssist { scenario ->
                val activity = scenario.activity()
                activity.linkHandler.openUri("https://private.example")

                // The exception's message can hold the link, which can name the user's server
                assertTrue(logs.isNotEmpty())
                assertTrue(logs.none { (message, throwable) -> "private.example" in message || throwable != null })

                // Nothing was opened, so leaving Assist closes it as usual
                scenario.moveToState(Lifecycle.State.CREATED)
                idleMainLooper()
                assertTrue(activity.isFinishing)
            }
        } finally {
            Timber.uproot(tree)
        }
    }

    private fun ActivityScenario<AssistActivity>.activity(): AssistActivity {
        lateinit var activity: AssistActivity
        onActivity { activity = it }
        return activity
    }

    private fun grantMicrophone() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    private inline fun launchAssist(block: (ActivityScenario<AssistActivity>) -> Unit) {
        ActivityScenario.launch<AssistActivity>(AssistActivity.newInstance(context)).use { scenario ->
            idleMainLooper()
            block(scenario)
        }
    }

    private fun idleMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }
}

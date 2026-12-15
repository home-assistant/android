package io.homeassistant.companion.android.assist

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry.getInstrumentation
import app.cash.turbine.turbineScope
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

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
    fun `Given Assist shown when the configuration changes then its wake word listener keeps running`() {
        launchAssist { scenario ->
            scenario.recreate()
            idleMainLooper()

            assertEquals(listOf(START), listenerEvents)
        }
    }

    @Test
    fun `Given Assist shown when the configuration changes then the background listener is not resumed`() = runTest {
        hiltRule.inject()
        turbineScope {
            val commands = wakeWordListeningUseCase.commands.testIn(backgroundScope)
            launchAssist { scenario ->
                scenario.recreate()
                idleMainLooper()

                commands.expectNoEvents()
            }
            // Closing Assist resumes the background listener
            commands.cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given Assist kept when a shortcut opens it then it is reused`() {
        // Still setting up, so the screen is not blocked
        coEvery { serverManager.integrationRepository(any()) } coAnswers { awaitCancellation() }
        launchAssist { scenario ->
            scenario.onActivity { activity ->
                getInstrumentation().callActivityOnNewIntent(
                    activity,
                    AssistActivity.newInstance(context, serverId = 2, pipelineId = "other"),
                )

                assertFalse(activity.isFinishing)
                assertNull(shadowOf(activity).nextStartedActivity)
            }
        }
    }

    @Test
    fun `Given Assist that could not be set up when a wake word opens it then it is reused`() {
        // The mocked server does not support Assist, so the screen ends up blocked
        launchAssist { scenario ->
            scenario.onActivity { activity ->
                getInstrumentation().callActivityOnNewIntent(
                    activity,
                    AssistActivity.newInstance(context, wakeWordPhrase = "Okay Nabu", fromSystemAssistant = true),
                )

                assertFalse(activity.isFinishing)
                assertNull(shadowOf(activity).nextStartedActivity)
            }
        }
    }

    @Test
    fun `Given Assist kept when a wake word opens it then it is reused`() {
        // Still setting up, so the screen is not blocked
        coEvery { serverManager.integrationRepository(any()) } coAnswers { awaitCancellation() }
        launchAssist { scenario ->
            scenario.onActivity { activity ->
                getInstrumentation().callActivityOnNewIntent(
                    activity,
                    AssistActivity.newInstance(context, wakeWordPhrase = "Okay Nabu", fromSystemAssistant = true),
                )

                assertFalse(activity.isFinishing)
                assertNull(shadowOf(activity).nextStartedActivity)
            }
        }
    }

    private fun launchAssist(block: (ActivityScenario<AssistActivity>) -> Unit) {
        ActivityScenario.launch<AssistActivity>(AssistActivity.newInstance(context)).use { scenario ->
            idleMainLooper()
            block(scenario)
        }
    }

    private fun idleMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }
}

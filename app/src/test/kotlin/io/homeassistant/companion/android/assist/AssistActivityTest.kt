package io.homeassistant.companion.android.assist

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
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
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.di.ServerManagerModule
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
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

    @get:Rule
    val composeRule = createEmptyComposeRule()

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
    fun `Given Assist shown when it is hidden then it is kept without its wake word listener until shown again`() {
        launchAssist { scenario ->
            assertEquals(listOf(START), listenerEvents)

            scenario.moveToState(Lifecycle.State.CREATED) // triggers onStop
            idleMainLooper()

            scenario.onActivity { assertFalse(it.isFinishing) }
            assertEquals(listOf(START, STOP), listenerEvents)

            scenario.moveToState(Lifecycle.State.RESUMED)
            idleMainLooper()

            assertEquals(listOf(START, STOP, START), listenerEvents)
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
    fun `Given Assist shown when the configuration changes then its session is not set up again`() {
        launchAssist { scenario ->
            coVerify { serverManager.isRegistered() }
            clearMocks(serverManager, answers = false)

            scenario.recreate()
            idleMainLooper()

            coVerify(exactly = 0) { serverManager.isRegistered() }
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
    fun `Given Assist kept when a shortcut opens it then it is reused for the server of the shortcut`() {
        // Still setting up, so the screen is not blocked
        coEvery { serverManager.integrationRepository(any()) } coAnswers { awaitCancellation() }
        assertReusedBy(AssistActivity.newInstance(context, serverId = 2, pipelineId = "other"))
        coVerify { serverManager.integrationRepository(2) }
    }

    @Test
    fun `Given Assist that could not be set up when a wake word opens it then it is reused`() {
        // The mocked server does not support Assist, so the screen ends up blocked
        assertReusedBy(AssistActivity.newInstance(context, wakeWordPhrase = "Okay Nabu", fromSystemAssistant = true))
    }

    @Test
    fun `Given Assist kept when a wake word opens it then it is reused`() {
        // Still setting up, so the screen is not blocked
        coEvery { serverManager.integrationRepository(any()) } coAnswers { awaitCancellation() }
        assertReusedBy(AssistActivity.newInstance(context, wakeWordPhrase = "Okay Nabu", fromSystemAssistant = true))
    }

    @Test
    fun `Given Assist opened by a shortcut when a wake word continues it then it is still shown as opened by the shortcut`() {
        // Still setting up, so the screen is not blocked
        coEvery { serverManager.integrationRepository(any()) } coAnswers { awaitCancellation() }
        launchAssist(AssistActivity.newInstance(context, fromFrontend = false)) { scenario ->
            composeRule.onNodeWithText(context.getString(commonR.string.app_name)).assertExists()

            scenario.onActivity { activity ->
                getInstrumentation().callActivityOnNewIntent(
                    activity,
                    AssistActivity.newInstance(context, wakeWordPhrase = "Okay Nabu", fromSystemAssistant = true),
                )
            }
            idleMainLooper()
            composeRule.onNodeWithText(context.getString(commonR.string.app_name)).assertExists()

            // The activity can be recreated from its intent
            scenario.recreate()
            idleMainLooper()
            composeRule.onNodeWithText(context.getString(commonR.string.app_name)).assertExists()
        }
    }

    /** Opens Assist, then checks that the new [intent] neither closes it nor starts another activity. */
    private fun assertReusedBy(intent: Intent) {
        launchAssist { scenario ->
            scenario.onActivity { activity ->
                getInstrumentation().callActivityOnNewIntent(activity, intent)
            }
            idleMainLooper()

            scenario.onActivity { activity ->
                assertFalse(activity.isFinishing)
                assertNull(shadowOf(activity).nextStartedActivity)
            }
        }
    }

    private fun launchAssist(
        intent: Intent = AssistActivity.newInstance(context),
        block: (ActivityScenario<AssistActivity>) -> Unit,
    ) {
        ActivityScenario.launch<AssistActivity>(intent).use { scenario ->
            idleMainLooper()
            block(scenario)
        }
    }

    private fun idleMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }
}

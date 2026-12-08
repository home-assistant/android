package io.homeassistant.companion.android.assist

import android.content.Context
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry.getInstrumentation
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import io.homeassistant.companion.android.common.assist.AssistAudioStrategy
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.di.ServerManagerModule
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    /** Starts and stops of the wake word listener of the screen, in order. */
    private val listenerEvents = mutableListOf<String>()

    @BindValue
    @JvmField
    val audioStrategyFactory: AssistAudioStrategyFactory = mockk {
        every { create(any(), any()) } returns object : AssistAudioStrategy {
            override val audioData: Flow<ShortArray> = emptyFlow()

            override val wakeWordDetected: Flow<String> = flow {
                listenerEvents += START
                try {
                    awaitCancellation()
                } finally {
                    listenerEvents += STOP
                }
            }

            override fun requestFocus() {
                // No-op for testing
            }

            override fun abandonFocus() {
                // No-op for testing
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
    fun `Given Assist kept when a shortcut opens it then a new one replaces it`() {
        launchAssist { scenario ->
            scenario.onActivity { activity ->
                getInstrumentation().callActivityOnNewIntent(
                    activity,
                    AssistActivity.newInstance(context, serverId = 2, pipelineId = "other"),
                )

                assertTrue(activity.isFinishing)
                val restarted = shadowOf(activity).nextStartedActivity
                assertEquals(AssistActivity::class.java.name, restarted.component?.className)
                assertEquals("other", restarted.getStringExtra("pipeline"))
            }
        }
    }

    @Test
    fun `Given Assist that could not be set up when a wake word opens it then a new one replaces it`() {
        // The mocked server does not support Assist, so the screen ends up blocked
        launchAssist { scenario ->
            scenario.onActivity { activity ->
                getInstrumentation().callActivityOnNewIntent(
                    activity,
                    AssistActivity.newInstance(context, wakeWordPhrase = "Okay Nabu", fromSystemAssistant = true),
                )

                assertTrue(activity.isFinishing)
                val restarted = shadowOf(activity).nextStartedActivity
                assertEquals("Okay Nabu", restarted.getStringExtra("from_wake_word_phrase"))
                assertTrue(restarted.isSystemAssistantLaunch())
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

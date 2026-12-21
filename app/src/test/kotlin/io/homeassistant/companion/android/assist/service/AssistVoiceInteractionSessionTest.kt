package io.homeassistant.companion.android.assist.service

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.assist.AssistActivity
import io.mockk.every
import io.mockk.just
import io.mockk.runs
import io.mockk.slot
import io.mockk.spyk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class AssistVoiceInteractionSessionTest {

    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.S, Build.VERSION_CODES.UPSIDE_DOWN_CAKE, Build.VERSION_CODES.BAKLAVA])
    fun `Given session on API 26 or above when onShow then start AssistActivity through startAssistantActivity and finish session`() {
        val session = spyk(AssistVoiceInteractionSession(context))
        val intent = slot<Intent>()
        every { session.startAssistantActivity(capture(intent)) } just runs
        every { session.finish() } just runs

        session.onShow(Bundle(), 0)

        // Context.startActivity is blocked as a background activity launch on Android 17
        assertNull(Shadows.shadowOf(context).nextStartedActivity)
        verify(exactly = 1) { session.startAssistantActivity(any()) }
        assertEquals(AssistActivity::class.java.name, intent.captured.component?.className)
        assertTrue(intent.captured.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        // finish() is posted to the handler to avoid BadTokenException
        verify(exactly = 0) { session.finish() }
        ShadowLooper.idleMainLooper()
        verify(exactly = 1) { session.finish() }
    }

    // startAssistantActivity only exists from API 26 (minSdk is 24), so below that we use Context.startActivity
    @Test
    @Config(sdk = [Build.VERSION_CODES.N])
    fun `Given session below API 26 when onShow then start AssistActivity through Context and finish session`() {
        val session = spyk(AssistVoiceInteractionSession(context))
        every { session.finish() } just runs

        session.onShow(Bundle(), 0)

        val startedIntent = Shadows.shadowOf(context).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(AssistActivity::class.java.name, startedIntent.component?.className)
        assertTrue(startedIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        ShadowLooper.idleMainLooper()
        verify(exactly = 1) { session.finish() }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `Given session on API 26 or above when onPrepareShow then disable the session UI`() {
        val session = spyk(AssistVoiceInteractionSession(context))
        every { session.setUiEnabled(any()) } just runs

        session.onPrepareShow(Bundle(), 0)

        verify(exactly = 1) { session.setUiEnabled(false) }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.N])
    fun `Given session below API 26 when onPrepareShow then keep the session UI enabled`() {
        val session = spyk(AssistVoiceInteractionSession(context))
        every { session.setUiEnabled(any()) } just runs

        session.onPrepareShow(Bundle(), 0)

        verify(exactly = 0) { session.setUiEnabled(any()) }
    }
}

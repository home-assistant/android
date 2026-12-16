package io.homeassistant.companion.android.util

import android.app.Notification
import android.app.Service
import android.content.Context
import android.os.PowerManager
import io.homeassistant.companion.android.common.util.FailFast
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ForegroundServiceLauncherTest {

    private val context: Context = mockk(relaxed = true) {
        every { getSystemService(PowerManager::class.java) } returns mockk(relaxed = true)
    }
    private val service: Service = mockk(relaxed = true) {
        every { getSystemService(PowerManager::class.java) } returns mockk(relaxed = true)
    }
    private val launcher = ForegroundServiceLauncher(Service::class.java)

    @Test
    fun `Given service started when created then it runs and cannot be started twice`() {
        launcher.startService(context)

        createService()
        launcher.startService(context)

        assertTrue(launcher.isRunning())
        verify(exactly = 1) { context.startService(any()) }
        verify(exactly = 0) { service.stopSelf() }
    }

    @Test
    fun `Given system refuses the foreground when service is created then it is stopped and can be started again`() {
        every { service.startForeground(any(), any()) } throws SecurityException("Starting FGS with type location")
        launcher.startService(context)

        createService()

        verify(exactly = 1) { service.stopSelf() }
        assertFalse(launcher.isRunning())

        launcher.startService(context)
        verify(exactly = 2) { context.startService(any()) }
    }

    @Test
    fun `Given system refuses the start when starting then does not throw and can be restarted`() {
        every { context.startService(any()) } throws IllegalStateException("startForegroundService() not allowed")

        launcher.startService(context)
        assertTrue(launcher.restartService(context))

        assertFalse(launcher.isRunning())
        verify(exactly = 2) { context.startService(any()) }
    }

    @Test
    fun `Given unexpected error when service is created then it is stopped and FailFast is triggered`() {
        val error = IllegalArgumentException("Invalid type")
        every { service.startForeground(any(), any()) } throws error
        var reportedError: Throwable? = null
        FailFast.setHandler { throwable, _ -> reportedError = throwable }
        launcher.startService(context)

        createService()

        assertEquals(error, reportedError)
        verify(exactly = 1) { service.stopSelf() }
        assertFalse(launcher.isRunning())
    }

    @Test
    fun `Given service starting when restarting then the restart is reported as ignored`() {
        launcher.startService(context)

        assertFalse(launcher.restartService(context))
        verify(exactly = 1) { context.startService(any()) }
    }

    private fun createService() {
        launcher.onServiceCreated(service, id = 1, notification = mockk<Notification>(), foregroundServiceType = 0)
    }
}

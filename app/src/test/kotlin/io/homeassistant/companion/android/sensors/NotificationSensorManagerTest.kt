package io.homeassistant.companion.android.sensors

import android.service.notification.StatusBarNotification
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.junit.jupiter.api.Test

class NotificationSensorManagerTest {

    private val sensorManager: NotificationListenerSensorManager = mockk(relaxed = true)
    private val notification: StatusBarNotification = mockk()
    private val service = spyk(NotificationSensorManager()).apply {
        notificationListenerSensorManager = sensorManager
    }

    @Test
    fun `Given active notifications when receiving a callback then forward them`() {
        val activeNotifications = arrayOf(notification)
        every { service.activeNotifications } returns activeNotifications

        assertForwarded(activeNotifications)
    }

    @Test
    fun `Given listener unknown to the system when receiving a callback then forward only the notification`() {
        every { service.activeNotifications } throws SecurityException("Disallowed call")

        assertForwarded(activeNotifications = null)
    }

    @Test
    fun `Given unreadable active notification when receiving a callback then forward only the notification`() {
        every { service.activeNotifications } throws IllegalArgumentException("Duplicate key in ArrayMap")

        assertForwarded(activeNotifications = null)
    }

    private fun assertForwarded(activeNotifications: Array<StatusBarNotification>?) {
        service.onNotificationPosted(notification)
        service.onNotificationRemoved(notification)

        verify(exactly = 1) {
            sensorManager.onNotificationPosted(notification, activeNotifications)
            sensorManager.onNotificationRemoved(notification, activeNotifications)
        }
    }
}

package io.homeassistant.companion.android.settings.notification

import io.homeassistant.companion.android.database.notification.NotificationDao
import io.homeassistant.companion.android.database.notification.NotificationItem
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

/** Gives access to the notifications received by the app that are kept in its history. */
internal class NotificationHistoryRepository @Inject constructor(private val notificationDao: NotificationDao) {

    /** Emits the whole history, most recent first, and again every time it changes. */
    fun observeAllNotifications(): Flow<List<NotificationItem>> = notificationDao.getAllFlow()

    /** Emits the [amount] most recent notifications, and again every time the history changes. */
    fun observeLastNotifications(amount: Int): Flow<List<NotificationItem>> = notificationDao.getLastItemsFlow(amount)

    /** Removes every notification from the history. */
    suspend fun deleteAll() = notificationDao.deleteAll()
}

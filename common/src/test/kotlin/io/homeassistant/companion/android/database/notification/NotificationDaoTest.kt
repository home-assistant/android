package io.homeassistant.companion.android.database.notification

import android.content.Context
import androidx.room3.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.database.AppDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class NotificationDaoTest {

    private lateinit var database: AppDatabase
    private lateinit var notificationDao: NotificationDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        notificationDao = database.notificationDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `Given more notifications than the amount when observing the last items then only the most recent are emitted on each change`() = runTest {
        listOf(2L, 1L, 3L).forEach { notificationDao.add(notification(received = it)) }

        notificationDao.getLastItemsFlow(amount = 2).test {
            assertEquals(listOf(3L, 2L), awaitItem().map { it.received })

            notificationDao.add(notification(received = 4L))
            assertEquals(listOf(4L, 3L), awaitItem().map { it.received })
        }
    }

    private fun notification(received: Long) = NotificationItem(
        id = 0,
        received = received,
        message = "Message",
        data = "{}",
        source = "FCM",
        serverId = null,
    )
}

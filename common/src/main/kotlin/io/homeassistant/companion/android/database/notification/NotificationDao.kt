package io.homeassistant.companion.android.database.notification

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface NotificationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun add(notification: NotificationItem): Long

    @Query("SELECT * FROM notification_history WHERE id = :id")
    suspend fun get(id: Int): NotificationItem?

    @Query("SELECT * FROM notification_history ORDER BY received DESC")
    fun getAllFlow(): Flow<List<NotificationItem>>

    @Query("SELECT * FROM notification_history ORDER BY received DESC LIMIT (:amount)")
    fun getLastItemsFlow(amount: Int): Flow<List<NotificationItem>>

    @Query("DELETE FROM notification_history WHERE id = :id")
    suspend fun delete(id: Int)

    @Query("DELETE FROM notification_history")
    suspend fun deleteAll()
}

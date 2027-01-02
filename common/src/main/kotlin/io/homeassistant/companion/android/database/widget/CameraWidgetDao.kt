package io.homeassistant.companion.android.database.widget

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CameraWidgetDao : WidgetDao<CameraWidgetEntity> {

    @Query("SELECT * FROM camera_widgets WHERE id = :id")
    override suspend fun get(id: Int): CameraWidgetEntity?

    @Query("SELECT * FROM camera_widgets WHERE id = :id")
    fun getFlow(id: Int): Flow<CameraWidgetEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    override suspend fun add(entity: CameraWidgetEntity)

    @Query("DELETE FROM camera_widgets WHERE id = :id")
    override suspend fun delete(id: Int)

    @Query("DELETE FROM camera_widgets WHERE id IN (:ids)")
    override suspend fun deleteAll(ids: IntArray)

    @Query("SELECT * FROM camera_widgets")
    suspend fun getAll(): List<CameraWidgetEntity>

    @Query("SELECT * FROM camera_widgets")
    fun getAllFlow(): Flow<List<CameraWidgetEntity>>

    @Query("SELECT COUNT(*) FROM camera_widgets")
    override fun getWidgetCountFlow(): Flow<Int>
}

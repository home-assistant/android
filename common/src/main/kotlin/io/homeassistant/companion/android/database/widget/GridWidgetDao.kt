package io.homeassistant.companion.android.database.widget

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface GridWidgetDao : WidgetDao<GridWidgetEntity> {

    @Query("SELECT * FROM grid_widgets WHERE id = :id")
    override suspend fun get(id: Int): GridWidgetEntity?

    @Query("SELECT * FROM grid_widgets WHERE id = :id")
    fun getFlow(id: Int): Flow<GridWidgetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    override suspend fun add(entity: GridWidgetEntity)

    @Query("DELETE FROM grid_widgets WHERE id = :id")
    override suspend fun delete(id: Int)

    @Query("DELETE FROM grid_widgets WHERE id IN (:ids)")
    override suspend fun deleteAll(ids: IntArray)

    @Query("SELECT * FROM grid_widgets")
    suspend fun getAll(): List<GridWidgetEntity>

    @Query("SELECT * FROM grid_widgets")
    fun getAllFlow(): Flow<List<GridWidgetEntity>>

    @Query("SELECT COUNT(*) FROM grid_widgets")
    override fun getWidgetCountFlow(): Flow<Int>
}

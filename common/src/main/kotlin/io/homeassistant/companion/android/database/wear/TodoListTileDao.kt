package io.homeassistant.companion.android.database.wear

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TodoListTileDao {

    @Query("SELECT * FROM todo_list_tiles WHERE id = :id")
    suspend fun get(id: Int): TodoListTile?

    @Query("SELECT * FROM todo_list_tiles ORDER BY id ASC")
    fun getAllFlow(): Flow<List<TodoListTile>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun add(tile: TodoListTile)

    /** Adds [tile] only when no tile with its ID is stored yet, so an existing configuration is never replaced. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addIfAbsent(tile: TodoListTile)

    @Query("UPDATE todo_list_tiles SET entity_id = :entityId WHERE id = :id")
    suspend fun updateEntityId(id: Int, entityId: String)

    @Query("UPDATE todo_list_tiles SET refresh_interval = :refreshInterval WHERE id = :id")
    suspend fun updateRefreshInterval(id: Int, refreshInterval: Long)

    @Query("UPDATE todo_list_tiles SET show_list_name = :showListName WHERE id = :id")
    suspend fun updateShowListName(id: Int, showListName: Boolean)

    @Query("UPDATE todo_list_tiles SET show_due_date = :showDueDate WHERE id = :id")
    suspend fun updateShowDueDate(id: Int, showDueDate: Boolean)

    @Query("DELETE FROM todo_list_tiles where id = :id")
    suspend fun delete(id: Int)
}

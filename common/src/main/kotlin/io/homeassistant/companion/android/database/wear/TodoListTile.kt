package io.homeassistant.companion.android.database.wear

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

/**
 * Represents the configuration of a to-do list tile.
 * If the tile was added but not configured, its entity ID and refresh interval will be `null`.
 */
@Entity(tableName = "todo_list_tiles")
data class TodoListTile(
    /** The system's tile ID */
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: Int,
    /** The to-do entity ID */
    @ColumnInfo(name = "entity_id")
    val entityId: String? = null,
    /** The refresh interval of this tile, in seconds */
    @ColumnInfo(name = "refresh_interval")
    val refreshInterval: Long? = null,
    /** Whether the tile shows the name of the list */
    @ColumnInfo(name = "show_list_name", defaultValue = "1")
    val showListName: Boolean = true,
    /** Whether the tile shows due dates on items that have one */
    @ColumnInfo(name = "show_due_date", defaultValue = "1")
    val showDueDate: Boolean = true,
)

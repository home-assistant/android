package io.homeassistant.companion.android.database.wear

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/** A to-do list of a server, kept to show the lists when the server cannot be reached. */
@Entity(tableName = "todo_lists", primaryKeys = ["server_id", "entity_id"])
data class CachedTodoList(
    @ColumnInfo(name = "server_id")
    val serverId: Int,
    @ColumnInfo(name = "entity_id")
    val entityId: String,
    @ColumnInfo(name = "name")
    val name: String,
    /** Whether the items of the list were ever loaded from the server, an empty list is then really empty */
    @ColumnInfo(name = "items_synced", defaultValue = "0")
    val itemsSynced: Boolean = false,
    /** Whether changes of this list were sent, so its items must be loaded again from the server */
    @ColumnInfo(name = "needs_refresh", defaultValue = "0")
    val needsRefresh: Boolean = false,
    /** How many changes the server refused that the screen of the list did not show yet */
    @ColumnInfo(name = "rejected_changes", defaultValue = "0")
    val rejectedChanges: Int = 0,
)

/**
 * An item of a to-do list as the app shows it: what the server last returned, with the changes made since that
 * are still waiting in [PendingTodoOperation].
 */
@Entity(tableName = "todo_items", indices = [Index(value = ["server_id", "entity_id"])])
data class CachedTodoItem(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    @ColumnInfo(name = "server_id")
    val serverId: Int,
    @ColumnInfo(name = "entity_id")
    val entityId: String,
    /** The uid given by the server, null for the rare item it gives none, which is then known by its summary */
    @ColumnInfo(name = "uid")
    val uid: String? = null,
    @ColumnInfo(name = "summary")
    val summary: String,
    @ColumnInfo(name = "status")
    val status: String,
    /** The position of the item in its list */
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
)

/** A change of a to-do list made on this device that has not reached the server yet. */
@Entity(tableName = "todo_operations", indices = [Index(value = ["server_id", "entity_id"])])
data class PendingTodoOperation(
    /** Operations are sent in the order of their id */
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    @ColumnInfo(name = "server_id")
    val serverId: Int,
    @ColumnInfo(name = "entity_id")
    val entityId: String,
    /** One of [TYPE_SET_STATUS], [TYPE_REMOVE] and [TYPE_CLEAR_COMPLETED] */
    @ColumnInfo(name = "type")
    val type: String,
    /** What identifies the item for the server: its uid, or its summary when it has none */
    @ColumnInfo(name = "item_key")
    val itemKey: String? = null,
    /** The status to set for [TYPE_SET_STATUS] */
    @ColumnInfo(name = "value")
    val value: String? = null,
    /** How many times the server could be reached but did not accept this change */
    @ColumnInfo(name = "attempts", defaultValue = "0")
    val attempts: Int = 0,
) {
    companion object {
        const val TYPE_SET_STATUS = "set_status"
        const val TYPE_REMOVE = "remove"
        const val TYPE_CLEAR_COMPLETED = "clear_completed"
    }
}

package io.homeassistant.companion.android.database.wear

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/** Start of the uid an item added on this device has until the server returns the item with its own */
const val LOCAL_UID_PREFIX = "local-"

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
    /**
     * The uid given by the server. An item added on this device gets a unique one starting with [LOCAL_UID_PREFIX]
     * until the server returns it, so items with the same text can be told apart.
     */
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
    /** One of [TYPE_ADD], [TYPE_SET_STATUS], [TYPE_REMOVE] and [TYPE_CLEAR_COMPLETED] */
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
    /** The text of the item, what the server knows an item added here by, as its [itemKey] is only a local uid */
    @ColumnInfo(name = "item_summary")
    val itemSummary: String? = null,
) {
    companion object {
        const val TYPE_ADD = "add"
        const val TYPE_SET_STATUS = "set_status"
        const val TYPE_REMOVE = "remove"
        const val TYPE_CLEAR_COMPLETED = "clear_completed"
    }
}

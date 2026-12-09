@file:OptIn(ExperimentalTime::class)

package io.homeassistant.companion.android.tiles

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.RequestBuilders.ResourcesRequest
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.awaitLoadedOrNull
import io.homeassistant.companion.android.common.data.prefs.WearPrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.wear.TodoListTile
import io.homeassistant.companion.android.database.wear.TodoListTileDao
import io.homeassistant.companion.android.home.HomeActivity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

private const val MAX_VISIBLE_ITEMS = 4
private const val ITEM_PADDING_DP = 3f
private const val CLICK_COMPLETE_PREFIX = "complete:"
private const val CLICK_ID_SEPARATOR = ':'

// A tap id is the rendering, the list and the item uid, in this order
private const val TAP_ID_PARTS = 3
private const val TAP_ID_LIST_INDEX = 1
private const val TAP_ID_UID_INDEX = 2

// The last tap each tile acted on. The tile can be asked again with the same last tap, for example when it refreshes
// on its own, and a tap must not be done twice. Kept for the process, not per service, as the system recreates it.
private val handledTaps = ConcurrentHashMap<Int, String>()

// The last tap each tile was asked about, so the watch only vibrates for a tap it did not see yet
private val seenTaps = ConcurrentHashMap<Int, String>()

// Together well under the 10 seconds a tile has to respond in
private const val REFRESH_TIMEOUT_MS = 5_000L
private const val NAME_TIMEOUT_MS = 2_000L

/** A tile showing the open items of a Home Assistant to-do list, tap an item to complete it. */
@AndroidEntryPoint
class TodoListTile : TileService() {

    companion object {
        // The resources are only the refresh icon, which never changes
        private const val RESOURCES_VERSION = "1"
        const val DEFAULT_REFRESH_INTERVAL = 600L
    }

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(serviceJob)

    // Not cancelled with the service, a removal asked right before it is destroyed still has to be written
    private val configScope = CoroutineScope(SupervisorJob())

    // The last write of the tile configuration, the next write and the tile requests wait for it
    @Volatile
    private var configWrite: Job = Job().apply { complete() }

    @Inject
    lateinit var serverManager: ServerManager

    @Inject
    lateinit var wearPrefsRepository: WearPrefsRepository

    @Inject
    lateinit var todoListTileDao: TodoListTileDao

    @Inject
    lateinit var entitiesForDisplayManager: EntitiesForDisplayManager

    @Inject
    lateinit var clock: Clock

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<Tile> =
        serviceScope.future {
            val tileId = requestParams.tileId
            configWrite.join()
            val tileConfig = todoListTileDao.get(tileId)
            val lastId = requestParams.currentState.lastClickableId

            // Item taps carry a per-render id, so a repeated id is a replayed request. Refresh and
            // retry taps share a fixed id and vibrate on every tap, like the other tiles.
            val isNewTap = lastId.isNotEmpty() &&
                (!lastId.startsWith(CLICK_COMPLETE_PREFIX) || seenTaps.put(tileId, lastId) != lastId)
            if (isNewTap && wearPrefsRepository.getWearHapticFeedback()) hapticClick(applicationContext)

            val entityId = tileConfig?.entityId
            val timeline = when {
                !serverManager.isRegistered() -> loggedOutTimeline(
                    this@TodoListTile,
                    requestParams,
                    commonR.string.todo_list_tile,
                    commonR.string.todo_list_tile_log_in,
                )
                entityId.isNullOrBlank() -> getNotConfiguredTimeline(
                    this@TodoListTile,
                    requestParams,
                    commonR.string.todo_list_tile_no_entity_yet,
                    HomeActivity.Companion.LaunchMode.TodoListTile,
                )
                else -> listTimeline(requestParams, entityId, lastId)
            }

            Tile.Builder()
                .setResourcesVersion(RESOURCES_VERSION)
                .setFreshnessIntervalMillis(TimeUnit.SECONDS.toMillis(freshnessSeconds(tileConfig)))
                .setTileTimeline(timeline)
                .build()
        }

    private fun freshnessSeconds(tileConfig: TodoListTile?): Long {
        val interval = tileConfig?.refreshInterval ?: DEFAULT_REFRESH_INTERVAL
        return if (interval <= 1) 0 else interval
    }

    /** The open items of the list, after completing the one tapped on the previous request, as the To-do widget does. */
    private suspend fun listTimeline(
        requestParams: RequestBuilders.TileRequest,
        entityId: String,
        lastId: String,
    ): Timeline = try {
        val webSocket = serverManager.webSocketRepository()
        // A tile has to answer within seconds, so completing the tapped item and loading the list share one time limit
        val items = withTimeoutOrNull(REFRESH_TIMEOUT_MS) {
            completeTappedItem(webSocket, requestParams.tileId, entityId, lastId)
            webSocket.getTodos(entityId)?.response?.get(entityId)?.items
        }
        if (items == null) {
            loadFailedTimeline(requestParams)
        } else {
            val listName = withTimeoutOrNull(NAME_TIMEOUT_MS) {
                entitiesForDisplayManager
                    .snapshot(ServerManager.SERVER_ID_ACTIVE, EntityFilter(entityIds = setOf(entityId)))
                    .awaitLoadedOrNull()
                    ?.entity(entityId)
                    ?.name
            }
            todoListTimeline(
                this,
                entityId,
                listName ?: entityId,
                items.filter { it.status == TodoItem.NEEDS_ACTION_STATUS },
                renderId = clock.now().toEpochMilliseconds(),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "Unable to fetch to-do list $entityId")
        loadFailedTimeline(requestParams)
    }

    /**
     * Completes the item that was tapped on the previous request, if there is one. The id of a tap is made of the
     * prefix, the id of the rendering, the list the item was rendered for and its uid. A tap on a rendering of another
     * list, the tile was set to another one since, completes nothing, and neither does one that is asked again.
     */
    private suspend fun completeTappedItem(
        webSocket: WebSocketRepository,
        tileId: Int,
        entityId: String,
        lastId: String,
    ) {
        if (!lastId.startsWith(CLICK_COMPLETE_PREFIX) || handledTaps[tileId] == lastId) return
        val parts = lastId.removePrefix(CLICK_COMPLETE_PREFIX).split(CLICK_ID_SEPARATOR, limit = TAP_ID_PARTS)
        if (parts.size == TAP_ID_PARTS && parts[TAP_ID_LIST_INDEX] == entityId) {
            val done = webSocket.updateTodo(entityId, parts[TAP_ID_UID_INDEX], null, TodoItem.COMPLETED_STATUS)
            if (!done) {
                Timber.w("Unable to complete an item of to-do list $entityId")
                return
            }
        }
        // Only a tap that was dealt with counts as handled, one that failed is tried again when asked again
        handledTaps[tileId] = lastId
    }

    private fun loadFailedTimeline(requestParams: RequestBuilders.TileRequest): Timeline = primaryLayoutTimeline(
        this,
        requestParams,
        null,
        commonR.string.todo_list_load_failed,
        commonR.string.refresh,
        ActionBuilders.LoadAction.Builder().build(),
    )

    override fun onTileResourcesRequest(requestParams: ResourcesRequest): ListenableFuture<Resources> =
        serviceScope.future {
            Resources.Builder()
                .setVersion(requestParams.version)
                .addIdToImageMapping(
                    RESOURCE_REFRESH,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_refresh)
                                .build(),
                        ).build(),
                )
                .build()
        }

    override fun onTileAddEvent(requestParams: EventBuilders.TileAddEvent) {
        writeConfig {
            if (todoListTileDao.get(requestParams.tileId) == null) {
                todoListTileDao.add(TodoListTile(id = requestParams.tileId))
            }
        }
    }

    override fun onTileRemoveEvent(requestParams: EventBuilders.TileRemoveEvent) {
        handledTaps.remove(requestParams.tileId)
        seenTaps.remove(requestParams.tileId)
        writeConfig { todoListTileDao.delete(requestParams.tileId) }
    }

    // The signature, Void included, is the one of TileService
    @Suppress("ForbiddenVoid")
    override fun onRecentInteractionEventsAsync(
        events: List<EventBuilders.TileInteractionEvent>,
    ): ListenableFuture<Void?> = serviceScope.future {
        requestUpdateOnEnter(events) { tileId ->
            configWrite.join()
            todoListTileDao.get(tileId)?.refreshInterval == REFRESH_INTERVAL_ON_VIEWED.toLong()
        }
        null
    }

    private fun writeConfig(write: suspend () -> Unit) {
        val previous = configWrite
        configWrite = configScope.launch {
            previous.join()
            try {
                write()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Unable to write the configuration of the to-do list tile")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
}

private fun itemRow(item: TodoItem, entityId: String, renderId: Long): LayoutElementBuilders.Text {
    val uid = item.uid
    val modifiers = if (uid != null) {
        clickModifiers(
            "$CLICK_COMPLETE_PREFIX$renderId$CLICK_ID_SEPARATOR$entityId$CLICK_ID_SEPARATOR$uid",
            ActionBuilders.LoadAction.Builder().build(),
            paddingDp = ITEM_PADDING_DP,
        )
    } else {
        ModifiersBuilders.Modifiers.Builder().build()
    }
    return LayoutElementBuilders.Text.Builder()
        .setText("○ ${item.summary.orEmpty()}")
        .setMaxLines(1)
        .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
        .setModifiers(modifiers)
        .build()
}

private fun clickModifiers(id: String, action: ActionBuilders.Action, paddingDp: Float = 0f) =
    ModifiersBuilders.Modifiers.Builder()
        .setClickable(Clickable.Builder().setId(id).setOnClick(action).build())
        .setPadding(
            ModifiersBuilders.Padding.Builder()
                .setTop(DimensionBuilders.dp(paddingDp))
                .setBottom(DimensionBuilders.dp(paddingDp))
                .build(),
        )
        .build()

/**
 * The layout of the tile: the list name above the open items, a tap on an item completes it. The [renderId] tells this
 * layout from the ones before it, so a tap that is asked again is not mistaken for a new one.
 */
internal fun todoListTimeline(
    context: Context,
    entityId: String,
    listName: String,
    items: List<TodoItem>,
    renderId: Long = 0L,
): Timeline {
    val column = LayoutElementBuilders.Column.Builder()
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
        .addContent(
            LayoutElementBuilders.Text.Builder()
                .setText(listName)
                .setMaxLines(1)
                .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(16f))
                        .setColor(ColorBuilders.argb(context.getColor(commonR.color.colorPrimary)))
                        .build(),
                )
                .build(),
        )
        .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(6f)).build())

    if (items.isEmpty()) {
        column.addContent(
            LayoutElementBuilders.Text.Builder()
                .setText(context.getString(commonR.string.todo_list_tile_empty))
                .build(),
        )
    }
    items.take(MAX_VISIBLE_ITEMS).forEach { column.addContent(itemRow(it, entityId, renderId)) }
    if (items.size > MAX_VISIBLE_ITEMS) {
        column.addContent(
            LayoutElementBuilders.Text.Builder()
                .setText(
                    context.resources.getQuantityString(
                        commonR.plurals.todo_list_tile_more,
                        items.size - MAX_VISIBLE_ITEMS,
                        items.size - MAX_VISIBLE_ITEMS,
                    ),
                )
                .build(),
        )
    }

    return Timeline.fromLayoutElement(
        LayoutElementBuilders.Box.Builder()
            .addContent(column.build())
            .addContent(getRefreshButton())
            .setModifiers(getRefreshModifiers())
            .build(),
    )
}

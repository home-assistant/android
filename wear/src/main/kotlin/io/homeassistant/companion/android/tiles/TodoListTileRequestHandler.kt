package io.homeassistant.companion.android.tiles

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.awaitLoadedOrNull
import io.homeassistant.companion.android.common.data.prefs.WearPrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.database.wear.TodoListTile as TodoListTileConfig
import io.homeassistant.companion.android.database.wear.TodoListTileDao
import io.homeassistant.companion.android.home.HomeActivity
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

// A tap id is the rendering, the list and the item key (uid, or summary when it has none), in this order
private const val TAP_ID_PARTS = 3
private const val TAP_ID_LIST_INDEX = 1
private const val TAP_ID_KEY_INDEX = 2

// Together well under the 10 seconds a tile has to respond in
private val REFRESH_TIMEOUT = 5.seconds
private val NAME_TIMEOUT = 2.seconds

// The resources are the refresh, checkbox, and clock icons, which never change
private const val RESOURCES_VERSION = "3"

/**
 * Handles tile requests for [TodoListTile], including deduplicated item completion and timeline rendering.
 * Scoped as a singleton so handled and seen taps survive service recreation by the system.
 */
@Singleton
internal class TodoListTileRequestHandler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val serverManager: ServerManager,
    private val wearPrefsRepository: WearPrefsRepository,
    private val todoListTileDao: TodoListTileDao,
    private val entitiesForDisplayManager: EntitiesForDisplayManager,
    private val clock: Clock,
) {
    // The last tap each tile acted on. The tile can be asked again with the same last tap, for example when it
    // refreshes on its own, and a tap must not be done twice.
    private val handledTaps = ConcurrentHashMap<Int, String>()

    // The last tap each tile was asked about, so the watch only vibrates for a tap it did not see yet
    private val seenTaps = ConcurrentHashMap<Int, String>()

    /** Builds the [Tile] for [requestParams], completing any newly tapped item first. */
    suspend fun handleTileRequest(requestParams: RequestBuilders.TileRequest): Tile {
        val tileId = requestParams.tileId
        val tileConfig = todoListTileDao.get(tileId)
        val lastId = requestParams.currentState.lastClickableId

        // Item taps carry a per-render id, so a repeated id is a replayed request. Refresh and
        // retry taps share a fixed id and vibrate on every tap, like the other tiles.
        val isNewTap = lastId.isNotEmpty() &&
            (!lastId.startsWith(CLICK_COMPLETE_PREFIX) || seenTaps.put(tileId, lastId) != lastId)
        if (isNewTap && wearPrefsRepository.getWearHapticFeedback()) hapticClick(context)

        val entityId = tileConfig?.entityId
        val timeline = when {
            !serverManager.isRegistered() -> loggedOutTimeline(
                context,
                requestParams,
                commonR.string.todo_list_tile,
                commonR.string.todo_list_tile_log_in,
            )
            entityId.isNullOrBlank() -> getNotConfiguredTimeline(
                context,
                requestParams,
                commonR.string.todo_list_tile_no_entity_yet,
                HomeActivity.Companion.LaunchMode.TodoListTile,
            )
            else -> listTimeline(
                requestParams,
                entityId,
                lastId,
                showName = tileConfig.showListName,
                showDueDate = tileConfig.showDueDate,
            )
        }

        return Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(freshnessInterval(tileConfig).inWholeMilliseconds)
            .setTileTimeline(timeline)
            .build()
    }

    /** Stores the new tile [tileId], unless its settings already stored a configuration for it. */
    suspend fun onTileAdded(tileId: Int) {
        if (todoListTileDao.get(tileId) == null) todoListTileDao.add(TodoListTileConfig(id = tileId))
    }

    /** Forgets the taps and the configuration of the tile [tileId]. */
    suspend fun onTileRemoved(tileId: Int) {
        handledTaps.remove(tileId)
        seenTaps.remove(tileId)
        todoListTileDao.delete(tileId)
    }

    /** Whether the tile [tileId] is set to refresh each time it is viewed. */
    suspend fun isRefreshedOnViewed(tileId: Int): Boolean =
        todoListTileDao.get(tileId)?.refreshInterval == REFRESH_INTERVAL_ON_VIEWED.toLong()

    private fun freshnessInterval(tileConfig: TodoListTileConfig?): Duration {
        val interval = tileConfig?.refreshInterval?.seconds ?: TodoListTile.DEFAULT_REFRESH_INTERVAL
        return if (interval <= 1.seconds) Duration.ZERO else interval
    }

    /**
     * The open items of the list, after completing the one tapped on the previous request, as the To-do widget does.
     * The name of the list is only looked up when the tile is set to [showName], and due dates are included when
     * [showDueDate] is enabled.
     */
    private suspend fun listTimeline(
        requestParams: RequestBuilders.TileRequest,
        entityId: String,
        lastId: String,
        showName: Boolean,
        showDueDate: Boolean,
    ): Timeline = try {
        val webSocket = serverManager.webSocketRepository()
        // A tile has to answer within seconds, so completing the tapped item and loading the list share one time limit
        val items = withTimeoutOrNull(REFRESH_TIMEOUT) {
            completeTappedItem(webSocket, requestParams.tileId, entityId, lastId)
            webSocket.getTodos(entityId)?.response?.get(entityId)?.items
        }
        if (items == null) {
            loadFailedTimeline(requestParams)
        } else {
            val listName = if (showName) {
                withTimeoutOrNull(NAME_TIMEOUT) {
                    entitiesForDisplayManager
                        .snapshot(ServerManager.SERVER_ID_ACTIVE, EntityFilter(entityIds = setOf(entityId)))
                        .awaitLoadedOrNull()
                        ?.entity(entityId)
                        ?.name
                } ?: entityId
            } else {
                null
            }
            val now = clock.now()
            todoListTimeline(
                context,
                TodoListContent(
                    entityId,
                    listName,
                    items.filter { it.status == TodoItem.NEEDS_ACTION_STATUS },
                    showDueDate = showDueDate,
                ),
                screenSize = TodoTileScreenSize(
                    widthDp = requestParams.deviceConfiguration.screenWidthDp,
                    heightDp = requestParams.deviceConfiguration.screenHeightDp,
                ),
                now = now,
                renderId = now.toEpochMilliseconds(),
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
     * prefix, the id of the rendering, the list the item was rendered for and its key (uid, or summary when it has
     * none). A tap on a rendering of another list, the tile was set to another one since, completes nothing, and
     * neither does one that is asked again.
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
            val done = webSocket.updateTodo(
                entityId = entityId,
                todoItem = parts[TAP_ID_KEY_INDEX],
                newName = null,
                status = TodoItem.COMPLETED_STATUS,
            )
            if (!done) {
                Timber.w("Unable to complete an item of to-do list $entityId")
                return
            }
        }
        // Only a tap that was dealt with counts as handled, one that failed is tried again when asked again
        handledTaps[tileId] = lastId
    }

    private fun loadFailedTimeline(requestParams: RequestBuilders.TileRequest): Timeline = primaryLayoutTimeline(
        context,
        requestParams,
        null,
        commonR.string.todo_list_load_failed,
        commonR.string.refresh,
        ActionBuilders.LoadAction.Builder().build(),
    )
}

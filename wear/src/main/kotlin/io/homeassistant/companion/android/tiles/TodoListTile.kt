@file:OptIn(ExperimentalTime::class)

package io.homeassistant.companion.android.tiles

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.ui.graphics.toArgb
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
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.DarkHAColorScheme
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.awaitLoadedOrNull
import io.homeassistant.companion.android.common.data.prefs.WearPrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.common.util.FormattedDueDate
import io.homeassistant.companion.android.common.util.TodoDueDateFormatter
import io.homeassistant.companion.android.database.wear.TodoListTile
import io.homeassistant.companion.android.database.wear.TodoListTileDao
import io.homeassistant.companion.android.home.HomeActivity
import io.homeassistant.companion.android.theme.wearColorScheme
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

// Rows of the 40 dp Wear OS allows as smallest tap target, as many as fit the round screen
private const val MAX_VISIBLE_ITEMS_SMALL_SCREEN = 3
private const val MAX_VISIBLE_ITEMS_LARGE_SCREEN = 4

// The list name follows the top edge, where a longer name would not fit the arc
private const val MAX_TITLE_LENGTH = 18
private const val TITLE_TEXT_SIZE_SP = 14f

// The items stay between the curved list name at the top and the refresh button at the bottom
private const val TITLE_SPACE_DP = 30f
private const val REFRESH_SPACE_DP = 22f

private const val ITEM_ROW_HEIGHT_DP = 40f
private const val ITEM_GAP_DP = 4f

// The refresh button of TileViews is 24 dp high and overlaps the bottom space a little
private const val REFRESH_BUTTON_SIZE_DP = 24f

// The screen height the rows of a large screen need with the title and the whole refresh button, 226 dp: a
// 227 dp large round watch fits them, a 192 dp small one does not
private const val LARGE_SCREEN_MIN_HEIGHT_DP = TITLE_SPACE_DP + REFRESH_BUTTON_SIZE_DP +
    MAX_VISIBLE_ITEMS_LARGE_SCREEN * ITEM_ROW_HEIGHT_DP + (MAX_VISIBLE_ITEMS_LARGE_SCREEN - 1) * ITEM_GAP_DP
private const val ITEM_PADDING_START_DP = 10f
private const val ITEM_PADDING_END_DP = 12f
private const val CHECKBOX_SIZE_DP = 20f
private const val CHECKBOX_GAP_DP = 8f
private const val ITEM_SUMMARY_WITH_DUE_SP = 14f
private const val DUE_DATE_TEXT_SIZE_SP = 11f
private const val DUE_DATE_ICON_SIZE_DP = 10f
private const val DUE_DATE_ICON_GAP_DP = 3f

// Each side margin of the list as a part of the screen width, fixed padding as older renderers ignore weights
private const val LIST_SIDE_MARGIN_FRACTION = 0.125f

internal const val RESOURCE_CHECKBOX = "checkbox"
internal const val RESOURCE_CLOCK = "clock"
private const val CLICK_COMPLETE_PREFIX = "complete:"
private const val CLICK_ID_SEPARATOR = ':'

// A tap id is the rendering, the list and the item key (uid, or summary when it has none), in this order
private const val TAP_ID_PARTS = 3
private const val TAP_ID_LIST_INDEX = 1
private const val TAP_ID_KEY_INDEX = 2

// Together well under the 10 seconds a tile has to respond in
private const val REFRESH_TIMEOUT_MS = 5_000L
private const val NAME_TIMEOUT_MS = 2_000L

// The resources are the refresh, checkbox, and clock icons, which never change
private const val RESOURCES_VERSION = "3"

/** A tile showing the open items of a Home Assistant to-do list, tap an item to complete it. */
@AndroidEntryPoint
class TodoListTile : TileService() {

    companion object {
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
    lateinit var todoListTileDao: TodoListTileDao

    @Inject
    internal lateinit var requestHandler: TodoListTileRequestHandler

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<Tile> =
        serviceScope.future {
            configWrite.join()
            requestHandler.handleTileRequest(requestParams)
        }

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
                .addIdToImageMapping(
                    RESOURCE_CHECKBOX,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_checkbox_blank_circle_outline)
                                .build(),
                        ).build(),
                )
                .addIdToImageMapping(
                    RESOURCE_CLOCK,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_clock)
                                .build(),
                        ).build(),
                )
                .build()
        }

    override fun onTileAddEvent(requestParams: EventBuilders.TileAddEvent) {
        // The settings may already have stored a configuration for this tile, which must be kept
        writeConfig { todoListTileDao.addIfAbsent(TodoListTile(id = requestParams.tileId)) }
    }

    override fun onTileRemoveEvent(requestParams: EventBuilders.TileRemoveEvent) {
        requestHandler.onTileRemoved(requestParams.tileId)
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
                showName = tileConfig.showListName != false,
                showDueDate = tileConfig.showDueDate != false,
            )
        }

        return Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(TimeUnit.SECONDS.toMillis(freshnessSeconds(tileConfig)))
            .setTileTimeline(timeline)
            .build()
    }

    /** Clears per-tile tap tracking when the tile [tileId] is removed. */
    fun onTileRemoved(tileId: Int) {
        handledTaps.remove(tileId)
        seenTaps.remove(tileId)
    }

    private fun freshnessSeconds(tileConfig: TodoListTile?): Long {
        val interval =
            tileConfig?.refreshInterval
                ?: io.homeassistant.companion.android.tiles.TodoListTile.DEFAULT_REFRESH_INTERVAL
        return if (interval <= 1) 0 else interval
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
        val items = withTimeoutOrNull(REFRESH_TIMEOUT_MS) {
            completeTappedItem(webSocket, requestParams.tileId, entityId, lastId)
            webSocket.getTodos(entityId)?.response?.get(entityId)?.items
        }
        if (items == null) {
            loadFailedTimeline(requestParams)
        } else {
            val listName = if (showName) {
                withTimeoutOrNull(NAME_TIMEOUT_MS) {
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
                screen = TodoTileScreen(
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
            val done = webSocket.updateTodo(entityId, parts[TAP_ID_KEY_INDEX], null, TodoItem.COMPLETED_STATUS)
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

/**
 * A row of the list, drawn as a chip with an empty checkbox so it reads as something to tap and tick off. It is
 * [ITEM_ROW_HEIGHT_DP] high, the tap target size Wear OS allows for small screens.
 */
private fun itemRow(
    context: Context,
    item: TodoItem,
    dueDate: FormattedDueDate?,
    entityId: String,
    renderId: Long,
): LayoutElementBuilders.Box {
    val itemKey = item.uid?.takeIf { it.isNotEmpty() } ?: item.summary?.takeIf { it.isNotEmpty() }
    val modifiers = ModifiersBuilders.Modifiers.Builder()
        .setBackground(
            ModifiersBuilders.Background.Builder()
                .setColor(ColorBuilders.argb(context.getColor(R.color.colorOverlay)))
                .setCorner(
                    ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(ITEM_ROW_HEIGHT_DP / 2)).build(),
                )
                .build(),
        )
        .setPadding(
            ModifiersBuilders.Padding.Builder()
                .setStart(DimensionBuilders.dp(ITEM_PADDING_START_DP))
                .setEnd(DimensionBuilders.dp(ITEM_PADDING_END_DP))
                .build(),
        )
    if (itemKey != null) {
        modifiers.setClickable(
            Clickable.Builder()
                .setId("$CLICK_COMPLETE_PREFIX$renderId$CLICK_ID_SEPARATOR$entityId$CLICK_ID_SEPARATOR$itemKey")
                .setOnClick(ActionBuilders.LoadAction.Builder().build())
                .build(),
        )
    }
    return LayoutElementBuilders.Box.Builder()
        .setWidth(DimensionBuilders.expand())
        .setHeight(DimensionBuilders.dp(ITEM_ROW_HEIGHT_DP))
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
        .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        .setModifiers(modifiers.build())
        .addContent(
            LayoutElementBuilders.Row.Builder()
                .setWidth(DimensionBuilders.expand())
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(checkbox(context))
                .addContent(
                    LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(CHECKBOX_GAP_DP)).build(),
                )
                .addContent(itemTextContent(item, dueDate))
                .build(),
        )
        .build()
}

private fun itemTextContent(item: TodoItem, dueDate: FormattedDueDate?): LayoutElementBuilders.LayoutElement {
    if (dueDate == null) {
        return LayoutElementBuilders.Text.Builder()
            .setText(item.summary.orEmpty())
            .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_START)
            .setMaxLines(1)
            .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
            .build()
    }
    return LayoutElementBuilders.Column.Builder()
        .setWidth(DimensionBuilders.expand())
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
        .addContent(
            LayoutElementBuilders.Text.Builder()
                .setText(item.summary.orEmpty())
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(ITEM_SUMMARY_WITH_DUE_SP))
                        .build(),
                )
                .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_START)
                .setMaxLines(1)
                .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                .build(),
        )
        .addContent(dueDateRow(dueDate))
        .build()
}

private fun dueDateRow(dueDate: FormattedDueDate): LayoutElementBuilders.Row {
    val dueColor = (
        if (dueDate.isOverdue) DarkHAColorScheme.colorOnWarningNormal else wearColorScheme.onSurfaceVariant
        ).toArgb()
    return LayoutElementBuilders.Row.Builder()
        .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        .addContent(
            LayoutElementBuilders.Image.Builder()
                .setResourceId(RESOURCE_CLOCK)
                .setWidth(DimensionBuilders.dp(DUE_DATE_ICON_SIZE_DP))
                .setHeight(DimensionBuilders.dp(DUE_DATE_ICON_SIZE_DP))
                .setColorFilter(
                    LayoutElementBuilders.ColorFilter.Builder()
                        .setTint(ColorBuilders.argb(dueColor))
                        .build(),
                )
                .build(),
        )
        .addContent(
            LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(DUE_DATE_ICON_GAP_DP)).build(),
        )
        .addContent(
            LayoutElementBuilders.Text.Builder()
                .setText(dueDate.text)
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(DUE_DATE_TEXT_SIZE_SP))
                        .setColor(ColorBuilders.argb(dueColor))
                        .build(),
                )
                .setMaxLines(1)
                .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                .build(),
        )
        .build()
}

/** The empty checkbox in front of an item, tinted in the primary color. */
private fun checkbox(context: Context): LayoutElementBuilders.Image = LayoutElementBuilders.Image.Builder()
    .setResourceId(RESOURCE_CHECKBOX)
    .setWidth(DimensionBuilders.dp(CHECKBOX_SIZE_DP))
    .setHeight(DimensionBuilders.dp(CHECKBOX_SIZE_DP))
    .setColorFilter(
        LayoutElementBuilders.ColorFilter.Builder()
            .setTint(ColorBuilders.argb(context.getColor(commonR.color.colorPrimary)))
            .build(),
    )
    .build()

/**
 * The list name curved along the top of the screen, as on the thermostat tile, followed by the count of the
 * [hiddenItems] if there are any. It leaves the middle of the screen to the items. Without a [listName], as the tile
 * can be set to hide it, only the count is shown, and nothing when there is no count either.
 */
private fun titleArc(context: Context, listName: String?, hiddenItems: Int): LayoutElementBuilders.Arc? {
    val name = listName?.let { if (it.length > MAX_TITLE_LENGTH) "${it.take(MAX_TITLE_LENGTH - 1)}…" else it }
    // Only the count, so the arc stays short enough to clear the items
    val count = if (hiddenItems > 0) "+$hiddenItems" else null
    val text = listOfNotNull(name, count).joinToString(" · ").ifEmpty { return null }
    return LayoutElementBuilders.Arc.Builder()
        .setAnchorAngle(DimensionBuilders.DegreesProp.Builder(0f).build())
        .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_CENTER)
        .addContent(
            LayoutElementBuilders.ArcText.Builder()
                .setText(text)
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(TITLE_TEXT_SIZE_SP))
                        .setColor(ColorBuilders.argb(context.getColor(commonR.color.colorPrimary)))
                        .build(),
                )
                .build(),
        )
        .build()
}

/**
 * What the tile shows of the list [entityId]: its [listName], `null` when the tile hides it, its open [items], and
 * whether to display item due dates ([showDueDate]).
 */
internal data class TodoListContent(
    val entityId: String,
    val listName: String?,
    val items: List<TodoItem>,
    val showDueDate: Boolean = true,
)

/** The size of the screen the tile is shown on, [widthDp] by [heightDp] dp. */
internal data class TodoTileScreen(val widthDp: Int, val heightDp: Int)

/**
 * The layout of the tile: the list name above the open items, a tap on an item completes it. A [screen] that is high
 * shows more items, and the items keep a margin on each side that depends on its width. Due dates are formatted
 * relative to [now] when enabled. The [renderId] tells this layout from the ones before it, so a tap that is asked
 * again is not mistaken for a new one.
 */
internal fun todoListTimeline(
    context: Context,
    content: TodoListContent,
    screen: TodoTileScreen,
    now: Instant = Clock.System.now(),
    renderId: Long = 0L,
): Timeline {
    val maxVisibleItems = if (screen.heightDp >= LARGE_SCREEN_MIN_HEIGHT_DP) {
        MAX_VISIBLE_ITEMS_LARGE_SCREEN
    } else {
        MAX_VISIBLE_ITEMS_SMALL_SCREEN
    }
    val hiddenItems = content.items.size - maxVisibleItems
    return Timeline.fromLayoutElement(
        LayoutElementBuilders.Box.Builder()
            .addContent(listArea(itemColumn(context, content, maxVisibleItems, now, renderId), screen.widthDp))
            .apply { titleArc(context, content.listName, hiddenItems)?.let(::addContent) }
            .addContent(getRefreshButton())
            .setModifiers(getRefreshModifiers())
            .build(),
    )
}

/** The first [maxVisibleItems] open items of the list, or a note that there are none. */
private fun itemColumn(
    context: Context,
    content: TodoListContent,
    maxVisibleItems: Int,
    now: Instant,
    renderId: Long,
): LayoutElementBuilders.Column {
    val column = LayoutElementBuilders.Column.Builder()
        .setWidth(DimensionBuilders.expand())
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
    if (content.items.isEmpty()) {
        column.addContent(
            LayoutElementBuilders.Text.Builder()
                .setText(context.getString(commonR.string.todo_list_tile_empty))
                .build(),
        )
    }
    val locale = if (content.showDueDate) context.resources.configuration.locales[0] else null
    val is24Hour = if (content.showDueDate) DateFormat.is24HourFormat(context) else false
    content.items.take(maxVisibleItems).forEachIndexed { index, item ->
        if (index > 0) {
            column.addContent(
                LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(ITEM_GAP_DP)).build(),
            )
        }
        val dueDate = if (locale != null) {
            TodoDueDateFormatter.format(item.due, isCompleted = false, now = now, locale = locale, is24Hour = is24Hour)
        } else {
            null
        }
        column.addContent(itemRow(context, item, dueDate, content.entityId, renderId))
    }
    return column.build()
}

/**
 * The [column] of items in the middle of the width, so the chips stay inside a round screen, and between the list
 * name at the top and the refresh button at the bottom. The side margins are fixed, calculated from [screenWidthDp].
 */
private fun listArea(column: LayoutElementBuilders.Column, screenWidthDp: Int): LayoutElementBuilders.Row {
    val sideMarginDp = screenWidthDp * LIST_SIDE_MARGIN_FRACTION
    return LayoutElementBuilders.Row.Builder()
        .setWidth(DimensionBuilders.expand())
        .setHeight(DimensionBuilders.expand())
        .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        .setModifiers(
            ModifiersBuilders.Modifiers.Builder()
                .setPadding(
                    ModifiersBuilders.Padding.Builder()
                        .setTop(DimensionBuilders.dp(TITLE_SPACE_DP))
                        .setBottom(DimensionBuilders.dp(REFRESH_SPACE_DP))
                        .setStart(DimensionBuilders.dp(sideMarginDp))
                        .setEnd(DimensionBuilders.dp(sideMarginDp))
                        .build(),
                )
                .build(),
        )
        .addContent(column)
        .build()
}

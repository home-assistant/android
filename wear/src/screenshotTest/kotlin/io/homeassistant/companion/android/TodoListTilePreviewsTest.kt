package io.homeassistant.companion.android

import android.content.Context
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.tooling.preview.Preview
import androidx.wear.tiles.tooling.preview.TilePreviewData
import androidx.wear.tooling.preview.devices.WearDevices
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.tiles.RESOURCE_CHECKBOX
import io.homeassistant.companion.android.tiles.RESOURCE_CLOCK
import io.homeassistant.companion.android.tiles.RESOURCE_REFRESH
import io.homeassistant.companion.android.tiles.TodoListContent
import io.homeassistant.companion.android.tiles.TodoTileScreenSize
import io.homeassistant.companion.android.tiles.todoListTimeline
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Instant

private const val LIST_ID = "todo.groceries"
private const val LIST_NAME = "Groceries"

private val previewNow: Instant = LocalDateTime.of(2026, 9, 17, 12, 0)
    .atZone(ZoneId.systemDefault())
    .toInstant()
    .let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }

private fun openItem(uid: String, summary: String, due: String? = null) =
    TodoItem(uid = uid, summary = summary, status = TodoItem.NEEDS_ACTION_STATUS, due = due)

private fun previewResources(): ResourceBuilders.Resources = ResourceBuilders.Resources.Builder()
    .setVersion("preview")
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

private fun previewData(context: Context, items: List<TodoItem>, listName: String? = LIST_NAME) = TilePreviewData(
    onTileResourceRequest = { previewResources() },
) { request ->
    Tile.Builder()
        .setResourcesVersion("preview")
        .setTileTimeline(
            todoListTimeline(
                context,
                TodoListContent(LIST_ID, listName, items),
                TodoTileScreenSize(request.deviceConfiguration.screenWidthDp, request.deviceConfiguration.screenHeightDp),
                now = previewNow,
            ),
        )
        .build()
}

private val manyItems = listOf(
    openItem("1", "Milk", due = "2026-09-16"),
    openItem("2", "Bread and a very long description", due = "2026-09-17T14:00:00"),
    openItem("3", "Eggs"),
    openItem("4", "Butter", due = "2026-09-18"),
    openItem("5", "Cheese"),
    openItem("6", "Apples"),
)

@PreviewTest
@Preview(device = WearDevices.SMALL_ROUND)
fun todoListTileWithItems(context: Context): TilePreviewData = previewData(
    context,
    listOf(
        openItem("1", "Milk", due = "2026-09-16"),
        openItem("2", "Bread", due = "2026-09-17T14:00:00"),
        openItem("3", "Eggs"),
    ),
)

@PreviewTest
@Preview(device = WearDevices.SMALL_ROUND)
fun todoListTileWithMoreItems(context: Context): TilePreviewData = previewData(context, manyItems)

@PreviewTest
@Preview(device = WearDevices.SMALL_ROUND)
fun todoListTileWithoutName(context: Context): TilePreviewData = previewData(context, manyItems, listName = null)

@PreviewTest
@Preview(device = WearDevices.LARGE_ROUND)
fun todoListTileWithMoreItemsLargeScreen(context: Context): TilePreviewData = previewData(context, manyItems)

@PreviewTest
@Preview(device = WearDevices.SMALL_ROUND)
fun todoListTileEmpty(context: Context): TilePreviewData = previewData(context, emptyList())

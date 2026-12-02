package io.homeassistant.companion.android

import android.content.Context
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.tooling.preview.Preview
import androidx.wear.tiles.tooling.preview.TilePreviewData
import androidx.wear.tooling.preview.devices.WearDevices
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.tiles.RESOURCE_REFRESH
import io.homeassistant.companion.android.tiles.todoListTimeline

private const val LIST_ID = "todo.groceries"
private const val LIST_NAME = "Groceries"

private fun openItem(uid: String, summary: String) =
    TodoItem(uid = uid, summary = summary, status = TodoItem.NEEDS_ACTION_STATUS)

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
    .build()

private fun previewData(context: Context, items: List<TodoItem>) = TilePreviewData(
    onTileResourceRequest = { previewResources() },
) {
    Tile.Builder()
        .setResourcesVersion("preview")
        .setTileTimeline(todoListTimeline(context, LIST_ID, LIST_NAME, items))
        .build()
}

@PreviewTest
@Preview(device = WearDevices.SMALL_ROUND)
fun todoListTileWithItems(context: Context): TilePreviewData = previewData(
    context,
    listOf(openItem("1", "Milk"), openItem("2", "Bread"), openItem("3", "Eggs")),
)

@PreviewTest
@Preview(device = WearDevices.SMALL_ROUND)
fun todoListTileWithMoreItems(context: Context): TilePreviewData = previewData(
    context,
    listOf(
        openItem("1", "Milk"),
        openItem("2", "Bread"),
        openItem("3", "Eggs"),
        openItem("4", "Butter"),
        openItem("5", "Cheese"),
        openItem("6", "Apples"),
    ),
)

@PreviewTest
@Preview(device = WearDevices.SMALL_ROUND)
fun todoListTileEmpty(context: Context): TilePreviewData = previewData(context, emptyList())

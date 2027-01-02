package io.homeassistant.companion.android.tiles

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Arc
import androidx.wear.protolayout.LayoutElementBuilders.ArcAdapter
import androidx.wear.protolayout.LayoutElementBuilders.ArcText
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.Image
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.StateBuilders
import androidx.wear.tiles.RequestBuilders
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.DarkHAColorScheme
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoResponse
import io.homeassistant.companion.android.database.wear.TodoListTile as TodoListTileEntity
import io.homeassistant.companion.android.database.wear.TodoListTileDao
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.homeassistant.companion.android.theme.wearColorScheme
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Instant
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TodoListTileTimelineTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val defaultNow: Instant = LocalDateTime.of(2026, 9, 17, 12, 0)
        .atZone(ZoneId.systemDefault())
        .toInstant()
        .let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }

    private fun layout(
        items: List<TodoItem>,
        listName: String? = "Groceries",
        showDueDate: Boolean = true,
        screenHeightDp: Int = 200,
        now: Instant = defaultNow,
        renderId: Long = 42L,
    ): List<LayoutElement> = todoListTimeline(
        context = context,
        content = TodoListContent(
            entityId = "todo.groceries",
            listName = listName,
            items = items,
            showDueDate = showDueDate,
        ),
        screenSize = TodoTileScreenSize(widthDp = 200, heightDp = screenHeightDp),
        now = now,
        renderId = renderId,
    ).timelineEntries.first().layout!!.root!!.withDescendants()

    private fun createRequestHandler(
        tileId: Int,
        configuredEntityId: String = "todo.groceries",
        webSocket: WebSocketRepository = mockk(),
        showListName: Boolean = true,
        showDueDate: Boolean = true,
        todoListTileDao: TodoListTileDao = mockk {
            coEvery { get(tileId) } returns TodoListTileEntity(
                id = tileId,
                entityId = configuredEntityId,
                showListName = showListName,
                showDueDate = showDueDate,
            )
        },
    ): TodoListTileRequestHandler = TodoListTileRequestHandler(
        context = context,
        serverManager = mockk {
            coEvery { isRegistered() } returns true
            coEvery { webSocketRepository() } returns webSocket
        },
        wearPrefsRepository = mockk {
            coEvery { getWearHapticFeedback() } returns false
        },
        todoListTileDao = todoListTileDao,
        entitiesForDisplayManager = mockk {
            every { snapshot(any(), any()) } returns flowOf(
                EntityDisplayState.Loaded(
                    listOf(
                        EntityDisplayWithoutContext(
                            entityId = configuredEntityId,
                            name = "Groceries",
                            icon = mockk(),
                        ),
                    ),
                ),
            )
        },
        clock = FakeClock().apply { currentInstant = defaultNow },
    )

    private suspend fun TodoListTileRequestHandler.requestElements(
        tileId: Int,
        lastClickableId: String = "",
    ): List<LayoutElement> {
        val state = mockk<StateBuilders.State> {
            every { this@mockk.lastClickableId } returns lastClickableId
        }
        val request = mockk<RequestBuilders.TileRequest> {
            every { this@mockk.tileId } returns tileId
            every { currentState } returns state
            every { deviceConfiguration } returns DeviceParametersBuilders.DeviceParameters.Builder()
                .setScreenWidthDp(200)
                .setScreenHeightDp(200)
                .setScreenDensity(2f)
                .build()
        }
        return handleTileRequest(request).tileTimeline!!.timelineEntries.first().layout!!.root!!.withDescendants()
    }

    private fun todosResponse(entityId: String, vararg items: TodoItem) = GetTodosResponse(mapOf(entityId to TodoResponse(items.toList())))

    private fun LayoutElement.withDescendants(): List<LayoutElement> = listOf(this) + children().flatMap {
        it.withDescendants()
    }

    private fun LayoutElement.children(): List<LayoutElement> = when (this) {
        is Box -> contents
        is Column -> contents
        is Row -> contents
        is Arc -> contents.filterIsInstance<ArcAdapter>().mapNotNull { it.content }
        else -> emptyList()
    }

    private fun List<LayoutElement>.tappableIds(): Set<String> = mapNotNull { (it as? Box)?.modifiers?.clickable?.id }
        .filter { it.isNotEmpty() }
        .toSet()

    private fun List<LayoutElement>.arcTexts(): List<String> = filterIsInstance<Arc>()
        .flatMap { it.contents.filterIsInstance<ArcText>() }
        .mapNotNull { it.text?.value }

    private fun List<LayoutElement>.texts(): List<Text> = filterIsInstance<Text>()

    private fun List<LayoutElement>.imageResourceIds(): List<String> = filterIsInstance<Image>()
        .mapNotNull { it.resourceId?.value }

    @Test
    fun `Given an item with a uid when building the tile then tapping it uses its uid`() {
        val elements = layout(listOf(TodoItem(uid = "uid-1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)))

        assertTrue("complete:42:todo.groceries:uid-1" in elements.tappableIds())
    }

    @Test
    fun `Given an item without a uid when building the tile then tapping it falls back to its summary`() {
        val elements = layout(
            listOf(TodoItem(uid = null, summary = "Call mom: 5pm", status = TodoItem.NEEDS_ACTION_STATUS)),
        )

        assertTrue("complete:42:todo.groceries:Call mom: 5pm" in elements.tappableIds())
    }

    @Test
    fun `Given an item with neither uid nor summary when building the tile then the row is not tappable`() {
        val elements = layout(
            listOf(
                TodoItem(uid = null, summary = null, status = TodoItem.NEEDS_ACTION_STATUS),
                TodoItem(uid = "", summary = "", status = TodoItem.NEEDS_ACTION_STATUS),
            ),
        )

        val completeIds = elements.tappableIds().filter { it.startsWith("complete:") }
        assertTrue(completeIds.isEmpty())
    }

    @Test
    fun `Given more items than fit on screen when building the tile then the arc shows the list name and hidden count`() {
        val items = (1..5).map { index ->
            TodoItem(uid = "$index", summary = "Item $index", status = TodoItem.NEEDS_ACTION_STATUS)
        }

        val elements = layout(items = items, listName = "Groceries", screenHeightDp = 200)

        assertEquals(listOf("Groceries · +2"), elements.arcTexts())
    }

    @Test
    fun `Given an overdue item when building the tile then it shows the warning color and clock icon`() {
        val elements = layout(
            listOf(TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS, due = "2026-09-16")),
        )

        val dueText = elements.texts().first { it.text?.value == "Yesterday" }
        assertEquals(DarkHAColorScheme.colorOnWarningNormal.toArgb(), dueText.fontStyle?.color?.argb)
        assertTrue(RESOURCE_CLOCK in elements.imageResourceIds())
    }

    @Test
    fun `Given an upcoming item when building the tile then it shows the secondary color and clock icon`() {
        val elements = layout(
            listOf(TodoItem(uid = "1", summary = "Bread", status = TodoItem.NEEDS_ACTION_STATUS, due = "2026-09-18")),
        )

        val dueText = elements.texts().first { it.text?.value == "Tomorrow" }
        assertEquals(wearColorScheme.onSurfaceVariant.toArgb(), dueText.fontStyle?.color?.argb)
        assertTrue(RESOURCE_CLOCK in elements.imageResourceIds())
    }

    @Test
    fun `Given showDueDate disabled when building the tile then due dates and clock icon are omitted`() {
        val elements = layout(
            items = listOf(
                TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS, due = "2026-09-16"),
            ),
            showDueDate = false,
        )

        assertEquals(listOf("Milk"), elements.texts().mapNotNull { it.text?.value })
        assertFalse(RESOURCE_CLOCK in elements.imageResourceIds())
    }

    @Test
    fun `Given an item without a due date when building the tile then the clock icon is omitted`() {
        val elements = layout(
            listOf(TodoItem(uid = "1", summary = "Eggs", status = TodoItem.NEEDS_ACTION_STATUS, due = null)),
        )

        assertEquals(listOf("Eggs"), elements.texts().mapNotNull { it.text?.value })
        assertFalse(RESOURCE_CLOCK in elements.imageResourceIds())
    }

    @Test
    fun `Given a tapped item UID when requesting the tile then it completes that item and renders remaining open items`() = runTest {
        val webSocket = mockk<WebSocketRepository> {
            coEvery { updateTodo("todo.groceries", "uid-1", null, TodoItem.COMPLETED_STATUS) } returns true
            coEvery { getTodos("todo.groceries") } returns todosResponse(
                "todo.groceries",
                TodoItem(uid = "uid-1", summary = "Milk", status = TodoItem.COMPLETED_STATUS),
                TodoItem(uid = "uid-2", summary = "Bread", status = TodoItem.NEEDS_ACTION_STATUS),
            )
        }
        val handler = createRequestHandler(tileId = 100, webSocket = webSocket)

        val elements = handler.requestElements(tileId = 100, lastClickableId = "complete:42:todo.groceries:uid-1")

        coVerify(exactly = 1) { webSocket.updateTodo("todo.groceries", "uid-1", null, TodoItem.COMPLETED_STATUS) }
        coVerify(exactly = 1) { webSocket.getTodos("todo.groceries") }
        assertEquals(listOf("Bread"), elements.texts().mapNotNull { it.text?.value })
    }

    @Test
    fun `Given a tapped summary containing a colon when requesting the tile then the full summary is forwarded`() = runTest {
        val webSocket = mockk<WebSocketRepository> {
            coEvery { updateTodo("todo.groceries", "Call mom: 5pm", null, TodoItem.COMPLETED_STATUS) } returns true
            coEvery { getTodos("todo.groceries") } returns todosResponse("todo.groceries")
        }
        val handler = createRequestHandler(tileId = 101, webSocket = webSocket)

        handler.requestElements(tileId = 101, lastClickableId = "complete:42:todo.groceries:Call mom: 5pm")

        coVerify(exactly = 1) {
            webSocket.updateTodo("todo.groceries", "Call mom: 5pm", null, TodoItem.COMPLETED_STATUS)
        }
    }

    @Test
    fun `Given an empty or refresh click when requesting the tile then no item is completed`() = runTest {
        val webSocket = mockk<WebSocketRepository> {
            coEvery { getTodos("todo.groceries") } returns todosResponse(
                "todo.groceries",
                TodoItem(uid = "uid-1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
            )
        }
        val handler = createRequestHandler(tileId = 102, webSocket = webSocket)

        handler.requestElements(tileId = 102, lastClickableId = "")
        handler.requestElements(tileId = 102, lastClickableId = MODIFIER_CLICK_REFRESH)

        coVerify(exactly = 0) { webSocket.updateTodo(any(), any(), any(), any()) }
        coVerify(exactly = 2) { webSocket.getTodos("todo.groceries") }
    }

    @Test
    fun `Given a tap token for another list when requesting the tile then it is ignored`() = runTest {
        val webSocket = mockk<WebSocketRepository> {
            coEvery { getTodos("todo.groceries") } returns todosResponse(
                "todo.groceries",
                TodoItem(uid = "uid-1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
            )
        }
        val handler = createRequestHandler(
            tileId = 103,
            configuredEntityId = "todo.groceries",
            webSocket = webSocket,
        )

        handler.requestElements(tileId = 103, lastClickableId = "complete:42:todo.chores:uid-1")

        coVerify(exactly = 0) { webSocket.updateTodo(any(), any(), any(), any()) }
    }

    @Test
    fun `Given the same tap token sent twice when requesting the tile then the item is completed only once`() = runTest {
        val webSocket = mockk<WebSocketRepository> {
            coEvery { updateTodo("todo.groceries", "uid-1", null, TodoItem.COMPLETED_STATUS) } returns true
            coEvery { getTodos("todo.groceries") } returns todosResponse("todo.groceries")
        }
        val handler = createRequestHandler(tileId = 104, webSocket = webSocket)

        handler.requestElements(tileId = 104, lastClickableId = "complete:42:todo.groceries:uid-1")
        handler.requestElements(tileId = 104, lastClickableId = "complete:42:todo.groceries:uid-1")

        coVerify(exactly = 1) { webSocket.updateTodo("todo.groceries", "uid-1", null, TodoItem.COMPLETED_STATUS) }
    }

    @Test
    fun `Given a failed completion when requesting the tile again then the completion is retried`() = runTest {
        val webSocket = mockk<WebSocketRepository> {
            coEvery { updateTodo("todo.groceries", "uid-1", null, TodoItem.COMPLETED_STATUS) } returnsMany listOf(
                false,
                true,
            )
            coEvery { getTodos("todo.groceries") } returns todosResponse(
                "todo.groceries",
                TodoItem(uid = "uid-1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
            )
        }
        val handler = createRequestHandler(tileId = 105, webSocket = webSocket)

        handler.requestElements(tileId = 105, lastClickableId = "complete:42:todo.groceries:uid-1")
        handler.requestElements(tileId = 105, lastClickableId = "complete:42:todo.groceries:uid-1")

        coVerify(exactly = 2) { webSocket.updateTodo("todo.groceries", "uid-1", null, TodoItem.COMPLETED_STATUS) }
    }

    @Test
    fun `Given a tile that is not stored when it is added then it is stored`() = runTest {
        val dao = mockk<TodoListTileDao> {
            coEvery { get(107) } returns null
            coJustRun { add(any()) }
        }

        createRequestHandler(tileId = 107, todoListTileDao = dao).onTileAdded(107)

        coVerify(exactly = 1) { dao.add(TodoListTileEntity(id = 107)) }
    }

    @Test
    fun `Given a tile its settings already stored when it is added then its configuration is kept`() = runTest {
        val dao = mockk<TodoListTileDao> {
            coEvery { get(108) } returns TodoListTileEntity(id = 108, entityId = "todo.groceries")
        }

        createRequestHandler(tileId = 108, todoListTileDao = dao).onTileAdded(108)

        coVerify(exactly = 0) { dao.add(any()) }
    }

    @Test
    fun `Given a stored tile when it is removed then its configuration is deleted`() = runTest {
        val dao = mockk<TodoListTileDao> { coJustRun { delete(109) } }

        createRequestHandler(tileId = 109, todoListTileDao = dao).onTileRemoved(109)

        coVerify(exactly = 1) { dao.delete(109) }
    }

    @Test
    fun `Given refresh intervals when asked whether a tile refreshes on viewed then only the viewed one does`() = runTest {
        val dao = mockk<TodoListTileDao> {
            coEvery { get(110) } returns TodoListTileEntity(id = 110, refreshInterval = REFRESH_INTERVAL_ON_VIEWED.toLong())
            coEvery { get(111) } returns TodoListTileEntity(id = 111, refreshInterval = 600)
            coEvery { get(112) } returns null
        }
        val handler = createRequestHandler(tileId = 110, todoListTileDao = dao)

        assertTrue(handler.isRefreshedOnViewed(110))
        assertFalse(handler.isRefreshedOnViewed(111))
        assertFalse(handler.isRefreshedOnViewed(112))
    }

    @Test
    fun `Given loading the list fails when requesting the tile then the error layout is returned`() = runTest {
        val webSocket = mockk<WebSocketRepository> {
            coEvery { getTodos("todo.groceries") } returns null
        }
        val handler = createRequestHandler(tileId = 106, webSocket = webSocket)

        val elements = handler.requestElements(tileId = 106)

        assertTrue(
            context.getString(commonR.string.todo_list_load_failed) in elements.texts().mapNotNull { it.text?.value },
        )
    }
}

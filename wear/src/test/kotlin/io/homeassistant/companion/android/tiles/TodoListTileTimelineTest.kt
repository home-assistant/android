package io.homeassistant.companion.android.tiles

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.LayoutElementBuilders.Arc
import androidx.wear.protolayout.LayoutElementBuilders.ArcAdapter
import androidx.wear.protolayout.LayoutElementBuilders.ArcText
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Row
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TodoListTileTimelineTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun layout(
        items: List<TodoItem>,
        listName: String? = "Groceries",
        screenHeightDp: Int = 200,
        renderId: Long = 42L,
    ): List<LayoutElement> = todoListTimeline(
        context = context,
        content = TodoListContent(entityId = "todo.groceries", listName = listName, items = items),
        screenHeightDp = screenHeightDp,
        renderId = renderId,
    ).timelineEntries.first().layout!!.root!!.withDescendants()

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
}

package io.homeassistant.companion.android.tiles

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.LayoutElementBuilders.Arc
import androidx.wear.protolayout.LayoutElementBuilders.ArcAdapter
import androidx.wear.protolayout.LayoutElementBuilders.ArcText
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.Image
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Text
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.compose.theme.DarkHAColorScheme
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.theme.wearColorScheme
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Instant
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
        screenHeightDp = screenHeightDp,
        now = now,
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
}

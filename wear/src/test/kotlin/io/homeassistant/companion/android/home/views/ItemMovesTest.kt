package io.homeassistant.companion.android.home.views

import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ItemMovesTest {

    @Test
    fun `Given open item when ticked then it stays on open page, leaves after TICK_SHOWN_MILLIS, and moves after LEAVE_MILLIS`() = runTest {
        val moves = ItemMoves(this)
        val openItem = DisplayedTodoItem("uid:1", TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS))
        val completedItem = openItem.copy(item = openItem.item.copy(status = TodoItem.COMPLETED_STATUS))

        moves.ticked(openItem)
        runCurrent()

        assertFalse(moves.isOnCompletedPage(completedItem))
        assertFalse(moves.isLeaving(completedItem))
        assertEquals(0, moves.moved)

        advanceTimeBy(TICK_SHOWN_MILLIS - 1)
        runCurrent()

        assertFalse(moves.isOnCompletedPage(completedItem))
        assertFalse(moves.isLeaving(completedItem))
        assertEquals(0, moves.moved)

        advanceTimeBy(1)
        runCurrent()

        assertFalse(moves.isOnCompletedPage(completedItem))
        assertTrue(moves.isLeaving(completedItem))
        assertEquals(0, moves.moved)

        advanceTimeBy(LEAVE_MILLIS.toLong() - 1)
        runCurrent()

        assertFalse(moves.isOnCompletedPage(completedItem))
        assertTrue(moves.isLeaving(completedItem))
        assertEquals(0, moves.moved)

        advanceTimeBy(1)
        runCurrent()

        assertTrue(moves.isOnCompletedPage(completedItem))
        assertFalse(moves.isLeaving(completedItem))
        assertEquals(1, moves.moved)
    }

    @Test
    fun `Given completed item when unticked then it stays on completed page, leaves after TICK_SHOWN_MILLIS, and moves to open`() = runTest {
        val moves = ItemMoves(this)
        val completedItem = DisplayedTodoItem("uid:1", TodoItem(uid = "1", summary = "Eggs", status = TodoItem.COMPLETED_STATUS))
        val openItem = completedItem.copy(item = completedItem.item.copy(status = TodoItem.NEEDS_ACTION_STATUS))

        moves.ticked(completedItem)
        runCurrent()

        assertTrue(moves.isOnCompletedPage(openItem))
        assertFalse(moves.isLeaving(openItem))
        assertEquals(0, moves.moved)

        advanceTimeBy(TICK_SHOWN_MILLIS)
        runCurrent()

        assertTrue(moves.isOnCompletedPage(openItem))
        assertTrue(moves.isLeaving(openItem))
        assertEquals(0, moves.moved)

        advanceTimeBy(LEAVE_MILLIS.toLong())
        runCurrent()

        assertFalse(moves.isOnCompletedPage(openItem))
        assertFalse(moves.isLeaving(openItem))
        assertEquals(1, moves.moved)
    }

    @Test
    fun `Given ticked item when retoggled before leaving starts then move cancels and pulse counter stays unchanged`() = runTest {
        val moves = ItemMoves(this)
        val openItem = DisplayedTodoItem("uid:1", TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS))
        val completedItem = openItem.copy(item = openItem.item.copy(status = TodoItem.COMPLETED_STATUS))

        moves.ticked(openItem)
        runCurrent()
        advanceTimeBy(TICK_SHOWN_MILLIS / 2)
        runCurrent()

        moves.ticked(completedItem)
        runCurrent()

        assertFalse(moves.isLeaving(openItem))
        assertFalse(moves.isOnCompletedPage(openItem))

        advanceUntilIdle()

        assertFalse(moves.isLeaving(openItem))
        assertFalse(moves.isOnCompletedPage(openItem))
        assertEquals(0, moves.moved)
    }

    @Test
    fun `Given ticked item when retoggled during leave animation then leaving cancels and pulse counter stays unchanged`() = runTest {
        val moves = ItemMoves(this)
        val openItem = DisplayedTodoItem("uid:1", TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS))
        val completedItem = openItem.copy(item = openItem.item.copy(status = TodoItem.COMPLETED_STATUS))

        moves.ticked(openItem)
        runCurrent()
        advanceTimeBy(TICK_SHOWN_MILLIS + LEAVE_MILLIS / 2)
        runCurrent()

        assertTrue(moves.isLeaving(completedItem))

        moves.ticked(completedItem)
        runCurrent()

        assertFalse(moves.isLeaving(openItem))
        assertFalse(moves.isOnCompletedPage(openItem))

        advanceUntilIdle()

        assertFalse(moves.isLeaving(openItem))
        assertFalse(moves.isOnCompletedPage(openItem))
        assertEquals(0, moves.moved)
    }

    @Test
    fun `Given ticked item when the change is rolled back before leaving then it stays and never leaves`() = runTest {
        val moves = ItemMoves(this)
        val openItem = DisplayedTodoItem("uid:1", TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS))
        val completedItem = openItem.copy(item = openItem.item.copy(status = TodoItem.COMPLETED_STATUS))

        moves.ticked(openItem)
        moves.settle(listOf(completedItem))
        advanceTimeBy(TICK_SHOWN_MILLIS / 2)
        runCurrent()

        moves.settle(listOf(openItem))
        advanceUntilIdle()

        assertFalse(moves.isLeaving(openItem))
        assertFalse(moves.isOnCompletedPage(openItem))
        assertEquals(0, moves.moved)
    }

    @Test
    fun `Given ticked item when the change is rolled back during leave animation then it comes back without a move`() = runTest {
        val moves = ItemMoves(this)
        val completedItem = DisplayedTodoItem("uid:1", TodoItem(uid = "1", summary = "Eggs", status = TodoItem.COMPLETED_STATUS))
        val openItem = completedItem.copy(item = completedItem.item.copy(status = TodoItem.NEEDS_ACTION_STATUS))

        moves.ticked(completedItem)
        advanceTimeBy(TICK_SHOWN_MILLIS + LEAVE_MILLIS / 2)
        runCurrent()
        assertTrue(moves.isLeaving(openItem))

        moves.settle(listOf(completedItem))
        advanceUntilIdle()

        assertFalse(moves.isLeaving(completedItem))
        assertTrue(moves.isOnCompletedPage(completedItem))
        assertEquals(0, moves.moved)
    }

    @Test
    fun `Given UID-less, null-summary, and colliding items when generating unique keys then all keys are distinct`() {
        val items = listOf(
            TodoItem(uid = null, summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
            TodoItem(uid = null, summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
            TodoItem(uid = null, summary = "Milk#1", status = TodoItem.NEEDS_ACTION_STATUS),
            TodoItem(uid = null, summary = "Milk#1", status = TodoItem.NEEDS_ACTION_STATUS),
            TodoItem(uid = null, summary = "Milk#0", status = TodoItem.NEEDS_ACTION_STATUS),
            TodoItem(uid = null, summary = null, status = TodoItem.NEEDS_ACTION_STATUS),
            TodoItem(uid = null, summary = "", status = TodoItem.NEEDS_ACTION_STATUS),
            TodoItem(uid = "Milk", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
            TodoItem(uid = "summary:Milk", summary = "Other", status = TodoItem.NEEDS_ACTION_STATUS),
        )

        val entries = items.withUniqueKeys()

        assertEquals(items.size, entries.map { it.key }.distinct().size)
        assertEquals(items, entries.map { it.item })
    }
}

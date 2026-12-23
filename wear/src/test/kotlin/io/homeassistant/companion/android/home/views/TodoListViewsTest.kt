package io.homeassistant.companion.android.home.views

import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.todo.TodoList
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.theme.WearAppTheme
import io.homeassistant.companion.android.todo.TodoListUiState
import io.homeassistant.companion.android.todo.TodoListsUiState
import io.homeassistant.companion.android.todo.TodoLoadStatus
import io.homeassistant.companion.android.todo.withUniqueKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TodoListViewsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: HiltTestApplication
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `Given open item row when inspecting semantics and interacting then it exposes Checkbox Off and invokes callbacks`() {
        val item = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
        var completedCall: Pair<TodoItem, Boolean>? = null
        var longClickedItem: TodoItem? = null

        composeRule.setContent {
            WearAppTheme {
                TodoItemRow(
                    item = item,
                    checked = false,
                    onSetCompleted = { todo, next -> completedCall = todo to next },
                    onLongClick = { longClickedItem = it },
                )
            }
        }

        val node = composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        node.assertIsDisplayed()
        val config = node.fetchSemanticsNode().config
        assertEquals(ToggleableState.Off, config.getOrNull(SemanticsProperties.ToggleableState))
        assertEquals(
            context.getString(commonR.string.todo_list_remove_item),
            config.getOrNull(SemanticsActions.OnLongClick)?.label,
        )

        node.performClick()
        assertEquals(item to true, completedCall)

        node.performSemanticsAction(SemanticsActions.OnLongClick)
        assertEquals(item, longClickedItem)
    }

    @Test
    fun `Given checked item row when inspecting semantics then it exposes Checkbox On and toggles false on click`() {
        val item = TodoItem(uid = "1", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)
        var completedCall: Pair<TodoItem, Boolean>? = null

        composeRule.setContent {
            WearAppTheme {
                TodoItemRow(
                    item = item,
                    checked = true,
                    onSetCompleted = { todo, next -> completedCall = todo to next },
                    onLongClick = {},
                )
            }
        }

        val node = composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        val config = node.fetchSemanticsNode().config
        assertEquals(ToggleableState.On, config.getOrNull(SemanticsProperties.ToggleableState))

        node.performClick()
        assertEquals(item to false, completedCall)
    }

    @Test
    fun `Given duplicate UID-less open items when rendering open page then both compose without crashing`() {
        val items = listOf(
            TodoItem(uid = null, summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
            TodoItem(uid = null, summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS),
        )

        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(entityId = "todo.shopping", items = items.withUniqueKeys(), status = TodoLoadStatus.Loaded),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = {},
                onRetry = {},
                initialPage = OPEN_PAGE,
            )
        }

        assertEquals(2, composeRule.onAllNodesWithText("Milk").fetchSemanticsNodes().size)
    }

    @Test
    fun `Given duplicate UID-less completed items when rendering completed page then both compose without crashing`() {
        val items = listOf(
            TodoItem(uid = null, summary = "Done", status = TodoItem.COMPLETED_STATUS),
            TodoItem(uid = null, summary = "Done", status = TodoItem.COMPLETED_STATUS),
        )

        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(entityId = "todo.shopping", items = items.withUniqueKeys(), status = TodoLoadStatus.Loaded),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = {},
                onRetry = {},
                initialPage = COMPLETED_PAGE,
            )
        }

        assertEquals(2, composeRule.onAllNodesWithText("Done").fetchSemanticsNodes().size)
    }

    @Test
    fun `Given completed page with action error when rendering then action failure message is displayed`() {
        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(
                    entityId = "todo.shopping",
                    items = listOf(TodoItem(uid = "1", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)).withUniqueKeys(),
                    hasActionError = true,
                ),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = {},
                onRetry = {},
                initialPage = COMPLETED_PAGE,
            )
        }

        composeRule.onNodeWithText(context.getString(commonR.string.todo_list_action_failed)).assertIsDisplayed()
    }

    @Test
    fun `Given lists that failed to load when rendering overview then only the error and a retry button show`() {
        var retried = false

        composeRule.setContent {
            TodoListsView(
                state = TodoListsUiState(
                    lists = listOf(TodoList(entityId = "todo.groceries", name = "Groceries")),
                    status = TodoLoadStatus.Error,
                ),
                onSelectList = {},
                onRetry = { retried = true },
                onOpenSettings = {},
            )
        }

        composeRule.onNodeWithText("Groceries").assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(commonR.string.todo_lists_load_failed)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(commonR.string.refresh)).performClick()
        assertEquals(true, retried)
    }

    @Test
    fun `Given a list that failed to load when rendering then only its name, the error and a retry button show`() {
        var retried = false

        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(entityId = "todo.shopping", name = "Shopping", status = TodoLoadStatus.Error),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = {},
                onRetry = { retried = true },
            )
        }

        composeRule.onNodeWithText("Shopping").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(commonR.string.todo_list_items_load_failed)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(commonR.string.todo_list_add_item)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(commonR.string.refresh)).performClick()
        assertEquals(true, retried)
    }

    @Test
    fun `Given keep screen on when a list loads, fails and closes then the screen only stays on while it is loaded`() {
        var status by mutableStateOf<TodoLoadStatus>(TodoLoadStatus.Loading)
        var isOpen by mutableStateOf(true)
        var keepScreenOn by mutableStateOf(true)
        lateinit var view: View

        composeRule.setContent {
            view = LocalView.current
            if (isOpen) {
                TodoListView(
                    state = TodoListUiState(entityId = "todo.shopping", status = status),
                    onSetCompleted = { _, _ -> },
                    onAddItem = {},
                    onRemoveItem = {},
                    onClearCompleted = {},
                    onRetry = {},
                    keepScreenOn = keepScreenOn,
                )
            }
        }
        composeRule.runOnIdle { assertFalse(view.keepScreenOn) }

        status = TodoLoadStatus.Loaded
        composeRule.runOnIdle { assertTrue(view.keepScreenOn) }

        status = TodoLoadStatus.Error
        composeRule.runOnIdle { assertFalse(view.keepScreenOn) }

        status = TodoLoadStatus.Loaded
        composeRule.runOnIdle { assertTrue(view.keepScreenOn) }

        keepScreenOn = false
        composeRule.runOnIdle { assertFalse(view.keepScreenOn) }

        keepScreenOn = true
        composeRule.runOnIdle { assertTrue(view.keepScreenOn) }

        isOpen = false
        composeRule.runOnIdle { assertFalse(view.keepScreenOn) }
    }

    @Test
    fun `Given loaded lists when clicking settings then the settings open`() {
        var opened = false

        composeRule.setContent {
            TodoListsView(
                state = TodoListsUiState(status = TodoLoadStatus.Loaded),
                onSelectList = {},
                onRetry = {},
                onOpenSettings = { opened = true },
            )
        }

        composeRule.onNodeWithText(context.getString(commonR.string.settings)).performClick()
        assertTrue(opened)
    }

    @Test
    fun `Given the settings when clicking keep screen on then it is asked to turn on`() {
        var enabled: Boolean? = null

        composeRule.setContent {
            TodoListSettingsView(isKeepScreenOnEnabled = false, onKeepScreenOnChange = { enabled = it })
        }

        composeRule.onNodeWithText(context.getString(commonR.string.keep_screen_on)).performClick()
        assertEquals(true, enabled)
    }

    @Test
    fun `Given completed page when rendering then the name of the list shows`() {
        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(
                    entityId = "todo.shopping",
                    name = "Shopping",
                    items = listOf(TodoItem(uid = "1", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)).withUniqueKeys(),
                    status = TodoLoadStatus.Loaded,
                ),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = {},
                onRetry = {},
                initialPage = COMPLETED_PAGE,
            )
        }

        composeRule.onNodeWithText("Shopping").assertIsDisplayed()
    }

    @Test
    fun `Given removal dialog when dismissed then item is not removed and when confirmed then item is removed`() {
        val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
        var removedItem: TodoItem? = null

        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(entityId = "todo.shopping", items = listOf(milk).withUniqueKeys(), status = TodoLoadStatus.Loaded),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = { removedItem = it },
                onClearCompleted = {},
                onRetry = {},
                initialPage = OPEN_PAGE,
            )
        }

        val itemNode = composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        itemNode.performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.onNodeWithText(context.getString(commonR.string.todo_list_remove_item_confirm, "Milk"))
            .assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Dismiss").performClick()
        composeRule.waitForIdle()
        assertNull(removedItem)

        itemNode.performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.onNodeWithContentDescription("Confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(milk, removedItem)
    }

    @Test
    fun `Given completed page when clicking clear completed then callback is invoked`() {
        var cleared = false

        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(
                    entityId = "todo.shopping",
                    items = listOf(TodoItem(uid = "1", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)).withUniqueKeys(),
                ),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = { cleared = true },
                onRetry = {},
                initialPage = COMPLETED_PAGE,
            )
        }

        composeRule.onNodeWithText(context.getString(commonR.string.todo_list_clear_completed)).performClick()
        assertEquals(true, cleared)
    }

    @Test
    fun `Given add item button when system returns remote input then text is delivered to onAddItem`() {
        var addedText: String? = null
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    val resultIntent = Intent()
                    RemoteInput.addResultsToIntent(
                        arrayOf(RemoteInput.Builder("todo_item").build()),
                        resultIntent,
                        Bundle().apply { putCharSequence("todo_item", "Butter") },
                    )
                    dispatchResult(requestCode, ActivityResult(Activity.RESULT_OK, resultIntent))
                }
            }
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                TodoListView(
                    state = TodoListUiState(entityId = "todo.shopping", status = TodoLoadStatus.Loaded),
                    onSetCompleted = { _, _ -> },
                    onAddItem = { addedText = it },
                    onRemoveItem = {},
                    onClearCompleted = {},
                    onRetry = {},
                    initialPage = OPEN_PAGE,
                )
            }
        }

        composeRule.onNodeWithText(context.getString(commonR.string.todo_list_add_item)).performClick()
        assertEquals("Butter", addedText)
    }

    @Test
    fun `Given open item when toggle fails immediately without state change then item stays visible after move delay`() {
        val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)

        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(entityId = "todo.shopping", items = listOf(milk).withUniqueKeys(), status = TodoLoadStatus.Loaded),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = {},
                onRetry = {},
                initialPage = OPEN_PAGE,
            )
        }

        val node = composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        node.performClick()
        composeRule.mainClock.advanceTimeBy(TICK_SHOWN_MILLIS + LEAVE_MILLIS.toLong() + 100L)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Milk").assertIsDisplayed()
        assertEquals(
            ToggleableState.Off,
            node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState),
        )
    }

    @Test
    fun `Given completed page when last completed item is cleared then pager returns to open page`() {
        val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
        val eggs = TodoItem(uid = "2", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)
        var items by mutableStateOf(listOf(milk, eggs))

        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(entityId = "todo.shopping", items = items.withUniqueKeys(), status = TodoLoadStatus.Loaded),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = { items = listOf(milk) },
                onRetry = {},
                initialPage = COMPLETED_PAGE,
            )
        }

        composeRule.onNodeWithText("Eggs").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(commonR.string.todo_list_clear_completed)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Milk").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(commonR.string.todo_list_add_item)).assertIsDisplayed()
    }

    @Test
    fun `Given open list when first item is completed then item moves off open page after delay`() {
        val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
        val bread = TodoItem(uid = "2", summary = "Bread", status = TodoItem.NEEDS_ACTION_STATUS)
        var items by mutableStateOf(listOf(milk, bread))

        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(entityId = "todo.shopping", items = items.withUniqueKeys(), status = TodoLoadStatus.Loaded),
                onSetCompleted = { target, completed ->
                    val nextStatus = if (completed) TodoItem.COMPLETED_STATUS else TodoItem.NEEDS_ACTION_STATUS
                    items = items.map { if (it.uid == target.uid) it.copy(status = nextStatus) else it }
                },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = {},
                onRetry = {},
                initialPage = OPEN_PAGE,
            )
        }

        composeRule.onNodeWithText("Milk").performClick()
        composeRule.mainClock.advanceTimeBy(TICK_SHOWN_MILLIS + LEAVE_MILLIS.toLong() + 100L)
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodesWithText("Milk").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Bread").assertIsDisplayed()
    }

    @Test
    fun `Given open list when an item is completed elsewhere then it shows ticked for a moment before it moves`() {
        val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
        var items by mutableStateOf(listOf(milk))
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            TodoListView(
                state = TodoListUiState(entityId = "todo.shopping", items = items.withUniqueKeys(), status = TodoLoadStatus.Loaded),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = {},
                onRetry = {},
                initialPage = OPEN_PAGE,
            )
        }
        composeRule.mainClock.advanceTimeByFrame()

        items = listOf(milk.copy(status = TodoItem.COMPLETED_STATUS))
        composeRule.mainClock.advanceTimeBy(TICK_SHOWN_MILLIS / 2)

        val node = composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        node.assertIsDisplayed()
        assertEquals(
            ToggleableState.On,
            node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState),
        )

        composeRule.mainClock.advanceTimeBy(TICK_SHOWN_MILLIS + LEAVE_MILLIS)
        node.assertDoesNotExist()
    }
}

package io.homeassistant.companion.android.home.views

import android.app.Activity
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.home.TodoListViewModel
import io.homeassistant.companion.android.theme.WearAppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TodoListViewsTest {

    @get:Rule(order = 0)
    val registerComponentActivityRule = object : TestWatcher() {
        override fun starting(description: Description) {
            val context = ApplicationProvider.getApplicationContext<HiltTestApplication>()
            shadowOf(context.packageManager).addActivityIfNotPresent(
                ComponentName(context, ComponentActivity::class.java),
            )
        }
    }

    @get:Rule(order = 1)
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
                state = TodoListViewModel.UiState(entityId = "todo.shopping", items = items),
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
                state = TodoListViewModel.UiState(entityId = "todo.shopping", items = items),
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
                state = TodoListViewModel.UiState(
                    entityId = "todo.shopping",
                    items = listOf(TodoItem(uid = "1", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)),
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
    fun `Given completed page with load error when rendering then error and retry button are displayed`() {
        var retried = false

        composeRule.setContent {
            TodoListView(
                state = TodoListViewModel.UiState(
                    entityId = "todo.shopping",
                    items = listOf(TodoItem(uid = "1", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)),
                    hasLoadError = true,
                ),
                onSetCompleted = { _, _ -> },
                onAddItem = {},
                onRemoveItem = {},
                onClearCompleted = {},
                onRetry = { retried = true },
                initialPage = COMPLETED_PAGE,
            )
        }

        composeRule.onNodeWithText(context.getString(commonR.string.todo_lists_load_failed)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(commonR.string.refresh)).performClick()
        assertEquals(true, retried)
    }

    @Test
    fun `Given loaded lists and error status when rendering overview then lists stay visible with retry button`() {
        var retried = false

        composeRule.setContent {
            TodoListsView(
                lists = listOf(TodoListViewModel.TodoList(entityId = "todo.groceries", name = "Groceries")),
                status = TodoListViewModel.ListsStatus.Error,
                onSelectList = {},
                onRetry = { retried = true },
            )
        }

        composeRule.onNodeWithText("Groceries").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(commonR.string.todo_lists_load_failed)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(commonR.string.refresh)).performClick()
        assertEquals(true, retried)
    }

    @Test
    fun `Given removal dialog when dismissed then item is not removed and when confirmed then item is removed`() {
        val milk = TodoItem(uid = "1", summary = "Milk", status = TodoItem.NEEDS_ACTION_STATUS)
        var removedItem: TodoItem? = null

        composeRule.setContent {
            TodoListView(
                state = TodoListViewModel.UiState(entityId = "todo.shopping", items = listOf(milk)),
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
                state = TodoListViewModel.UiState(
                    entityId = "todo.shopping",
                    items = listOf(TodoItem(uid = "1", summary = "Eggs", status = TodoItem.COMPLETED_STATUS)),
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
                    state = TodoListViewModel.UiState(entityId = "todo.shopping", items = emptyList()),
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
                state = TodoListViewModel.UiState(entityId = "todo.shopping", items = listOf(milk)),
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
                state = TodoListViewModel.UiState(entityId = "todo.shopping", items = items),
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
                state = TodoListViewModel.UiState(entityId = "todo.shopping", items = items),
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
}

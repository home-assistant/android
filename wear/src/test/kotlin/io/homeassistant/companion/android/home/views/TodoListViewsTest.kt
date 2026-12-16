package io.homeassistant.companion.android.home.views

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.home.TodoListViewModel
import io.homeassistant.companion.android.theme.WearAppTheme
import org.junit.Assert.assertEquals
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
}
